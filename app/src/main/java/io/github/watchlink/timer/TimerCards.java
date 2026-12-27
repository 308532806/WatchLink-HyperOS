package io.github.watchlink.timer;

import io.github.watchlink.live.LiveWindowPayload;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Tracks only Clock's visible timers. The host supplies both clocks for each snapshot. */
public final class TimerCards {
    private static final int LIMIT = 3;
    /** ColorOS clock identity; HyperOS callers pass their own clock package instead. */
    private static final String DEFAULT_PACKAGE = "com.coloros.alarmclock";
    /** While ticking, refresh once a second so the watch progress bar and remaining clock move. */
    private static final long TICK_INTERVAL_MS = 1_000L;
    private final String packageName;
    /** False keeps the original adaptive cadence (60s/30s) and deadline-only wording for ColorOS. */
    private final boolean ticking;
    private record Entry(Countdown timer, long nextUpdate) {}
    private Map<String, Entry> visible = new LinkedHashMap<>();

    public TimerCards() { this(DEFAULT_PACKAGE, false); }

    public TimerCards(String packageName) { this(packageName, false); }

    public TimerCards(String packageName, boolean ticking) {
        this.packageName = packageName == null || packageName.isBlank() ? DEFAULT_PACKAGE : packageName;
        this.ticking = ticking;
    }

    public List<LiveWindowPayload> reconcile(Collection<Countdown> snapshot, long elapsed, long wall,
                                              ZoneId zone, boolean replay) {
        Map<String, Entry> next = new LinkedHashMap<>();
        List<LiveWindowPayload> updates = new ArrayList<>();
        snapshot.stream().filter(Countdown::valid)
                .filter(timer -> timer.remaining(elapsed) > 0)
                .sorted(Comparator.comparing(Countdown::phase).thenComparingLong(Countdown::value)
                        .thenComparingLong(Countdown::id))
                .limit(LIMIT).forEach(timer -> {
                    Entry previous = visible.get(timer.key());
                    if (!replay && previous != null && previous.timer.equals(timer) && elapsed < previous.nextUpdate) {
                        next.put(timer.key(), previous);
                        return;
                    }
                    int op = previous == null ? LiveWindowPayload.OP_CREATE : LiveWindowPayload.OP_UPDATE;
                    updates.add(format(timer, elapsed, wall, zone, op, packageName, ticking));
                    long left = timer.remaining(elapsed);
                    long due = Long.MAX_VALUE;
                    if (timer.phase() == Countdown.Phase.RUNNING) {
                        long delay = ticking
                                ? Math.max(1L, Math.min(left, TICK_INTERVAL_MS))
                                : (left < 30_000 ? left : Math.min(left, left >= 120_000 ? 60_000 : 30_000));
                        due = elapsed + delay;
                    }
                    next.put(timer.key(), new Entry(timer, due));
                });
        List<LiveWindowPayload> result = new ArrayList<>();
        for (String key : visible.keySet()) {
            if (!next.containsKey(key)) result.add(close(key, packageName));
        }
        visible = next;
        result.addAll(updates);
        return result;
    }

    public long nextUpdate() {
        return visible.values().stream().mapToLong(Entry::nextUpdate).min().orElse(Long.MAX_VALUE);
    }

    public static LiveWindowPayload close(String key) {
        return close(key, DEFAULT_PACKAGE);
    }

    /** Close card attributed to the clock package that published the original card. */
    public static LiveWindowPayload close(String key, String packageName) {
        String pkg = packageName == null || packageName.isBlank() ? DEFAULT_PACKAGE : packageName;
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_CLOCK_TIMER, key, pkg,
                "倒计时", "", "倒计时", "", LiveWindowPayload.EVENT_PICK_UP, 0, LiveWindowPayload.OP_CLOSE);
    }

    static LiveWindowPayload format(Countdown timer, long elapsed, long wall, ZoneId zone, int op) {
        return format(timer, elapsed, wall, zone, op, DEFAULT_PACKAGE);
    }

    static LiveWindowPayload format(Countdown timer, long elapsed, long wall, ZoneId zone, int op, String packageName) {
        return format(timer, elapsed, wall, zone, op, packageName, false);
    }

    static LiveWindowPayload format(Countdown timer, long elapsed, long wall, ZoneId zone, int op,
                                    String packageName, boolean ticking) {
        long left = timer.remaining(elapsed);
        long seconds = (left + 999) / 1_000;
        String text, capsule;
        if (timer.phase() == Countdown.Phase.PAUSED) {
            capsule = "已暂停";
            text = capsule + " · 剩余 " + clock(seconds);
        } else if (ticking) {
            // HyperOS: the watch live window does not interpolate, so tick once a second and show
            // the remaining time itself; the progress bar then moves in real time.
            String remaining = clock(seconds);
            capsule = "剩 " + remaining;
            ZonedDateTime now = Instant.ofEpochMilli(wall).atZone(zone);
            ZonedDateTime end = Instant.ofEpochMilli(wall + left).atZone(zone);
            long days = end.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay();
            String day = days == 0 ? "" : days == 1 ? "明日 " : end.format(DateTimeFormatter.ofPattern("MM-dd "));
            text = "剩 " + remaining + " · 预计 " + day
                    + end.format(DateTimeFormatter.ofPattern("HH:mm")) + " 结束";
        } else {
            ZonedDateTime now = Instant.ofEpochMilli(wall).atZone(zone);
            ZonedDateTime end = Instant.ofEpochMilli(wall + left).atZone(zone);
            long days = end.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay();
            String day = days == 0 ? "" : days == 1 ? "明日 " : end.format(DateTimeFormatter.ofPattern("MM-dd "));
            String time = day + end.format(DateTimeFormatter.ofPattern(left < 60_000 ? "HH:mm:ss" : "HH:mm"));
            capsule = time + " 结束";
            text = left < 60_000 ? "即将结束 · 预计 " + time : "预计 " + capsule + " · 剩 " + ((seconds + 59) / 60) + " 分钟";
        }
        int progress = timer.duration() <= 0 ? 0
                : (int) Math.max(0, Math.min(99, 100.0 * (timer.duration() - left) / timer.duration()));
        // The watch's crescent window is a single line rendered from capsuleTitle; "倒计时" alone
        // tells the user nothing. Fold the deadline in when it fits the 20-character budget.
        String capsuleTitle = "倒计时 · " + capsule;
        if (capsuleTitle.length() > LiveWindowPayload.MAX_CAPSULE_TITLE_LEN) capsuleTitle = "倒计时";
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_CLOCK_TIMER, timer.key(), packageName,
                "倒计时 · " + durationText(timer.duration()), text, capsuleTitle, capsule, LiveWindowPayload.EVENT_PICK_UP, progress, op);
    }

    /** Remaining-time clock: mm:ss under an hour, h:mm:ss above. */
    private static String clock(long seconds) {
        long safe = Math.max(0L, seconds);
        long hours = safe / 3600, minutes = (safe % 3600) / 60, secs = safe % 60;
        return hours > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, secs);
    }

    private static String durationText(long ms) {
        long seconds = (ms + 999) / 1_000;
        List<String> parts = new ArrayList<>(3);
        if (seconds >= 3600) parts.add(seconds / 3600 + " 小时");
        if (seconds / 60 % 60 > 0) parts.add(seconds / 60 % 60 + " 分钟");
        if (seconds % 60 > 0 || parts.isEmpty()) parts.add(seconds % 60 + " 秒");
        return String.join(" ", parts);
    }
}
