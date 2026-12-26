package io.github.watchlink.live;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Flattens the inline HTML that apps sometimes embed in notification / focus text.
 *
 * <p>Taobao's live delivery card is one observed source: its {@code miui.focus.param} text arrives
 * as something like {@code <font color="#FF5500">已送达</font>} (the shape produced by
 * {@code Html.toHtml}). The watch live card is plain text, so the markup would be shown verbatim —
 * and worse, the tag characters count against {@link LiveWindowPayload}'s character budget, so the
 * real message gets truncated at the tail.</p>
 *
 * <p>Pure Java on purpose: the whole {@code live} layer is covered by JVM unit tests, which cannot
 * use {@code android.text.Html}. Behaviour matches {@code Html.fromHtml(..., FROM_HTML_MODE_COMPACT)}
 * for the tags apps actually emit: the text is kept, the formatting is dropped, line-break / block
 * tags become spaces and entities are decoded.</p>
 *
 * <p>Only strings that actually contain a known formatting tag are touched, so literal text such as
 * "{@code 3 < 5}" or "{@code a<b}" that merely contains a less-than sign is left alone.</p>
 */
public final class LiveTextHtml {
    /** Formatting tags apps emit in notification text; deliberately a closed list. */
    private static final Pattern INLINE_FORMAT = Pattern.compile(
            "(?i)</?(?:font|span|strong|b|em|i|u|br|p|div|a|small|big|s|strike|sub|sup|mark|h[1-6])"
                    + "(?=[\\s/>])[^>]*>");

    /** Tags that separate words when rendered, so they must not glue adjacent text together. */
    private static final Pattern BREAK_OR_BLOCK = Pattern.compile(
            "(?i)</?(?:br|p|div|li|tr|td|th|h[1-6])(?=[\\s/>])[^>]*>");

    /** Any well-formed-looking tag, stripped once the string is known to contain formatting. */
    private static final Pattern ANY_TAG = Pattern.compile("</?[a-zA-Z][^>]{0,500}>");

    private static final Pattern NAMED_ENTITY = Pattern.compile("&([a-zA-Z][a-zA-Z0-9]{1,10});");
    private static final Pattern DEC_ENTITY = Pattern.compile("&#(\\d{1,7});");
    private static final Pattern HEX_ENTITY = Pattern.compile("&#[xX]([0-9a-fA-F]{1,6});");

    private LiveTextHtml() {}

    /**
     * Returns {@code raw} with inline HTML formatting removed and entities decoded.
     *
     * <p>Idempotent, and a no-op when no known formatting tag is present.</p>
     */
    public static String toPlain(String raw) {
        if (raw == null || raw.isEmpty()) return raw == null ? "" : raw;
        if (!INLINE_FORMAT.matcher(raw).find()) return raw;

        String text = BREAK_OR_BLOCK.matcher(raw).replaceAll(" ");
        text = ANY_TAG.matcher(text).replaceAll("");
        return collapse(decodeEntities(text));
    }

    /** Block tags leave doubled/leading spaces; make the helper's own output tidy. */
    private static String collapse(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        boolean previousSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u00A0') {
                if (out.length() == 0 || previousSpace) continue;
                previousSpace = true;
                out.append(' ');
            } else {
                previousSpace = false;
                out.append(c);
            }
        }
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') end--;
        return out.substring(0, end);
    }

    private static String decodeEntities(String raw) {
        if (raw.indexOf('&') < 0) return raw;
        String decoded = decodeNumeric(raw);
        Matcher matcher = NAMED_ENTITY.matcher(decoded);
        StringBuilder out = new StringBuilder(decoded.length());
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            String replacement = namedEntity(matcher.group(1));
            if (replacement == null) continue;
            out.append(decoded, last, matcher.start()).append(replacement);
            last = matcher.end();
            changed = true;
        }
        if (!changed) return decoded;
        out.append(decoded, last, decoded.length());
        return out.toString();
    }

    private static String decodeNumeric(String raw) {
        String step = replaceCodePoints(raw, DEC_ENTITY, 10);
        return replaceCodePoints(step, HEX_ENTITY, 16);
    }

    private static String replaceCodePoints(String raw, Pattern pattern, int radix) {
        Matcher matcher = pattern.matcher(raw);
        StringBuilder out = new StringBuilder(raw.length());
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            int codePoint;
            try {
                codePoint = Integer.parseInt(matcher.group(1), radix);
            } catch (NumberFormatException overflow) {
                continue;
            }
            if (!Character.isValidCodePoint(codePoint) || codePoint == 0) continue;
            out.append(raw, last, matcher.start());
            out.appendCodePoint(codePoint);
            last = matcher.end();
            changed = true;
        }
        if (!changed) return raw;
        out.append(raw, last, raw.length());
        return out.toString();
    }

    /** The named entities that appear in notification text; unknown names are left untouched. */
    private static String namedEntity(String name) {
        switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp":
            case "ensp":
            case "emsp":
            case "thinsp": return " ";
            case "middot": return "·";
            case "hellip": return "…";
            case "mdash": return "—";
            case "ndash": return "–";
            case "ldquo": return "“";
            case "rdquo": return "”";
            case "lsquo": return "‘";
            case "rsquo": return "’";
            case "times": return "×";
            case "deg": return "°";
            default: return null;
        }
    }
}
