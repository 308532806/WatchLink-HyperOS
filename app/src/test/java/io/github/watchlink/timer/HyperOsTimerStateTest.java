package io.github.watchlink.timer;

import io.github.watchlink.live.LiveWindowPayload;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Xiaomi Clock (18.28.0) keeps its countdown in device-protected prefs: timestate/endtime/duration/
 * timerremained. These tests pin the translation into the shared Countdown model and the payloads
 * that reach the watch.
 */
public class HyperOsTimerStateTest {
    private static final long WALL = 1_800_000_000_000L;
    private static final long ELAPSED = 50_000L;
    private static final long TOKEN = 123_456L;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test public void runningCountdownUsesWallClockEndTime() {
        var raw = new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL + 90_000, 120_000, 0);
        Countdown timer = HyperOsTimerState.toCountdown(raw, TOKEN, WALL, ELAPSED);
        assertNotNull(timer);
        assertTrue(timer.valid());
        assertEquals(HyperOsTimerState.TIMER_ID, timer.id());
        assertEquals(TOKEN, timer.firstStart());
        assertEquals(120_000, timer.duration());
        assertEquals(Countdown.Phase.RUNNING, timer.phase());
        // Countdown.value is an elapsedRealtime deadline: elapsed + remaining.
        assertEquals(ELAPSED + 90_000, timer.value());
        assertEquals(90_000, timer.remaining(ELAPSED));
        assertEquals("clock-timer:1:" + TOKEN, timer.key());
    }

    @Test public void runningCountdownTicksDownWithTheWallClock() {
        var raw = new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL + 90_000, 120_000, 0);
        Countdown timer = HyperOsTimerState.toCountdown(raw, TOKEN, WALL, ELAPSED);
        assertNotNull(timer);
        assertEquals(60_000, timer.remaining(ELAPSED + 30_000));
        assertEquals(0, timer.remaining(ELAPSED + 90_000));
    }

    @Test public void pausedCountdownUsesTimerRemainedIgnoringElapsed() {
        var raw = new HyperOsTimerState.Raw(HyperOsTimerState.STATE_PAUSED, 0, 600_000, 200_000);
        Countdown timer = HyperOsTimerState.toCountdown(raw, TOKEN, WALL, ELAPSED);
        assertNotNull(timer);
        assertTrue(timer.valid());
        assertEquals(Countdown.Phase.PAUSED, timer.phase());
        assertEquals(200_000, timer.value());
        assertEquals(200_000, timer.remaining(ELAPSED + 5_000_000));
    }

    @Test public void pausedRemainIsClampedToDuration() {
        var tooBig = new HyperOsTimerState.Raw(HyperOsTimerState.STATE_PAUSED, 0, 60_000, 999_999);
        Countdown clamped = HyperOsTimerState.toCountdown(tooBig, TOKEN, WALL, ELAPSED);
        assertNotNull(clamped);
        assertEquals(60_000, clamped.value());
        var negative = new HyperOsTimerState.Raw(HyperOsTimerState.STATE_PAUSED, 0, 60_000, -5);
        Countdown zero = HyperOsTimerState.toCountdown(negative, TOKEN, WALL, ELAPSED);
        assertNotNull(zero);
        assertEquals(0, zero.value());
    }

    @Test public void stoppedOrRingingStatesShowNothing() {
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_STOP, WALL + 90_000, 120_000, 0), TOKEN, WALL, ELAPSED));
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_TIME_OFF, WALL + 90_000, 120_000, 0), TOKEN, WALL, ELAPSED));
        assertFalse(HyperOsTimerState.isActive(HyperOsTimerState.STATE_STOP));
        assertFalse(HyperOsTimerState.isActive(HyperOsTimerState.STATE_TIME_OFF));
        assertTrue(HyperOsTimerState.isActive(HyperOsTimerState.STATE_RUNNING));
        assertTrue(HyperOsTimerState.isActive(HyperOsTimerState.STATE_PAUSED));
    }

    @Test public void finishedOrInvalidSnapshotsShowNothing() {
        // Running but the wall-clock deadline has passed: the card must close, not go negative.
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL, 120_000, 0), TOKEN, WALL, ELAPSED));
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL - 1, 120_000, 0), TOKEN, WALL, ELAPSED));
        // Missing duration or token cannot form a valid countdown.
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL + 90_000, 0, 0), TOKEN, WALL, ELAPSED));
        assertNull(HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL + 90_000, 120_000, 0), 0, WALL, ELAPSED));
        assertNull(HyperOsTimerState.toCountdown(null, TOKEN, WALL, ELAPSED));
    }

    @Test public void timerCardsCarryTheHyperOsClockPackage() {
        var cards = new TimerCards("com.android.deskclock", true);
        Countdown timer = HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_RUNNING, WALL + 90_000, 120_000, 0),
                TOKEN, WALL, ELAPSED);
        List<LiveWindowPayload> first = cards.reconcile(List.of(timer), ELAPSED, WALL, ZONE, false);
        assertEquals(1, first.size());
        LiveWindowPayload open = first.get(0);
        assertEquals("com.android.deskclock", open.packageName());
        assertEquals(LiveWindowPayload.SOURCE_CLOCK_TIMER, open.source());
        assertEquals(LiveWindowPayload.EVENT_PICK_UP, open.eventType());
        assertEquals("倒计时 · 2 分钟", open.title());
        assertEquals("clock-timer:1:" + TOKEN, open.stableKey());
        assertEquals(25, open.progress());
        // Ticking mode shows the remaining clock so the watch visibly counts down.
        assertTrue(open.text(), open.text().startsWith("剩 01:30 · 预计 "));
        assertTrue(open.text(), open.text().endsWith(" 结束"));
        // The crescent shows capsuleTitle only: it must carry the ticking remaining time.
        assertEquals("倒计时 · 剩 01:30", open.capsuleTitle());

        var pausedCards = new TimerCards("com.android.deskclock", true);
        Countdown paused = HyperOsTimerState.toCountdown(
                new HyperOsTimerState.Raw(HyperOsTimerState.STATE_PAUSED, 0, 120_000, 45_000), TOKEN + 1, WALL, ELAPSED);
        LiveWindowPayload pausedCard = pausedCards.reconcile(List.of(paused), ELAPSED, WALL, ZONE, false).get(0);
        assertEquals("倒计时 · 已暂停", pausedCard.capsuleTitle());
        assertEquals("已暂停 · 剩余 00:45", pausedCard.text());

        List<LiveWindowPayload> closed = cards.reconcile(List.of(), ELAPSED + 1, WALL + 1, ZONE, false);
        assertEquals(1, closed.size());
        assertEquals(LiveWindowPayload.OP_CLOSE, closed.get(0).operation());
        assertEquals("com.android.deskclock", closed.get(0).packageName());

        // The static close used by the Health bridge must be able to carry the same package.
        assertEquals("com.android.deskclock",
                TimerCards.close(open.stableKey(), "com.android.deskclock").packageName());
        // ColorOS callers keep the historical default.
        assertEquals("com.coloros.alarmclock", TimerCards.close(open.stableKey()).packageName());
    }

    @Test public void tickingModeRefreshesEverySecondWhileRunning() {
        var cards = new TimerCards("com.android.deskclock", true);
        Countdown timer = new Countdown(1, TOKEN, 120_000, Countdown.Phase.RUNNING, ELAPSED + 90_000);

        LiveWindowPayload create = cards.reconcile(List.of(timer), ELAPSED, WALL, ZONE, false).get(0);
        assertEquals(LiveWindowPayload.OP_CREATE, create.operation());
        assertEquals(ELAPSED + 1_000, cards.nextUpdate());
        assertEquals(25, create.progress());

        // Nothing before the one-second tick.
        assertTrue(cards.reconcile(List.of(timer), ELAPSED + 999, WALL + 999, ZONE, false).isEmpty());

        // One second later: UPDATE with a smaller remaining clock; progress is integer percent.
        LiveWindowPayload update = cards.reconcile(List.of(timer), ELAPSED + 1_000, WALL + 1_000, ZONE, false).get(0);
        assertEquals(LiveWindowPayload.OP_UPDATE, update.operation());
        assertEquals("倒计时 · 剩 01:29", update.capsuleTitle());
        assertTrue(update.text().startsWith("剩 01:29 · 预计 "));
        assertEquals(25, update.progress());
        assertEquals(ELAPSED + 2_000, cards.nextUpdate());

        // Another second: progress keeps moving.
        LiveWindowPayload next = cards.reconcile(List.of(timer), ELAPSED + 2_000, WALL + 2_000, ZONE, false).get(0);
        assertEquals(26, next.progress());
        assertEquals("倒计时 · 剩 01:28", next.capsuleTitle());

        // The final tick lands exactly on the deadline and the card closes.
        LiveWindowPayload last = cards.reconcile(List.of(timer), ELAPSED + 90_000, WALL + 90_000, ZONE, false).get(0);
        assertEquals(LiveWindowPayload.OP_CLOSE, last.operation());
    }

    @Test public void tickingModeShowsHoursWhenNeeded() {
        var cards = new TimerCards("com.android.deskclock", true);
        Countdown timer = new Countdown(1, TOKEN, 3_723_000, Countdown.Phase.RUNNING, ELAPSED + 3_723_000);
        LiveWindowPayload card = cards.reconcile(List.of(timer), ELAPSED, WALL, ZONE, false).get(0);
        assertTrue(card.text(), card.text().startsWith("剩 1:02:03 · 预计 "));
        assertEquals("倒计时 · 剩 1:02:03", card.capsuleTitle());
        assertTrue(card.capsuleTitle().length() <= LiveWindowPayload.MAX_CAPSULE_TITLE_LEN);
    }
}
