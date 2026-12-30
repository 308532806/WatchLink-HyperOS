package io.github.watchlink.call;

import org.junit.Test;
import static org.junit.Assert.*;

public final class CallHfpPolicyTest {
    private static final String WATCH_MAC = "6C:1A:75:86:EA:6C";

    @Test public void validatesAndNormalizesBluetoothMac() {
        assertTrue(CallHfpPolicy.isValidMac(WATCH_MAC));
        assertTrue(CallHfpPolicy.isValidMac("6c:1a:75:86:ea:6c"));
        assertEquals(WATCH_MAC, CallHfpPolicy.normalizeMac("6c:1a:75:86:ea:6c"));
        assertFalse(CallHfpPolicy.isValidMac(null));
        assertFalse(CallHfpPolicy.isValidMac(""));
        assertFalse(CallHfpPolicy.isValidMac("6C:1A:75:86:EA"));
        assertFalse(CallHfpPolicy.isValidMac("6C-1A-75-86-EA-6C"));
        assertFalse(CallHfpPolicy.isValidMac("6C:1A:75:86:EA:6G"));
        assertEquals("", CallHfpPolicy.normalizeMac("invalid"));
    }

    @Test public void triggersOncePerIncomingCallAndSkipsOffhookDuplicate() {
        CallHfpPolicy policy = new CallHfpPolicy();
        assertTrue(policy.shouldConnectOnCallState(true, true, "RINGING", WATCH_MAC, 10_000L));
        // Answering the same call transitions RINGING -> OFFHOOK: must not trigger a second time.
        assertFalse(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 13_000L));
        // Hanging up resets the call session.
        assertFalse(policy.shouldConnectOnCallState(true, true, "IDLE", WATCH_MAC, 15_000L));
        // Within cooldown: suppressed.
        assertFalse(policy.shouldConnectOnCallState(true, true, "RINGING", WATCH_MAC, 17_000L));
        // After cooldown: triggers cleanly again.
        assertTrue(policy.shouldConnectOnCallState(true, true, "RINGING", WATCH_MAC, 18_000L));
    }

    @Test public void triggersOnceOnOutgoingCall() {
        CallHfpPolicy policy = new CallHfpPolicy();
        assertTrue(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 1_000L));
        assertFalse(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 2_000L));
        assertFalse(policy.shouldConnectOnCallState(true, true, "IDLE", WATCH_MAC, 5_000L));
        assertTrue(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 10_000L));
    }

    @Test public void respectsDisabledFlagBluetoothAndMacWithoutPoisoningSession() {
        CallHfpPolicy policy = new CallHfpPolicy();
        assertFalse(policy.shouldConnectOnCallState(false, true, "RINGING", WATCH_MAC, 1_000L));
        assertFalse(policy.shouldConnectOnCallState(true, false, "RINGING", WATCH_MAC, 1_500L));
        assertFalse(policy.shouldConnectOnCallState(true, true, "RINGING", "", 2_000L));
        assertFalse(policy.shouldConnectOnCallState(true, true, "UNKNOWN", WATCH_MAC, 2_500L));
        // Now all prerequisites are met: should still trigger immediately.
        assertTrue(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 3_000L));
    }

    @Test public void resetClearsSessionAndCooldown() {
        CallHfpPolicy policy = new CallHfpPolicy();
        assertTrue(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 1_000L));
        policy.reset();
        assertTrue(policy.shouldConnectOnCallState(true, true, "OFFHOOK", WATCH_MAC, 1_500L));
    }
}
