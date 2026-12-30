package io.github.watchlink.call;

import java.util.Locale;

/**
 * Pure-Java state machine for on-demand watch HFP wakeup during incoming or outgoing calls.
 *
 * <p>Triggers at most once per call session (e.g. RINGING -> OFFHOOK on an answered call does not
 * double-trigger) and enforces a cooldown so rapid duplicate broadcasts cannot spam WirelessSettings.
 * Never holds Bluetooth or Telecom state.</p>
 */
public final class CallHfpPolicy {
    public static final long COOLDOWN_MS = 8_000L;

    private boolean triggeredInCall;
    private long lastTriggerElapsedMs = -1L;

    /**
     * Evaluates a phone state transition.
     *
     * @param enabled          whether the user enabled on-demand watch HFP wakeup
     * @param bluetoothEnabled whether the local Bluetooth adapter is enabled
     * @param phoneState       TelephonyManager EXTRA_STATE value ("IDLE", "RINGING", "OFFHOOK")
     * @param watchMac         connected primary watch Bluetooth MAC address
     * @param nowElapsedMs     monotonic elapsed realtime in milliseconds
     * @return true if a single HFP connect wakeup should be dispatched now
     */
    public synchronized boolean shouldConnectOnCallState(
            boolean enabled,
            boolean bluetoothEnabled,
            String phoneState,
            String watchMac,
            long nowElapsedMs) {
        if ("IDLE".equals(phoneState)) {
            triggeredInCall = false;
            return false;
        }
        if (!"RINGING".equals(phoneState) && !"OFFHOOK".equals(phoneState)) {
            return false;
        }
        if (!enabled || !bluetoothEnabled || !isValidMac(watchMac)) {
            return false;
        }
        if (triggeredInCall) {
            return false;
        }
        if (lastTriggerElapsedMs >= 0L && nowElapsedMs >= lastTriggerElapsedMs
                && (nowElapsedMs - lastTriggerElapsedMs) < COOLDOWN_MS) {
            return false;
        }
        triggeredInCall = true;
        lastTriggerElapsedMs = nowElapsedMs;
        return true;
    }

    public synchronized void reset() {
        triggeredInCall = false;
        lastTriggerElapsedMs = -1L;
    }

    public static boolean isValidMac(String mac) {
        if (mac == null || mac.length() != 17) return false;
        for (int i = 0; i < 17; i++) {
            char c = mac.charAt(i);
            if (i % 3 == 2) {
                if (c != ':') return false;
            } else {
                boolean hex = (c >= '0' && c <= '9')
                        || (c >= 'A' && c <= 'F')
                        || (c >= 'a' && c <= 'f');
                if (!hex) return false;
            }
        }
        return true;
    }

    public static String normalizeMac(String mac) {
        return isValidMac(mac) ? mac.toUpperCase(Locale.ROOT) : "";
    }
}
