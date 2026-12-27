package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The HyperOS focus payload is untrusted input from any app on the device, so the parser must be
 * total and must never invent a card from a value it does not understand.
 */
public class HyperOsFocusParserTest {
    private static final String BASE = "com.example.takeout";

    private static String payload(String body) {
        return "{\"param_v2\":" + body + "}";
    }

    @Test public void documentedBaseInfoBecomesAWatchCard() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:1", BASE, "外卖",
                payload("{\"protocol\":1,\"business\":\"takeout\",\"baseInfo\":"
                        + "{\"title\":\"待取餐\",\"content\":\"3号柜台\"}}"), 2);
        assertNotNull(card);
        assertEquals("待取餐", card.title());
        assertEquals("3号柜台", card.text());
        assertEquals(base(), card.packageName());
        // Food delivery uses the delivery template; PICK_UP compacts the text to one 10-cell line
        // for a pickup code, which truncated Taobao's delivery messages.
        assertEquals(LiveWindowPayload.EVENT_DELIVERY, card.eventType());
        assertEquals(LiveWindowPayload.OP_CREATE, card.operation());
        assertEquals(LiveWindowPayload.SOURCE_DAEMON, card.source());
    }

    @Test public void taobaoDeliveryCardArrivesAsPlainText() {
        // Observed shape: Taobao's live delivery card puts Html.toHtml() output into the focus text.
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:taobao", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"<font color=\\\"#FF5500\\\">已送达</font>\","
                        + "\"content\":\"<font color=\\\"#FF5500\\\">骑手已送达，请及时取餐</font>\"}}"), 2);
        assertNotNull(card);
        assertEquals("已送达", card.title());
        assertEquals("骑手已送达，请及时取餐", card.text());
        assertFalse(card.title().contains("<"));
        assertFalse(card.text().contains("<"));
        assertEquals(LiveWindowPayload.EVENT_DELIVERY, card.eventType());
    }

    @Test public void markupDoesNotConsumeTheCharacterBudgetAndCutOffTheTail() {
        // Each segment carries ~23 characters of <font> markup. Before flattening, 120 characters
        // ran out after four segments and the closing line never reached the watch.
        StringBuilder html = new StringBuilder();
        StringBuilder plain = new StringBuilder();
        for (int i = 1; i <= 6; i++) {
            html.append("<font color=\\\"#FF5500\\\">第").append(i).append("段进度</font>");
            plain.append("第").append(i).append("段进度");
        }
        plain.append("订单已送达");
        html.append("<font color=\\\"#FF5500\\\">订单已送达</font>");
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:long", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝外卖\",\"content\":\""
                        + html + "\"}}"), 2);
        assertNotNull(card);
        assertEquals(plain.toString(), card.text());
        assertTrue("the tail of the message must survive", card.text().endsWith("订单已送达"));
    }

    @Test public void styledEmptyTitleFallsThroughToTheNextFieldInsteadOfBecomingTheCardTitle() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:empty", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"<font color=\\\"#f00\\\"> </font>\","
                        + "\"content\":\"<b>骑手已取餐</b>\"}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐", card.text());
        assertNotEquals("<font color=\"#f00\"> </font>", card.title());
    }

    @Test public void parcelPickupCardsKeepThePickupTemplate() {
        LiveWindowPayload express = HyperOsFocusParser.parse("focus:express", "com.example.parcel", "快递",
                payload("{\"business\":\"express\",\"baseInfo\":{\"title\":\"待取件\",\"content\":\"取件码 8-2-1234\"}}"), 2);
        assertNotNull(express);
        assertEquals(LiveWindowPayload.EVENT_PICK_UP, express.eventType());
        LiveWindowPayload parcel = HyperOsFocusParser.parse("focus:parcel", "com.example.parcel", "快递",
                payload("{\"business\":\"parcel\",\"baseInfo\":{\"title\":\"已到驿站\",\"content\":\"凭码领取\"}}"), 2);
        assertNotNull(parcel);
        assertEquals(LiveWindowPayload.EVENT_PICK_UP, parcel.eventType());
    }

    @Test public void phoneIslandTextFeedsTheCrescentCapsule() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:island", "com.taobao.taobao", "淘宝",
                "{\"param_v2\":{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"预计 12:30 送达，骑手已取餐正赶来\"}},"
                        + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":"
                        + "{\"title\":\"骑手已取餐\",\"content\":\"预计 12:30 送达\"}}}}}", 2);
        assertNotNull(card);
        assertEquals("骑手已取餐 · 预计 12:30 送达", card.capsuleTitle());
        assertEquals("预计 12:30 送达", card.capsuleContent());
        // The card itself still shows the full title/body.
        assertEquals("淘宝闪购", card.title());
        assertEquals("预计 12:30 送达，骑手已取餐正赶来", card.text());
    }

    @Test public void islandInsideParamV2IsReadToo() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:island2", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"骑手已取餐正赶来\"},"
                        + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":{\"title\":\"骑手已取餐\"}}}}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐 · 骑手已取餐正赶来", card.capsuleTitle());
    }

    @Test public void brandOnlyDeliveryTitlePromotesTheStatusToTheCapsuleTitle() {
        // No island text at all: the crescent must not fall back to just the brand name.
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:brand", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"预计 12:30 送达，骑手已取餐正赶来\"}}"), 2);
        assertNotNull(card);
        assertEquals("预计 12:30 送达，骑手已取餐正赶来", card.capsuleTitle());
        assertEquals("淘宝闪购", card.capsuleContent());
        assertEquals("淘宝闪购", card.title());
    }

    @Test public void tickerIsUsedForTheCapsuleWhenThereIsNoIslandText() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:ticker", "com.taobao.taobao", "淘宝",
                "{\"param_v2\":{\"business\":\"takeout\",\"ticker\":\"骑手正在赶来\","
                        + "\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"预计 12:30 送达\"}}}", 2);
        assertNotNull(card);
        assertEquals("骑手正在赶来 · 预计 12:30 送达", card.capsuleTitle());
        assertEquals("预计 12:30 送达", card.capsuleContent());
    }

    @Test public void anInformativeTitleStaysTheCapsuleTitle() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:info", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"骑手已取餐\",\"content\":\"预计 12:30 送达\"}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐 · 预计 12:30 送达", card.capsuleTitle());
        assertEquals("预计 12:30 送达", card.capsuleContent());
    }

    @Test public void longPhoneIslandWordingIsKeptWholeForTheScrollingCrescent() {
        // The Huawei watch crescent scrolls long text. 27 characters would have been clipped to 20
        // by the legacy ColorOS capsule cap, hiding the rest of the message and the scroll itself.
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:scroll", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"骑手正赶来\"},"
                        + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":"
                        + "{\"title\":\"骑手已取餐，预计 12:30 送达\",\"content\":\"请保持电话畅通\"}}}}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐，预计 12:30 送达 · 请保持电话畅通", card.capsuleTitle());
        assertTrue(card.capsuleTitle().length() > 20);
        assertTrue(card.capsuleTitle().length() <= LiveWindowPayload.MAX_CAPSULE_TITLE_LEN);
        assertEquals("请保持电话畅通", card.capsuleContent());
    }

    @Test public void foldingThatWouldExceedTheCapsuleBudgetKeepsThePrimaryLineOnly() {
        // 17 + 3 + 16 = 36 > 32: neither half is cut, but the secondary is not appended either.
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:scrollfold", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"骑手正赶来\"},"
                        + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":"
                        + "{\"title\":\"骑手已取餐，预计 12:30 送达\",\"content\":\"请保持电话畅通，感谢您的耐心等待\"}}}}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐，预计 12:30 送达", card.capsuleTitle());
        assertEquals("请保持电话畅通，感谢您的耐心等待", card.capsuleContent());
    }

    @Test public void oversizedCapsuleTitleIsClippedAtTheLengthBudget() {
        // The crescent is a glance surface: a long paragraph is capped at 32 characters. The full
        // message is still available to the card body.
        String longStatus = "骑手已取餐预计十二点半送达请保持电话畅通感谢您的耐心等待稍后马上就到";
        assertTrue(longStatus.length() > LiveWindowPayload.MAX_CAPSULE_TITLE_LEN);
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:toolong", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"" + longStatus + "\"}}"), 2);
        assertNotNull(card);
        assertEquals(32, LiveWindowPayload.MAX_CAPSULE_TITLE_LEN);
        assertEquals(longStatus.substring(0, 32), card.capsuleTitle());
        assertEquals(32, card.capsuleTitle().length());
        assertEquals(longStatus, card.text());
        assertEquals("淘宝闪购", card.capsuleContent());
    }

    @Test public void longStatusWithoutIslandBecomesTheScrollingCapsuleTitle() {
        String status = "骑手已取餐，预计 12:30 送达，请保持电话畅通";
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:scroll2", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"" + status + "\"}}"), 2);
        assertNotNull(card);
        assertEquals(status, card.capsuleTitle());
        assertTrue(card.capsuleTitle().length() > 20);
        // The demoted brand stays out of the scrolled line.
        assertEquals("淘宝闪购", card.capsuleContent());
    }

    @Test public void secondaryCapsuleTextIsDroppedWhenFoldingWouldExceedTheBudget() {
        // A genuinely oversized pair falls back to the primary line whole; each half is still
        // bounded individually by the 32-character capsule budget.
        String longSecondary = "预计 12:30 送达，骑手已取餐正赶来。".repeat(12);
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:longcap", "com.taobao.taobao", "淘宝",
                payload("{\"business\":\"takeout\",\"baseInfo\":{\"title\":\"淘宝闪购\",\"content\":\"骑手正赶来\"},"
                        + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":"
                        + "{\"title\":\"骑手已取餐\",\"content\":\"" + longSecondary + "\"}}}}}"), 2);
        assertNotNull(card);
        assertEquals("骑手已取餐", card.capsuleTitle());
        assertEquals(longSecondary.substring(0, 32), card.capsuleContent());
        assertTrue(card.capsuleTitle().length() <= LiveWindowPayload.MAX_CAPSULE_TITLE_LEN);
    }

    @Test public void legacyTopLevelTitleAndContentStillParse() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:2", BASE, "打车",
                "{\"title\":\"司机已接单\",\"content\":\"3 分钟到达\"}", 2);
        assertNotNull(card);
        assertEquals("司机已接单", card.title());
        assertEquals("3 分钟到达", card.text());
    }

    @Test public void frontTitleIsUsedWhenNeitherContentNorTopLevelTitleExists() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:3", BASE, "充电",
                payload("{\"baseInfo\":{\"frontTitle\":\"充电中\",\"title\":\"24%\"}}"), 2);
        assertNotNull(card);
        assertEquals("24%", card.title());
        assertEquals("充电中", card.text());
    }

    @Test public void cancelledIslandClosesInsteadOfUpdating() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:4", BASE, "外卖",
                "{\"cancel\":true,\"title\":\"x\",\"content\":\"y\"}", 2);
        assertNotNull(card);
        assertEquals(LiveWindowPayload.OP_CLOSE, card.operation());
        assertEquals("", card.title());
    }

    @Test public void payloadWithoutUsableTextProducesNoCard() {
        assertNull(HyperOsFocusParser.parse("focus:5", BASE, "外卖", payload("{\"protocol\":1}"), 2));
        assertNull(HyperOsFocusParser.parse("focus:6", BASE, "外卖", payload("{\"baseInfo\":{}}"), 2));
        assertNull(HyperOsFocusParser.parse("focus:7", BASE, "外卖", payload("{}"), 2));
    }

    @Test public void excludedPackagesNeverProduceAWatchCard() {
        String body = payload("{\"baseInfo\":{\"title\":\"a\",\"content\":\"b\"}}");
        assertNull(HyperOsFocusParser.parse("focus:8", "com.xiaomi.market", "商店", body, 2));
        assertNull(HyperOsFocusParser.parse("focus:9", "com.android.deskclock", "时钟", body, 2));
        assertNull(HyperOsFocusParser.parse("focus:a", "com.huawei.health", "运动健康", body, 2));
        assertNull(HyperOsFocusParser.parse("focus:b", io.github.watchlink.BuildConfig.APPLICATION_ID,
                "本模块", body, 2));
        assertTrue(HyperOsFocusParser.isExcludedPackage(null));
        // The module must exclude itself regardless of the build's own applicationId.
        assertTrue(HyperOsFocusParser.isExcludedPackage(io.github.watchlink.BuildConfig.APPLICATION_ID));
    }

    @Test public void malformedAndHostilePayloadsAreRejectedWithoutThrowing() {
        assertNull(HyperOsFocusParser.parse("focus:c", BASE, "x", null, 2));
        assertNull(HyperOsFocusParser.parse("focus:d", BASE, "x", "", 2));
        assertNull(HyperOsFocusParser.parse("focus:e", BASE, "x", "not json", 2));
        assertNull(HyperOsFocusParser.parse("focus:f", BASE, "x", "[1,2,3]", 2));
        assertNull(HyperOsFocusParser.parse("focus:g", BASE, "x", "{", 2));
        assertNull(HyperOsFocusParser.parse("focus:h", BASE, "x", "{\"title\":}", 2));
        assertNull(HyperOsFocusParser.parse("focus:i", BASE, "x", "{\"title\":123}", 2));
        // Deeply nested payloads must be refused by SimpleJson's depth guard, not crash the caller.
        assertNull(HyperOsFocusParser.parse("focus:j", BASE, "x", "[".repeat(64) + "]".repeat(64), 2));
    }

    @Test public void oversizePayloadIsRefusedBeforeAnyParsingWork() {
        String huge = "{\"param_v2\":{\"baseInfo\":{\"title\":\"" + "a".repeat(
                HyperOsFocusParser.MAX_PAYLOAD_BYTES * 4) + "\"}}}";
        assertFalse(HyperOsFocusParser.isFocusPayload(huge));
        assertNull(HyperOsFocusParser.parse("focus:k", BASE, "x", huge, 2));
    }

    @Test public void focusPayloadDetectorAcceptsOnlyObjectsWithTolerableWhitespace() {
        assertTrue(HyperOsFocusParser.isFocusPayload("{}"));
        assertTrue(HyperOsFocusParser.isFocusPayload("  \n\t{\"a\":1}"));
        assertFalse(HyperOsFocusParser.isFocusPayload(""));
        assertFalse(HyperOsFocusParser.isFocusPayload("   "));
        assertFalse(HyperOsFocusParser.isFocusPayload("null"));
        assertFalse(HyperOsFocusParser.isFocusPayload("42"));
    }

    @Test public void unknownBusinessFallsBackToNeutralQueuePresentation() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:l", BASE, "某应用",
                payload("{\"business\":\"something_new\",\"baseInfo\":{\"title\":\"t\",\"content\":\"c\"}}"), 2);
        assertNotNull(card);
        assertEquals(LiveWindowPayload.EVENT_QUEUE, card.eventType());
    }

    @Test public void progressIsPropagatedWhenPresent() {
        LiveWindowPayload card = HyperOsFocusParser.parse("focus:m", BASE, "下载",
                payload("{\"business\":\"download\",\"progress\":42,"
                        + "\"baseInfo\":{\"title\":\"下载中\",\"content\":\"42%\"}}"), 2);
        assertNotNull(card);
        assertEquals(42, card.progress());
    }

    @Test public void documentedExtraKeysAreTheOnesRead() {
        assertEquals("miui.focus.param", HyperOsFocusParser.EXTRA_FOCUS_PARAM);
        assertEquals(3072, HyperOsFocusParser.MAX_PAYLOAD_BYTES);
    }

    private static String base() { return "com.example.takeout"; }
}
