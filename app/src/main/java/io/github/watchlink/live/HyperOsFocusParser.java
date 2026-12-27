package io.github.watchlink.live;

import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java reader for Xiaomi HyperOS 焦点通知 / 超级岛 payloads.
 *
 * <p>HyperOS has no ColorOS-equivalent card service: an app attaches its live-activity state to an
 * <em>ordinary notification</em> as the string extra {@code miui.focus.param}, plus per-image
 * {@code miui.focus.pic_*} extras. Because it is a plain extra, WatchLink reads it from the Huawei
 * Health notification-listener process with no SystemUI hook, no Xiaomi signature and no extra
 * scope — which is strictly less privileged than the ColorOS UMS path it replaces.</p>
 *
 * <p>Only the officially documented keys are touched. The payload is capped by HyperOS at 3072
 * bytes, so a hostile or malformed value can never hand unbounded work to the watch path.</p>
 *
 * <p>Reference: Xiaomi HyperOS developer docs, 岛通知开发指南 (pId=2131) and 常见 Q&amp;A (pId=2146).</p>
 */
public final class HyperOsFocusParser {
    /** The single documented carrier of the focus payload. */
    public static final String EXTRA_FOCUS_PARAM = "miui.focus.param";
    /** Custom-RemoteViews variant; carries a different (non-JSON) schema and is not a live card. */
    public static final String EXTRA_FOCUS_PARAM_CUSTOM = "miui.focus.param.custom";
    /** Media-player island variant. */
    public static final String EXTRA_FOCUS_PARAM_MEDIA = "miui.focus.param.media";
    /** Xiaomi's own hard cap on the payload, measured on {@link #EXTRA_FOCUS_PARAM}. */
    public static final int MAX_PAYLOAD_BYTES = 3072;

    /**
     * Scene hints taken from the documented {@code business} field, mapped to watch card types.
     *
     * <p>Food delivery is {@link LiveWindowPayload#EVENT_DELIVERY}, not the pickup-code template:
     * the PICK_UP path compacts title/body to a single 10-cell line to protect a pickup code, which
     * turned a Taobao delivery card's "预计 12:30 送达 骑手已取餐" into "预计 12:30…". Express and
     * parcel stay PICK_UP because those cards are pickup-code cards.</p>
     */
    private static final String[][] BUSINESS_HINTS = {
            {"takeout", LiveWindowPayload.EVENT_DELIVERY},
            {"delivery", LiveWindowPayload.EVENT_DELIVERY},
            {"express", LiveWindowPayload.EVENT_PICK_UP},
            {"parcel", LiveWindowPayload.EVENT_PICK_UP},
            {"taxi", LiveWindowPayload.EVENT_QUEUE},
            {"flight", LiveWindowPayload.EVENT_QUEUE},
            {"train", LiveWindowPayload.EVENT_QUEUE},
            {"movie", LiveWindowPayload.EVENT_QUEUE},
            {"queue", LiveWindowPayload.EVENT_QUEUE},
            {"download", LiveWindowPayload.EVENT_QUEUE},
    };

    private HyperOsFocusParser() {}

    /** True when this value looks like a HyperOS focus payload object. */
    public static boolean isFocusPayload(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_PAYLOAD_BYTES * 4) return false;
        int index = 0;
        while (index < raw.length() && Character.isWhitespace(raw.charAt(index))) index++;
        return index < raw.length() && raw.charAt(index) == '{';
    }

    /** True for package identities that must never produce a watch live card. */
    public static boolean isExcludedPackage(String pkg) {
        if (pkg == null) return true;
        String lower = pkg.trim().toLowerCase(Locale.ROOT);
        return lower.equals(PantanalFluidParser.SOFTWARE_STORE)
                || lower.equals("com.xiaomi.market")
                || lower.equals("com.android.deskclock")
                || lower.equals("com.coloros.alarmclock")
                || lower.equals("com.huawei.health")
                // Never echo our own notification back as a watch card. Taken from BuildConfig so a
                // renamed applicationId cannot silently stop excluding this module.
                || lower.equals(io.github.watchlink.BuildConfig.APPLICATION_ID.toLowerCase(Locale.ROOT));
    }

    /**
     * Converts a {@code miui.focus.param} value into a watch payload, or {@code null} when the
     * payload has no usable title/content. Text is read from the documented {@code param_v2}
     * {@code baseInfo} block, falling back to the legacy top-level {@code title}/{@code content}
     * overrides that older HyperOS builds still emit.
     */
    public static LiveWindowPayload parse(String stableKey, String packageName, String appLabel,
                                          String raw, int notificationFlags) {
        if (!isFocusPayload(raw) || isExcludedPackage(packageName)) return null;
        Map<String, Object> root = SimpleJson.parseObject(raw);
        if (root == null) return null;

        Map<String, Object> v2 = child(root, "param_v2");
        Map<String, Object> base = child(v2, "baseInfo");

        // A cancelled island is an explicit close, not an update.
        if (bool(root, "cancel") || bool(v2, "cancel")) {
            return closeOf(stableKey, packageName, notificationFlags);
        }

        String title = firstNonEmpty(
                string(base, "title"),
                string(root, "title"),
                string(v2, "aodTitle"));
        String content = firstNonEmpty(
                string(base, "content"),
                string(root, "content"),
                string(base, "frontTitle"));
        if (title == null && content == null) return null;

        String business = safe(string(v2, "business"));
        String display = title == null ? appLabelOrSafe(appLabel, content) : title;
        int progress = integer(v2, "progress", -1);
        String eventType = eventTypeFor(business, display, content);

        // 弦月窗/胶囊 has its own text, independent of the card title and body. HyperOS carries the
        // phone-side island wording in param_island (sometimes inside param_v2, sometimes beside it)
        // and a short ticker; prefer those over echoing the card title, which for delivery cards is
        // often just the brand ("淘宝闪购") and left the crescent showing nothing useful.
        Map<String, Object> island = child(v2, "param_island");
        if (island == null) island = child(root, "param_island");
        String[] islandText = islandCapsuleText(island);
        String ticker = firstNonEmpty(string(v2, "ticker"), string(root, "ticker"));
        String status = content == null ? "" : content;

        String capsuleTitle = firstNonEmpty(islandText[0], ticker);
        String capsuleContent = islandText[1];
        boolean foldCapsule = true;
        if (capsuleTitle == null) {
            boolean brandOnly = LiveWindowPayload.EVENT_DELIVERY.equals(eventType)
                    && isBrandOnlyTitle(display, appLabel);
            if (brandOnly && !status.isEmpty()) {
                // Promote the status line to the primary capsule slot and demote the brand to the
                // secondary one, so the crescent shows the message instead of only "淘宝闪购".
                capsuleTitle = status;
                if (capsuleContent == null) capsuleContent = display;
                // The demoted brand is not something the user needs to scroll past.
                foldCapsule = false;
            } else {
                capsuleTitle = display;
            }
        }
        if (capsuleContent == null) capsuleContent = status;
        if (foldCapsule && !LiveWindowPayload.EVENT_PICK_UP.equals(eventType)) {
            capsuleTitle = joinCapsule(capsuleTitle, capsuleContent);
        }

        return new LiveWindowPayload(
                LiveWindowPayload.SOURCE_DAEMON,
                stableKey,
                packageName,
                display,
                status,
                capsuleTitle,
                capsuleContent == null ? "" : capsuleContent,
                eventType,
                progress,
                LiveWindowPayload.OP_CREATE);
    }

    /**
     * Reads the phone-side island text (超级岛 / 胶囊) from {@code param_island}.
     *
     * <p>Field names mirror what the phone itself renders and what WristKit reads: left text info
     * for the headline, right text info as secondary, and a fixed-width digit block used by
     * countdown-style islands. Each element may be {@code null}.</p>
     */
    private static String[] islandCapsuleText(Map<String, Object> island) {
        if (island == null) return new String[]{null, null};
        Map<String, Object> big = child(island, "bigIslandArea");
        if (big == null) return new String[]{null, null};

        Map<String, Object> leftText = child(child(big, "imageTextInfoLeft"), "textInfo");
        String title = firstNonEmpty(string(leftText, "title"));
        String content = firstNonEmpty(string(leftText, "content"));

        Map<String, Object> rightText = child(child(big, "imageTextInfoRight"), "textInfo");
        content = firstNonEmpty(content, string(rightText, "title"), string(rightText, "content"));

        Map<String, Object> digit = child(big, "fixedWidthDigitInfo");
        if (digit != null) {
            String value = string(digit, "digit");
            String caption = string(digit, "content");
            if (value != null) {
                title = firstNonEmpty(title, caption == null ? value : (value + " " + caption));
            }
        }
        return new String[]{title, content};
    }

    /** True when the card title is only the app/shop brand, e.g. "淘宝闪购" vs app label "淘宝". */
    private static boolean isBrandOnlyTitle(String title, String appLabel) {
        if (title == null || appLabel == null) return false;
        String candidate = title.trim();
        String label = appLabel.trim();
        if (candidate.isEmpty() || label.isEmpty()) return false;
        return candidate.equalsIgnoreCase(label)
                || candidate.startsWith(label)
                || label.startsWith(candidate);
    }

    /**
     * Folds the secondary capsule text into the primary line.
     *
     * <p>The watch's crescent window (弦月窗) renders {@code capsuleTitle} in one line and scrolls
     * it when it is too long; {@code capsuleContent} does not appear there. When both exist and the
     * combined line still fits the capsule-title budget (32 characters), show them together as
     * "主文案 · 副文案". Otherwise the primary line is kept intact — the message matters more than
     * the detail. The full wording remains available in the card title/text.</p>
     */
    private static String joinCapsule(String primary, String secondary) {
        if (primary == null || primary.isEmpty()) return secondary == null ? primary : secondary;
        if (secondary == null || secondary.isEmpty() || secondary.equals(primary)) return primary;
        String joined = primary + " · " + secondary;
        return joined.length() <= LiveWindowPayload.MAX_CAPSULE_TITLE_LEN ? joined : primary;
    }

    /** Explicit close card for a focus payload that was removed or marked cancelled. */
    public static LiveWindowPayload closeOf(String stableKey, String packageName, int notificationFlags) {
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_DAEMON, stableKey, packageName,
                "", "", "", "", LiveWindowPayload.EVENT_QUEUE, -1, LiveWindowPayload.OP_CLOSE);
    }

    /**
     * Maps HyperOS's documented {@code business} token to a watch card event type. Unknown tokens
     * fall back to a queue-style card, which is the safe neutral presentation.
     */
    private static String eventTypeFor(String business, String title, String content) {
        String haystack = (business + " " + safe(title) + " " + safe(content)).toLowerCase(Locale.ROOT);
        for (String[] hint : BUSINESS_HINTS) {
            if (haystack.contains(hint[0])) return hint[1];
        }
        return LiveWindowPayload.EVENT_QUEUE;
    }

    private static String appLabelOrSafe(String appLabel, String fallback) {
        return appLabel != null && !appLabel.isBlank() ? appLabel.trim() : safe(fallback);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Map<String, Object> owner, String key) {
        if (owner == null) return null;
        Object value = owner.get(key);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static String string(Map<String, Object> owner, String key) {
        if (owner == null) return null;
        Object value = owner.get(key);
        if (value instanceof String text && !text.isBlank()) {
            // Flatten inline HTML here, not only in LiveWindowPayload's sanitizer: a title made of
            // nothing but a styled empty tag must read as absent so firstNonEmpty can fall through
            // to the next candidate instead of swallowing the real text.
            String plain = LiveTextHtml.toPlain(text).trim();
            return plain.isEmpty() ? null : plain;
        }
        return null;
    }

    private static int integer(Map<String, Object> owner, String key, int fallback) {
        if (owner == null) return fallback;
        Object value = owner.get(key);
        if (value instanceof Number number) return number.intValue();
        return fallback;
    }

    private static boolean bool(Map<String, Object> owner, String key) {
        if (owner == null) return false;
        Object value = owner.get(key);
        if (value instanceof Boolean flag) return flag;
        return value instanceof String text && "true".equalsIgnoreCase(text.trim());
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static String safe(String value) { return value == null ? "" : value; }
}
