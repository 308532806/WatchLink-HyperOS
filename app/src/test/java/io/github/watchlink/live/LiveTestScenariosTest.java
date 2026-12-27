package io.github.watchlink.live;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The in-app "外卖实况测试" must exercise the real fix: raw focus JSON full of {@code <font>}
 * markup, parsed and sanitized exactly like a live Taobao notification. A clean hand-written
 * payload would pass even if the parser regressed.
 */
public class LiveTestScenariosTest {
    private static final String KEY = "watchlink:live-self-test";

    @Test public void samplesReallyCarryInlineMarkup() {
        assertTrue(LiveTestScenarios.TAKEOUT_OPEN_RAW.contains("<font"));
        assertTrue(LiveTestScenarios.TAKEOUT_UPDATE_RAW.contains("<font"));
    }

    @Test public void openStageArrivesAsCleanDeliveryText() {
        LiveWindowPayload card = LiveTestScenarios.takeoutOpen(KEY);
        assertNotNull(card);
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_TITLE, card.title());
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_TEXT, card.text());
        assertFalse(card.title().contains("<"));
        assertFalse(card.text().contains("<"));
        assertEquals(LiveWindowPayload.EVENT_DELIVERY, card.eventType());
        assertEquals(LiveWindowPayload.OP_CREATE, card.operation());
        assertEquals("DELIVERY", card.businessKind());
        assertEquals(LiveTestScenarios.TAKEOUT_PACKAGE, card.packageName());
    }

    @Test public void updateStageIsAnUpdateOnTheSameKeyAndIsAlsoClean() {
        LiveWindowPayload open = LiveTestScenarios.takeoutOpen(KEY);
        LiveWindowPayload update = LiveTestScenarios.takeoutUpdate(KEY);
        assertNotNull(open);
        assertNotNull(update);
        assertEquals(LiveTestScenarios.TAKEOUT_UPDATE_TEXT, update.text());
        assertFalse(update.text().contains("<"));
        assertEquals(LiveWindowPayload.OP_UPDATE, update.operation());
        assertEquals(open.stableKey(), update.stableKey());
        assertEquals(open.packageName(), update.packageName());
    }

    @Test public void wireJsonCarriesNoMarkup() {
        LiveWindowPayload open = LiveTestScenarios.takeoutOpen(KEY);
        assertNotNull(open);
        var root = SimpleJson.parseObject(open.toSmartEdgeJson());
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_TITLE, root.get("title"));
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_TEXT, root.get("text"));
        assertFalse(open.toSmartEdgeJson().contains("<font"));
    }

    @Test public void capsuleTextComesFromTheIslandNotFromTheBrandTitle() {
        // Regression: the crescent window used to show only "淘宝闪购" because capsuleTitle was
        // filled with the card title. The phone-side island wording is what it should carry.
        LiveWindowPayload open = LiveTestScenarios.takeoutOpen(KEY);
        assertNotNull(open);
        // The crescent is a single line and scrolls long text, so the secondary text is folded
        // into the primary line. The samples exceed the legacy 20-character capsule cap on purpose:
        // the old clip is what used to hide the watch's scrolling behaviour.
        assertTrue(open.capsuleTitle().length() > 20);
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_LINE, open.capsuleTitle());
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_CONTENT, open.capsuleContent());
        assertNotEquals(open.title(), open.capsuleTitle());

        LiveWindowPayload update = LiveTestScenarios.takeoutUpdate(KEY);
        assertNotNull(update);
        assertTrue(update.capsuleTitle().length() > 20);
        assertEquals(LiveTestScenarios.TAKEOUT_UPDATE_CAPSULE_LINE, update.capsuleTitle());
        assertEquals(LiveTestScenarios.TAKEOUT_UPDATE_CAPSULE_CONTENT, update.capsuleContent());
    }

    @Test public void wireJsonPutsTheMessageInTheCapsuleSlots() {
        LiveWindowPayload open = LiveTestScenarios.takeoutOpen(KEY);
        assertNotNull(open);
        var root = SimpleJson.parseObject(open.toSmartEdgeJson());
        Map<?, ?> capsule = (Map<?, ?>) root.get("notification.live.capsule");
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_LINE,
                capsule.get("notification.live.capsuleTitle"));
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_CONTENT,
                capsule.get("notification.live.capsuleContent"));
        Map<?, ?> feature = (Map<?, ?>) root.get("notification.live.feature");
        // No progress on these samples -> basic text template, which reads titleText/contentText.
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_LINE,
                feature.get("notification.live.feature.titleText"));
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_CAPSULE_CONTENT,
                feature.get("notification.live.feature.contentText"));
    }
}
