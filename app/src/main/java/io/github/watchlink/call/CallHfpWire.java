package io.github.watchlink.call;

import android.content.ComponentName;
import android.content.Intent;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.wifi.WifiSyncWire;

/**
 * Authenticated point-to-point wake IPC contract from Health :PhoneService -> WirelessSettings
 * to establish an on-demand HFP connection to the bonded Huawei watch during a call.
 */
public final class CallHfpWire {
    public static final String ACTION_CONNECT_WATCH_HFP =
            BuildConfig.APPLICATION_ID + ".call.CONNECT_WATCH_HFP_V1";
    public static final long REQUEST_WINDOW_MS = 15_000L;

    private CallHfpWire() {}

    /** Builds the explicit component wake Intent reusing WirelessSettings's Bluetooth receiver. */
    public static Intent connectWatchHfpIntent(
            String requestId, long wall, long elapsed, String watchMac, String trigger) {
        return new Intent(ACTION_CONNECT_WATCH_HFP)
                .setComponent(new ComponentName(
                        TargetProfile.WIRELESS_SETTINGS.packageName,
                        WifiSyncWire.WIRELESS_WAKE_RECEIVER))
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("request", requestId)
                .putExtra("at", wall)
                .putExtra("elapsed", elapsed)
                .putExtra("mac", CallHfpPolicy.normalizeMac(watchMac))
                .putExtra("trigger", trigger == null ? "CALL" : trigger);
    }
}
