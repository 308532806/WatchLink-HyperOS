package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Inline HTML in notification text must become plain text for the watch, without touching literal
 * text that merely contains a less-than sign.
 */
public class LiveTextHtmlTest {
    @Test public void styledTextKeepsItsContentAndLosesTheMarkup() {
        assertEquals("已送达", LiveTextHtml.toPlain("<font color=\"#FF5500\">已送达</font>"));
        assertEquals("预计 12:30 送达", LiveTextHtml.toPlain("<font color='#FF5500'>预计 12:30 送达</font>"));
        assertEquals("粗体与斜体", LiveTextHtml.toPlain("<b>粗体</b>与<i>斜体</i>"));
        assertEquals("重要", LiveTextHtml.toPlain("<strong>重要</strong>"));
        assertEquals("带下划线", LiveTextHtml.toPlain("<u>带下划线</u>"));
        assertEquals("强调", LiveTextHtml.toPlain("<EM>强调</EM>"));
    }

    @Test public void uppercaseAndNestedTagsAreHandledLikeTheLowercaseOnes() {
        assertEquals("提示", LiveTextHtml.toPlain("<FONT COLOR=\"#FFF\">提示</FONT>"));
        assertEquals("外层内层", LiveTextHtml.toPlain("<span style=\"x\"><b>外层</b><font color=\"#f00\">内层</font></span>"));
    }

    @Test public void breakAndBlockTagsBecomeSpacesInsteadOfGlueingWords() {
        assertEquals("第一行 第二行", LiveTextHtml.toPlain("第一行<br>第二行"));
        assertEquals("第一行 第二行", LiveTextHtml.toPlain("第一行<br/>第二行"));
        assertEquals("第一行 第二行", LiveTextHtml.toPlain("第一行<BR />第二行"));
        assertEquals("一段 两段", LiveTextHtml.toPlain("<p>一段</p><p>两段</p>"));
        assertEquals("甲 乙", LiveTextHtml.toPlain("<div>甲</div><div>乙</div>"));
    }

    @Test public void entitiesAreDecodedAfterTagsAreRemoved() {
        assertEquals("A & B", LiveTextHtml.toPlain("<b>A &amp; B</b>"));
        assertEquals("1 到 9", LiveTextHtml.toPlain("<b>1&nbsp;到&nbsp;9</b>"));
        assertEquals("Tom's", LiveTextHtml.toPlain("<i>Tom&#39;s</i>"));
        assertEquals("Tom's", LiveTextHtml.toPlain("<i>Tom&apos;s</i>"));
        assertEquals("\"引号\"", LiveTextHtml.toPlain("<b>&quot;引号&quot;</b>"));
        // Escaped markup inside a styled string stays as literal text, as Html.fromHtml would leave it.
        assertEquals("<b>不是标签</b>", LiveTextHtml.toPlain("<i>&lt;b&gt;不是标签&lt;/b&gt;</i>"));
        assertEquals("😀 表情", LiveTextHtml.toPlain("<b>&#x1F600; 表情</b>"));
        assertEquals("中", LiveTextHtml.toPlain("<b>&#20013;</b>"));
    }

    @Test public void plainTextWithMathematicalComparisonsIsUntouched() {
        assertEquals("3 < 5 且 7 > 2", LiveTextHtml.toPlain("3 < 5 且 7 > 2"));
        assertEquals("a<b", LiveTextHtml.toPlain("a<b"));
        assertEquals("价格&优惠", LiveTextHtml.toPlain("价格&优惠"));
        assertEquals("", LiveTextHtml.toPlain(""));
        assertEquals("", LiveTextHtml.toPlain(null));
    }

    @Test public void unknownEntitiesAndMalformedMarkupAreLeftAlone() {
        assertEquals("&zsj; 未知", LiveTextHtml.toPlain("<b>&zsj; 未知</b>"));
        assertEquals("a > b", LiveTextHtml.toPlain("<b>a > b</b>"));
        // Surrogate / out-of-range numeric references are not turned into broken characters.
        assertEquals("&#x110000;", LiveTextHtml.toPlain("<b>&#x110000;</b>"));
    }

    @Test public void conversionIsIdempotent() {
        String once = LiveTextHtml.toPlain("<font color=\"#FF5500\">已送达</font>");
        assertEquals(once, LiveTextHtml.toPlain(once));
    }
}
