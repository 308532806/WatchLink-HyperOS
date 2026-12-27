package io.github.watchlink.timer;

/**
 * Translates the countdown state Xiaomi Clock (HyperOS) keeps in its device-protected default
 * SharedPreferences into the shared {@link Countdown} model.
 *
 * <p>Verified against Xiaomi Clock 18.28.0 ({@code com.android.deskclock}) by disassembling
 * {@code TimerDao.queryTimer} and {@code TimerService.pauseTimer}:</p>
 * <ul>
 *   <li>{@code timestate} — 0 stopped, 1 running, 2 paused, 3 time-off (ringing)</li>
 *   <li>{@code endtime} — wall-clock epoch millis when the running countdown ends</li>
 *   <li>{@code duration} — total countdown length in milliseconds</li>
 *   <li>{@code timerremained} — remaining milliseconds, refreshed by pauseTimer as
 *       {@code endtime - now}; meaningful while paused</li>
 * </ul>
 *
 * <p>Pure Java so the conversion is covered by JVM tests; the host bridge only reads the prefs and
 * dispatches the result.</p>
 */
public final class HyperOsTimerState {
    public static final String PREF_SUFFIX = "_preferences";
    public static final String KEY_STATE = "timestate";
    public static final String KEY_END_TIME = "endtime";
    public static final String KEY_DURATION = "duration";
    public static final String KEY_REMAINED = "timerremained";

    public static final int STATE_STOP = 0;
    public static final int STATE_RUNNING = 1;
    public static final int STATE_PAUSED = 2;
    public static final int STATE_TIME_OFF = 3;

    /** Xiaomi Clock only ever has one countdown at a time. */
    public static final long TIMER_ID = 1;

    /** Raw values read from the clock's preferences. */
    public record Raw(int state, long endTimeWallMillis, long durationMillis, long remainedMillis) {}

    private HyperOsTimerState() {}

    public static boolean isActive(int state) {
        return state == STATE_RUNNING || state == STATE_PAUSED;
    }

    /**
     * Converts a snapshot into a {@link Countdown}, or {@code null} when nothing should be shown.
     *
     * @param sessionToken stable positive identity for the current countdown run (becomes the
     *                     card's stable key component together with {@link #TIMER_ID})
     * @param nowWallMillis    {@code System.currentTimeMillis()} at snapshot time
     * @param nowElapsedMillis {@code SystemClock.elapsedRealtime()} at snapshot time
     */
    public static Countdown toCountdown(Raw raw, long sessionToken, long nowWallMillis, long nowElapsedMillis) {
        if (raw == null || sessionToken <= 0 || raw.durationMillis() <= 0) return null;
        if (raw.state() == STATE_RUNNING) {
            long remaining = raw.endTimeWallMillis() - nowWallMillis;
            if (remaining <= 0) return null;
            // Countdown.value is an elapsedRealtime deadline for RUNNING.
            return new Countdown(TIMER_ID, sessionToken, raw.durationMillis(),
                    Countdown.Phase.RUNNING, nowElapsedMillis + remaining);
        }
        if (raw.state() == STATE_PAUSED) {
            long remaining = raw.remainedMillis();
            if (remaining < 0) remaining = 0;
            if (remaining > raw.durationMillis()) remaining = raw.durationMillis();
            return new Countdown(TIMER_ID, sessionToken, raw.durationMillis(),
                    Countdown.Phase.PAUSED, remaining);
        }
        return null;
    }
}
