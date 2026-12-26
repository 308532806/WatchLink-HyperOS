package io.github.watchlink.live;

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

    @Test public void capsuleTextFitsItsSmallerBudgetWithoutLosingTheTail() {
        // The watch also shows capsuleContent (24-char limit). The sample must arrive whole there
        // too, otherwise the "complete message" check would fail on the secondary surface.
        LiveWindowPayload open = LiveTestScenarios.takeoutOpen(KEY);
        assertNotNull(open);
        assertEquals(LiveTestScenarios.TAKEOUT_OPEN_TEXT, open.capsuleContent());
        LiveWindowPayload update = LiveTestScenarios.takeoutUpdate(KEY);
        assertNotNull(update);
        assertEquals(LiveTestScenarios.TAKEOUT_UPDATE_TEXT, update.capsuleContent());
    }
}
