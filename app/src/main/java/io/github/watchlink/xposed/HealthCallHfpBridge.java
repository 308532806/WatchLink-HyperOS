package io.github.watchlink.xposed;

import android.Manifest;
import android.app.BroadcastOptions;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.telephony.TelephonyManager;
import androidx.annotation.RequiresApi;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.call.CallHfpPolicy;
import io.github.watchlink.call.CallHfpWire;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Health :PhoneService bridge for on-demand watch HFP wakeup during calls.
 *
 * <p>Registers a phone-state BroadcastReceiver ONLY while the feature toggle is enabled; when off,
 * zero receivers, timers, or Bluetooth proxies exist. On incoming (RINGING) or outgoing (OFFHOOK)
 * call entry, dispatches a single authenticated explicit broadcast to WirelessSettings so the
 * bonded Huawei watch reconnects HFP without stealing the active audio route from earbuds.</p>
 */
@RequiresApi(34)
final class HealthCallHfpBridge {
    private final Context app;
    private final HostSettings settings;
    private final ScheduledExecutorService worker;
    private final HealthCooperativeReadiness readiness;
    private final CallHfpPolicy policy = new CallHfpPolicy();

    private final Object receiverLock = new Object();
    private BroadcastReceiver phoneStateReceiver;
    private volatile boolean installed;

    HealthCallHfpBridge(Context app, HostSettings settings,
                        ScheduledExecutorService worker,
                        HealthCooperativeReadiness readiness) {
        this.app = app;
        this.settings = settings;
        this.worker = worker;
        this.readiness = readiness;
    }

    void install() {
        installed = true;
        settings.onCallWatchHfpChanged(enabled -> {
            try {
                worker.execute(() -> {
                    if (!installed) return;
                    if (Boolean.TRUE.equals(enabled)) {
                        ensureReceiverRegistered();
                    } else {
                        unregisterReceiver();
                        policy.reset();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        });
        if (settings.isCallWatchHfpEnabled()) {
            try {
                worker.execute(() -> {
                    if (installed && settings.isCallWatchHfpEnabled()) {
                        ensureReceiverRegistered();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        }
    }

    private void ensureReceiverRegistered() {
        synchronized (receiverLock) {
            if (!installed || phoneStateReceiver != null) return;
            if (app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                ProbeLog.info("HEALTH_CALL_HFP_DEGRADED reason=PERMISSION_DENIED");
                return;
            }
            try {
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context context, Intent intent) {
                        if (!installed || intent == null) return;
                        if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(intent.getAction())) return;
                        // Read only the coarse call state string; never read phone numbers.
                        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                        if (state == null || state.isEmpty()) return;
                        try {
                            worker.execute(() -> handlePhoneState(state));
                        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                    }
                };
                app.registerReceiver(receiver, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED),
                        Context.RECEIVER_EXPORTED);
                phoneStateReceiver = receiver;
                ProbeLog.info("HEALTH_CALL_HFP_READY");
            } catch (RuntimeException unavailable) {
                ProbeLog.failure("HEALTH_CALL_HFP_DEGRADED", unavailable);
            }
        }
    }

    private void unregisterReceiver() {
        BroadcastReceiver receiver;
        synchronized (receiverLock) {
            receiver = phoneStateReceiver;
            phoneStateReceiver = null;
        }
        if (receiver != null) {
            try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
        }
    }

    private void handlePhoneState(String state) {
        if (!installed) return;
        boolean enabled = settings.isCallWatchHfpEnabled();
        if ("IDLE".equals(state)) {
            policy.shouldConnectOnCallState(enabled, false, state, "", SystemClock.elapsedRealtime());
            return;
        }
        if (!enabled) return;

        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        boolean btEnabled = adapter != null && adapter.isEnabled();
        if (!btEnabled) return;

        String watchMac = resolveConnectedWatchMac();
        long nowElapsed = SystemClock.elapsedRealtime();
        if (!policy.shouldConnectOnCallState(true, true, state, watchMac, nowElapsed)) {
            return;
        }
        if (!SenderVerifier.trustedReminderTarget(app, TargetProfile.WIRELESS_SETTINGS)) {
            ProbeLog.info("CALL_HFP_CONNECT_RESULT result=UNAVAILABLE");
            return;
        }
        try {
            Intent wake = CallHfpWire.connectWatchHfpIntent(
                    UUID.randomUUID().toString(),
                    System.currentTimeMillis(),
                    nowElapsed,
                    watchMac,
                    state);
            app.sendBroadcast(wake, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
            ProbeLog.info("CALL_HFP_WAKE_SENT");
        } catch (RuntimeException failed) {
            ProbeLog.failure("CALL_HFP_WAKE_FAILED", failed);
        }
    }

    private String resolveConnectedWatchMac() {
        if (readiness == null) return "";
        HealthCooperativeReadiness.ConnectedDevice primary = readiness.connectedPrimaryDevice();
        if (primary == null || primary.rawMac() == null) return "";
        return CallHfpPolicy.normalizeMac(primary.rawMac());
    }

    void close() {
        installed = false;
        settings.onCallWatchHfpChanged(null);
        unregisterReceiver();
        policy.reset();
    }
}
