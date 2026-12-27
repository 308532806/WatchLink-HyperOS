package io.github.watchlink.xposed;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.live.LiveWindowPayload;
import io.github.watchlink.live.LiveWindowWire;
import io.github.watchlink.timer.Countdown;
import io.github.watchlink.timer.HyperOsTimerState;
import io.github.watchlink.timer.TimerCards;
import io.github.watchlink.timer.TimerRing;
import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.validation.HuaweiReminderService;
import java.lang.reflect.Method;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * HyperOS countdown → Huawei watch live window.
 *
 * <p>Runs inside the Xiaomi Clock process ({@code com.android.deskclock}). Unlike the ColorOS path
 * there is no timer provider or floating-view service to hook: Xiaomi Clock 18.28.0 keeps the one
 * active countdown in its device-protected default SharedPreferences ({@code FBEUtil} →
 * {@code com.android.deskclock_preferences}). This bridge reads those four keys, converts the
 * running/paused state with {@link HyperOsTimerState}, and lets the shared {@link TimerCards}
 * produce the watch payloads.</p>
 *
 * <p>No polling when idle: prefs changes wake the worker; while a countdown runs, ticks are
 * scheduled only at the instants {@link TimerCards#nextUpdate()} asks for. Disabled by the existing
 * 倒计时 + 实况窗 switches.</p>
 */
@RequiresApi(34)
final class HyperOsTimerBridge {
    private static final String TOKEN_PREFS = BuildConfig.APPLICATION_ID + ".hyperos_timer_v1";
    private static final String KEY_TOKEN = "run_token";
    /** Xiaomi Clock's AlarmService ring action for a finished countdown (TimerDao.TIMER_ALERT_ACTION). */
    private static final String TIMER_ALERT_ACTION = "com.android.deskclock.TIMER_ALERT";
    /** AlarmService class + native stop; both public, unobfuscated in Xiaomi Clock 18.28.0. */
    private static final String ALARM_SERVICE = "com.android.deskclock.alarm.alert.AlarmService";
    private static final String ALARM_HELPER = "com.android.deskclock.util.AlarmHelper";

    private final Context app;
    private final HostSettings settings;
    private final String clockPackage;
    private final HandlerThread thread = new HandlerThread("WatchLink-hyperos-timer");

    private Handler worker;
    private SharedPreferences clockPrefs;
    private SharedPreferences tokenPrefs;
    private TimerCards cards;
    private boolean listenerRegistered;
    private boolean receiverRegistered;
    private volatile boolean closed;
    private volatile boolean enabled;
    /** 倒计时总开关（实况窗可单独关闭，强提醒只看这个）。Worker-confined apart from reads. */
    private volatile boolean alertEnabled;
    private volatile long earliest = Long.MAX_VALUE;
    private long sessionToken;

    // Ringing (worker-confined). ring is the live watch reminder; nativeDismiss is AlarmHelper.dismissTimer.
    private volatile TimerRing ring;
    private boolean ringActionTaken;
    private long ringDurationMs;
    private Method nativeDismiss;

    HyperOsTimerBridge(Context app, HostSettings settings) {
        this.app = app;
        this.settings = settings;
        this.clockPackage = app.getPackageName();
    }

    private final Runnable tick = () -> refresh(false);

    /** Coalesces the burst of pref writes one timer action produces (state, endtime, duration, remain). */
    private final Runnable prefRefresh = () -> refresh(false);

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (prefs, key) -> {
        if (closed) return;
        if (key == null
                || HyperOsTimerState.KEY_STATE.equals(key)
                || HyperOsTimerState.KEY_END_TIME.equals(key)
                || HyperOsTimerState.KEY_DURATION.equals(key)
                || HyperOsTimerState.KEY_REMAINED.equals(key)) {
            Handler handler = worker;
            if (handler != null) {
                handler.removeCallbacks(prefRefresh);
                handler.postDelayed(prefRefresh, 80);
            }
        }
    };

    /** Health restarts replay the live card; watch presses come back as STATUS. Both on the worker. */
    private final BroadcastReceiver healthReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed || intent == null) return;
            if (!TargetProfile.CLOCK.ownsPackage(intent.getPackage()) || intent.getComponent() != null) return;
            if ((intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
            if (!SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH,
                    getSentFromUid(), getSentFromPackage())) return;
            String action = intent.getAction();
            if (DailyAlarmWire.HEALTH_READY.equals(action)) {
                if (!alertEnabled) return;
                if (enabled) refresh(true);
                if (ring != null && DailyAlarmWire.inWindow(ring.wall(), ring.elapsed(), DailyAlarmWire.MAX_WINDOW)) {
                    openRing();
                }
            } else if (DailyAlarmWire.STATUS.equals(action)) {
                handleWatchAction(intent);
            }
        }
    };

    boolean install(AlarmObserverInstaller installer) {
        SharedPreferences prefs = openClockPreferences(app);
        if (prefs == null) {
            ProbeLog.info("HYPEROS_TIMER_UNAVAILABLE");
            return false;
        }
        clockPrefs = prefs;
        tokenPrefs = app.getSharedPreferences(TOKEN_PREFS, Context.MODE_PRIVATE);
        cards = new TimerCards(clockPackage, true);
        thread.start();
        worker = new Handler(thread.getLooper());
        clockPrefs.registerOnSharedPreferenceChangeListener(prefListener);
        listenerRegistered = true;
        installAlertHooks(installer);
        try {
            IntentFilter filter = new IntentFilter(DailyAlarmWire.HEALTH_READY);
            filter.addAction(DailyAlarmWire.STATUS);
            app.registerReceiver(healthReceiver, filter, null, worker, Context.RECEIVER_EXPORTED);
            receiverRegistered = true;
        } catch (RuntimeException ignored) {
            /* Replay is a nicety; prefs changes still drive the card. */
        }
        settings.onTimerChanged(() -> worker.post(this::configure));
        ProbeLog.info("HYPEROS_TIMER_READY");
        worker.post(this::configure);
        return true;
    }

    /**
     * Ringing lifecycle. Xiaomi Clock 18.28.0 plays a finished countdown through
     * {@code AlarmService.onStartCommand} with action {@code com.android.deskclock.TIMER_ALERT}
     * (logged as "coming timer" → TimerPlaybackDelegate), and stops through the public static
     * {@code AlarmHelper.dismissTimer(Context)}. timestate is already back to 0 by the time it
     * rings, so prefs cannot tell us ringing started or ended — these two hooks can.
     */
    private void installAlertHooks(AlarmObserverInstaller installer) {
        try {
            Class<?> helper = installer.target(ALARM_HELPER);
            Method dismiss = installer.staticMethod(helper, "dismissTimer", void.class, Context.class);
            nativeDismiss = dismiss;
            installer.observe("timer.hyperos.ring_end", dismiss, (chain, result) -> {
                Handler handler = worker;
                if (handler != null) handler.post(() -> finishRing("PHONE_DISMISSED"));
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", unavailable);
        }
        try {
            Class<?> service = installer.target(ALARM_SERVICE);
            Method onStart = installer.method(service, "onStartCommand", int.class, false,
                    Intent.class, int.class, int.class);
            installer.observe("timer.hyperos.ring_start", onStart, (chain, result) -> {
                Intent intent = (Intent) chain.getArg(0);
                if (intent == null || !TIMER_ALERT_ACTION.equals(intent.getAction())) return;
                Handler handler = worker;
                if (handler != null) handler.post(this::onRingStarted);
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", unavailable);
        }
    }

    /**
     * Xiaomi Clock's own {@code FBEUtil.getDefaultSharedPreferences} (device-protected
     * {@code <pkg>_preferences}); falls back to the standard Android name if that helper changes.
     */
    private static SharedPreferences openClockPreferences(Context app) {
        try {
            Class<?> fbe = Class.forName("com.android.deskclock.util.FBEUtil", false, app.getClassLoader());
            Method method = fbe.getDeclaredMethod("getDefaultSharedPreferences", Context.class);
            method.setAccessible(true);
            Object value = method.invoke(null, app);
            if (value instanceof SharedPreferences prefs) return prefs;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            /* Try the standard device-protected location below. */
        }
        try {
            Context deviceProtected = app.createDeviceProtectedStorageContext();
            return deviceProtected.getSharedPreferences(
                    app.getPackageName() + HyperOsTimerState.PREF_SUFFIX, Context.MODE_PRIVATE);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private final Runnable ringTimeout = () -> finishRing("TIMEOUT");

    /** AlarmService started a TIMER_ALERT ring (worker). Alert the watch through Health. */
    private void onRingStarted() {
        if (closed || !alertEnabled || ring != null) return;
        long wall = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime();
        ring = TimerRing.start(HyperOsTimerState.TIMER_ID, elapsed, wall, elapsed);
        ringActionTaken = false;
        ringDurationMs = clockPrefs.getLong(HyperOsTimerState.KEY_DURATION, 0L);
        ProbeLog.info("HYPEROS_TIMER_RING");
        openRing();
        worker.removeCallbacks(ringTimeout);
        worker.postDelayed(ringTimeout, DailyAlarmWire.MAX_WINDOW);
    }

    private void openRing() {
        TimerRing event = ring;
        if (closed || event == null) return;
        // snooze_delay (5) is mandatory for Huawei's strong reminder: with 0 the reminder is
        // downgraded to an ordinary notification and the watch neither rings nor vibrates.
        // The delay also gives the watch its Snooze button; SNOOZE is handled below.
        int snooze = HuaweiReminderService.SNOOZE_MINUTES;
        Intent open = message(DailyAlarmWire.OPEN, event)
                .putExtra("at", event.wall())
                .putExtra("elapsed", event.elapsed())
                .putExtra("title", "倒计时")
                .putExtra("snoozeMinutes", snooze)
                .putExtra("openIdentifier",
                        HuaweiReminderService.dailyIdentifier(event.run(), event.reminder(), snooze / 5));
        try { DailyAlarmWire.send(app, open); }
        catch (RuntimeException unavailable) { ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", unavailable); }
    }

    private static Intent message(String action, TimerRing event) {
        return DailyAlarmWire.route(action, TargetProfile.HEALTH.packageName)
                .putExtra(TimerRing.TYPE_EXTRA, TimerRing.TYPE)
                .putExtra("run", event.run())
                .putExtra("reminder", event.reminder());
    }

    /**
     * Watch answer. DISMISS stops the Xiaomi ring through AlarmHelper.dismissTimer. SNOOZE also
     * stops the ring, then starts a fresh countdown: the original duration when the user enabled
     * "表端延后改为再次计时", otherwise Huawei's snooze delay (5 minutes).
     */
    private void handleWatchAction(Intent intent) {
        TimerRing event = ring;
        Method dismiss = nativeDismiss;
        if (closed || !alertEnabled || event == null || ringActionTaken || dismiss == null) return;
        String kind = intent.getStringExtra("kind");
        boolean snooze = "SNOOZE".equals(kind);
        if (!snooze && !"DISMISS".equals(kind)) return;
        if (!event.accepts(intent.getStringExtra(TimerRing.TYPE_EXTRA), intent.getStringExtra("run"),
                intent.getIntExtra("reminder", 0), intent.getLongExtra("at", 0),
                intent.getLongExtra("elapsed", -1), System.currentTimeMillis(), SystemClock.elapsedRealtime())) return;
        ringActionTaken = true;
        try {
            dismiss.invoke(null, app);
        } catch (ReflectiveOperationException | RuntimeException error) {
            ringActionTaken = false;
            ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", error);
            return;
        }
        if (snooze) {
            long minutes = HuaweiReminderService.SNOOZE_MINUTES;
            long duration = settings.isTimerRestartEnabled() && ringDurationMs > 0 ? ringDurationMs : minutes * 60_000L;
            ProbeLog.info("HYPEROS_TIMER_ACTION kind=SNOOZE duration_ms=" + duration);
            finishRing("WATCH_SNOOZE");
            startCountdown(duration);
        } else {
            ProbeLog.info("HYPEROS_TIMER_ACTION kind=DISMISS");
            finishRing("WATCH_DISMISS");
        }
    }

    /**
     * Starts a fresh Xiaomi countdown through TimerService's own intent contract (the one its
     * voice/assistant entry uses): {@code timer.intent.extra} is the remaining ms, time becomes
     * now + extra, and the optional duration defaults to it. TimerService.onStartCommand then
     * runs startTimer(), exactly as if the user had pressed start.
     */
    private void startCountdown(long durationMs) {
        if (durationMs <= 0) return;
        try {
            Intent start = new Intent().setComponent(new ComponentName(app.getPackageName(),
                            "com.android.deskclock.timer.TimerService"))
                    .putExtra("timer.intent.extra", durationMs)
                    .putExtra("timer.intent.extra.duration", durationMs);
            app.startService(start);
            ProbeLog.info("HYPEROS_TIMER_RESTART duration_ms=" + durationMs);
        } catch (RuntimeException unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", unavailable);
        }
    }

    /** Ring finished (phone dismissed, watch dismissed, timeout, disabled or module closed). */
    private void finishRing(String reason) {
        TimerRing event = ring;
        if (event == null) return;
        ring = null;
        if (worker != null) worker.removeCallbacks(ringTimeout);
        try {
            DailyAlarmWire.send(app, message(DailyAlarmWire.END, event).putExtra("closeWatch", true));
        } catch (RuntimeException unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_ALERT_UNAVAILABLE", unavailable);
        }
        ProbeLog.info("HYPEROS_TIMER_RING_END reason=" + reason);
    }

    private void configure() {
        if (closed) return;
        boolean armed = settings.isTimerEnabled() && SenderVerifier.trustedReminderTarget(app, TargetProfile.HEALTH);
        alertEnabled = armed;
        if (!armed && ring != null) finishRing("DISABLED");
        boolean live = armed && settings.isTimerLiveWindowEnabled();
        enabled = live;
        if (live) refresh(false);
        else clearCards();
    }

    private void refresh(boolean replay) {
        if (closed || cards == null) return;
        worker.removeCallbacks(tick);
        if (!enabled) return;
        long nowWall = System.currentTimeMillis();
        long nowElapsed = SystemClock.elapsedRealtime();
        List<Countdown> snapshot = new ArrayList<>(1);
        try {
            int state = clockPrefs.getInt(HyperOsTimerState.KEY_STATE, HyperOsTimerState.STATE_STOP);
            if (HyperOsTimerState.isActive(state)) {
                Countdown timer = HyperOsTimerState.toCountdown(new HyperOsTimerState.Raw(state,
                                clockPrefs.getLong(HyperOsTimerState.KEY_END_TIME, 0L),
                                clockPrefs.getLong(HyperOsTimerState.KEY_DURATION, 0L),
                                clockPrefs.getLong(HyperOsTimerState.KEY_REMAINED, 0L)),
                        sessionToken(), nowWall, nowElapsed);
                if (timer != null && timer.valid()) snapshot.add(timer);
                else clearToken();
            } else {
                clearToken();
            }
        } catch (RuntimeException unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_UNAVAILABLE", unavailable);
            return;
        }
        applyCards(snapshot, replay, nowElapsed, nowWall);
    }

    private void applyCards(List<Countdown> timers, boolean replay, long nowElapsed, long nowWall) {
        for (LiveWindowPayload payload : cards.reconcile(timers, nowElapsed, nowWall,
                ZoneId.systemDefault(), replay)) {
            sendCard(payload);
        }
        worker.removeCallbacks(tick);
        long due = cards.nextUpdate();
        if (due != Long.MAX_VALUE) {
            worker.postDelayed(tick, Math.max(1L, due - SystemClock.elapsedRealtime()));
        }
        long deadline = Long.MAX_VALUE;
        for (Countdown timer : timers) {
            if (timer.phase() == Countdown.Phase.RUNNING) deadline = Math.min(deadline, timer.value());
        }
        earliest = deadline;
    }

    private void clearCards() {
        if (worker != null) worker.removeCallbacks(tick);
        if (cards != null) {
            for (LiveWindowPayload payload : cards.reconcile(List.of(), SystemClock.elapsedRealtime(),
                    System.currentTimeMillis(), ZoneId.systemDefault(), false)) {
                sendCard(payload);
            }
        }
        earliest = Long.MAX_VALUE;
        clearToken();
    }

    private void sendCard(LiveWindowPayload payload) {
        try {
            LiveWindowWire.sendToHealth(app, payload);
            // Skip per-second UPDATE ticks in the diagnostic journal so a countdown never evicts
            // the 120-line history or triggers a 1 Hz AtomicFile fsync.
            if (payload.operation() != LiveWindowPayload.OP_UPDATE) {
                ProbeLog.info("HYPEROS_TIMER_CARD op=" + LiveWindowPayload.opName(payload.operation()));
            }
        } catch (RuntimeException unavailable) {
            ProbeLog.failure("HYPEROS_TIMER_UNAVAILABLE", unavailable);
        }
    }

    /** Stable identity for the current countdown run, survives process restarts. */
    private long sessionToken() {
        if (sessionToken > 0) return sessionToken;
        long saved = tokenPrefs.getLong(KEY_TOKEN, 0L);
        if (saved > 0) {
            sessionToken = saved;
            return saved;
        }
        long fresh = SystemClock.elapsedRealtime();
        if (fresh <= 0) fresh = System.currentTimeMillis();
        if (fresh <= 0) fresh = 1;
        sessionToken = fresh;
        tokenPrefs.edit().putLong(KEY_TOKEN, fresh).apply();
        return fresh;
    }

    private void clearToken() {
        if (sessionToken == 0 && !tokenPrefs.contains(KEY_TOKEN)) return;
        sessionToken = 0;
        tokenPrefs.edit().remove(KEY_TOKEN).apply();
    }

    /** True while a countdown is about to finish; mirrors the ColorOS bridge's contract. */
    boolean busy() {
        long due = earliest;
        return !closed && (ring != null || (due != Long.MAX_VALUE && due - SystemClock.elapsedRealtime() <= 15_000));
    }

    void close() {
        closed = true;
        settings.onTimerChanged(null);
        if (listenerRegistered && clockPrefs != null) {
            try { clockPrefs.unregisterOnSharedPreferenceChangeListener(prefListener); }
            catch (RuntimeException ignored) {}
            listenerRegistered = false;
        }
        if (receiverRegistered) {
            try { app.unregisterReceiver(healthReceiver); } catch (RuntimeException ignored) {}
            receiverRegistered = false;
        }
        Handler handler = worker;
        if (handler != null) handler.post(() -> {
            try { finishRing("CLOSED"); clearCards(); } finally { thread.quitSafely(); }
        });
    }
}
