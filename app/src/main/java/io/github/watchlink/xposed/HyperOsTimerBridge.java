package io.github.watchlink.xposed;

import android.content.BroadcastReceiver;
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
import io.github.watchlink.validation.DailyAlarmWire;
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
    private volatile long earliest = Long.MAX_VALUE;
    private long sessionToken;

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

    /** Health restart: replay the current card so the watch gets it back. */
    private final BroadcastReceiver healthReadyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed || !enabled || intent == null) return;
            if (!TargetProfile.CLOCK.ownsPackage(intent.getPackage()) || intent.getComponent() != null) return;
            if ((intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
            if (!SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH,
                    getSentFromUid(), getSentFromPackage())) return;
            if (DailyAlarmWire.HEALTH_READY.equals(intent.getAction())) refresh(true);
        }
    };

    boolean install() {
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
        try {
            app.registerReceiver(healthReadyReceiver, new IntentFilter(DailyAlarmWire.HEALTH_READY),
                    null, worker, Context.RECEIVER_EXPORTED);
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
     * Xiaomi Clock's own {@code FBEUtil.getDefaultSharedPreferences} (device-protected
     * {@code <pkg>_preferences}); falls back to the standard Android name if that helper changes.
     */
    private static SharedPreferences openClockPreferences(Context app) {
        try {
            Class<?> fbe = Class.forName("com.android.deskclock.util.FBEUtil");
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

    private void configure() {
        if (closed) return;
        boolean live = settings.isTimerEnabled() && settings.isTimerLiveWindowEnabled()
                && SenderVerifier.trustedReminderTarget(app, TargetProfile.HEALTH);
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
            ProbeLog.info("HYPEROS_TIMER_CARD op=" + LiveWindowPayload.opName(payload.operation()));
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
        return !closed && due != Long.MAX_VALUE && due - SystemClock.elapsedRealtime() <= 15_000;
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
            try { app.unregisterReceiver(healthReadyReceiver); } catch (RuntimeException ignored) {}
            receiverRegistered = false;
        }
        Handler handler = worker;
        if (handler != null) handler.post(() -> {
            try { clearCards(); } finally { thread.quitSafely(); }
        });
    }
}
