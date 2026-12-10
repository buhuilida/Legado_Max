package io.legado.app.model.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ParagraphBubbleParser] 单元测试。
 *
 * 覆盖 dp: 协议、书源自带 `src,{option}` 老格式、非气泡图片（必须原样透传）
 * 以及“强制软件气泡”开关关闭时的行为（同样必须原样透传）。
 */
class ParagraphBubbleParserTest {

    @Test
    fun `dp 协议解析出气泡地址与点击脚本`() {
        val result = ParagraphBubbleParser.parse(
            """dp:12,{"pclick":"java.showBrowser('u')","status":"normal"}""",
        )
        assertTrue(result.isBubble)
        assertTrue(result.renderSrc.startsWith("bubble://paragraph?"))
        assertTrue(result.renderSrc.contains("num=12"))
        assertTrue(result.renderSrc.contains("status=normal"))
        assertEquals("12", result.displayText)
        assertEquals("java.showBrowser('u')", result.click)
    }

    @Test
    fun `dp 协议没有 option 时只有数量`() {
        val result = ParagraphBubbleParser.parse("dp:7")
        assertTrue(result.isBubble)
        assertTrue(result.renderSrc.contains("num=7"))
        assertEquals("normal", result.status)
        assertNull(result.click)
    }

    @Test
    fun `dp 协议 emphasis 状态与自定义颜色`() {
        val result = ParagraphBubbleParser.parse(
            """dp:3,{"status":"emphasis","color":"#ff0000"}""",
        )
        assertTrue(result.renderSrc.contains("status=emphasis"))
        assertTrue(result.renderSrc.contains("displayColor=%23ff0000"))
    }

    @Test
    fun `dp 协议 displayText 覆盖数量`() {
        val result = ParagraphBubbleParser.parse("""dp:12,{"displayText":"18+"}""")
        assertEquals("18+", result.displayText)
        assertTrue(result.renderSrc.contains("num=18%2B"))
    }

    @Test
    fun `dp 协议显示文本去掉 html 标签`() {
        val result = ParagraphBubbleParser.parse("""dp:1,{"displayText":"<b>9</b>"}""")
        assertEquals("9", result.displayText)
    }

    @Test
    fun `老格式 style=TEXT 图片转气泡并保留 click`() {
        val src =
            """https://x.com/b.svg,{"style":"TEXT","type":"comment","num":"6","click":"showCmt()"}"""
        val result = ParagraphBubbleParser.parse(src)
        assertTrue(result.isBubble)
        assertEquals("showCmt()", result.click)
    }

    @Test
    fun `老格式依赖 createSvg 的 count 参数`() {
        val src = """https://x.com/b.png,{"style":"TEXT","type":"comment","click":"createSvg(1,2,3,42)"}"""
        val result = ParagraphBubbleParser.parse(src)
        assertTrue(result.isBubble)
        assertEquals("42", result.displayText)
    }

    @Test
    fun `老格式非 TEXT 样式透传为普通图片`() {
        val src = """https://x.com/a.jpg,{"style":"CONTAIN","type":"comment"}"""
        val result = ParagraphBubbleParser.parse(src)
        assertFalse(result.isBubble)
        assertEquals(src, result.renderSrc)
        assertNull(result.click)
    }

    @Test
    fun `普通图片原样透传`() {
        val src = "https://x.com/a.jpg"
        val result = ParagraphBubbleParser.parse(src)
        assertFalse(result.isBubble)
        assertEquals(src, result.renderSrc)
        assertNull(result.click)
    }

    @Test
    fun `关闭强制软件气泡时 dp 协议也透传`() {
        val src = """dp:12,{"pclick":"showCmt()"}"""
        val result = ParagraphBubbleParser.parse(src, forceSoftwareBubble = false)
        assertFalse(result.isBubble)
        assertEquals(src, result.renderSrc)
        assertNull(result.click)
    }

    @Test
    fun `已是气泡地址时不重复转换`() {
        val src = "bubble://paragraph?num=3&status=normal"
        val result = ParagraphBubbleParser.parse(src)
        assertTrue(result.isBubble)
        assertEquals(src, result.renderSrc)
        assertNull(result.click)
    }

    @Test
    fun `clickOf 只取点击脚本且不受开关限制`() {
        assertEquals(
            "showCmt()",
            ParagraphBubbleParser.clickOf("""dp:2,{"pclick":"showCmt()"}"""),
        )
        assertEquals(
            "open()",
            ParagraphBubbleParser.clickOf("""https://x.com/a.png,{"click":"open()"}"""),
        )
        assertNull(ParagraphBubbleParser.clickOf("https://x.com/a.jpg"))
    }

    @Test
    fun `shouldRunJs 只对含 js 字段的段评入口生效`() {
        assertTrue(
            ParagraphBubbleParser.shouldRunJs("""https://x.com/a.png,{"style":"TEXT","js":"gen()"}"""),
        )
        assertFalse(
            ParagraphBubbleParser.shouldRunJs("""https://x.com/a.png,{"style":"CONTAIN","js":"gen()"}"""),
        )
        assertFalse(ParagraphBubbleParser.shouldRunJs("https://x.com/a.png"))
    }
}
