package io.github.watchlink.live;

/**
 * Deterministic fake live-window events used by the in-app tests.
 *
 * <p>The food-delivery scenario replays the shape reported from a real Taobao order on HyperOS:
 * the {@code miui.focus.param} text arrives as {@code Html.toHtml()} output full of
 * {@code <font color="...">} tags. Feeding it through {@link HyperOsFocusParser} exercises the real
 * path — tag flattening, character budget, event classification — rather than a hand-written clean
 * payload that would pass even if the fix regressed.</p>
 *
 * <p>Pure Java so the samples are pinned by JVM unit tests; the host bridge only dispatches the
 * result.</p>
 */
public final class LiveTestScenarios {
    /** Package used for the parser's exclusion rule; never actually notified. */
    public static final String TAKEOUT_PACKAGE = "com.taobao.taobao";
    public static final String TAKEOUT_APP_LABEL = "淘宝";

    /** Expected plain text after cleaning the first stage. */
    public static final String TAKEOUT_OPEN_TITLE = "淘宝闪购";
    public static final String TAKEOUT_OPEN_TEXT = "预计 12:30 送达，骑手已取餐正赶来";
    /** Expected plain text after cleaning the update stage. */
    public static final String TAKEOUT_UPDATE_TEXT = "骑手即将送达，请保持电话畅通，准备取餐";

    /**
     * Phone-side island wording (弦月窗/胶囊), read from param_island, not from the card title.
     * Deliberately longer than the legacy 20-character capsule cap: the Huawei watch crescent
     * scrolls long text, and folding primary + secondary here yields 27 / 25 characters.
     */
    public static final String TAKEOUT_OPEN_CAPSULE_TITLE = "骑手已取餐，预计 12:30 送达";
    public static final String TAKEOUT_OPEN_CAPSULE_CONTENT = "请保持电话畅通";
    public static final String TAKEOUT_UPDATE_CAPSULE_TITLE = "骑手即将送达，请准备取餐";
    public static final String TAKEOUT_UPDATE_CAPSULE_CONTENT = "预计 2 分钟内到达";

    /** Expected single-line capsule shown (and scrolled) in the crescent: primary and secondary folded. */
    public static final String TAKEOUT_OPEN_CAPSULE_LINE =
            TAKEOUT_OPEN_CAPSULE_TITLE + " · " + TAKEOUT_OPEN_CAPSULE_CONTENT;
    public static final String TAKEOUT_UPDATE_CAPSULE_LINE =
            TAKEOUT_UPDATE_CAPSULE_TITLE + " · " + TAKEOUT_UPDATE_CAPSULE_CONTENT;

    /** First stage: styled title and body, exactly the markup that used to leak onto the watch. */
    static final String TAKEOUT_OPEN_RAW =
            "{\"param_v2\":{\"protocol\":1,\"business\":\"takeout\",\"baseInfo\":{"
                    + "\"title\":\"<font color=\\\"#FF5500\\\">淘宝闪购</font>\","
                    + "\"content\":\"<font color=\\\"#FF5500\\\">预计 12:30 送达</font>"
                    + "<font color=\\\"#666666\\\">，骑手已取餐正赶来</font>\"}},"
                    + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":{"
                    + "\"title\":\"骑手已取餐，预计 12:30 送达\",\"content\":\"请保持电话畅通\"}}}}}";

    /** Second stage: the rider is about to arrive; still carries inline markup. */
    static final String TAKEOUT_UPDATE_RAW =
            "{\"param_v2\":{\"protocol\":1,\"business\":\"takeout\",\"baseInfo\":{"
                    + "\"title\":\"<font color=\\\"#FF5500\\\">淘宝闪购</font>\","
                    + "\"content\":\"<font color=\\\"#00AA00\\\">骑手即将送达</font>"
                    + "<font color=\\\"#666666\\\">，请保持电话畅通，准备取餐</font>\"}},"
                    + "\"param_island\":{\"bigIslandArea\":{\"imageTextInfoLeft\":{\"textInfo\":{"
                    + "\"title\":\"骑手即将送达，请准备取餐\",\"content\":\"预计 2 分钟内到达\"}}}}}";

    private LiveTestScenarios() {}

    /** First Taobao-style delivery card, or {@code null} if the sample somehow stops parsing. */
    public static LiveWindowPayload takeoutOpen(String stableKey) {
        return HyperOsFocusParser.parse(stableKey, TAKEOUT_PACKAGE, TAKEOUT_APP_LABEL,
                TAKEOUT_OPEN_RAW, 0);
    }

    /** Follow-up delivery card on the same key, already marked as an update. */
    public static LiveWindowPayload takeoutUpdate(String stableKey) {
        LiveWindowPayload parsed = HyperOsFocusParser.parse(stableKey, TAKEOUT_PACKAGE,
                TAKEOUT_APP_LABEL, TAKEOUT_UPDATE_RAW, 0);
        return parsed == null ? null : parsed.withOperation(LiveWindowPayload.OP_UPDATE);
    }
}
