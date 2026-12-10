package io.legado.app.model.review

import com.google.gson.Gson
import io.legado.app.model.ParagraphBubbleRenderer
import io.legado.app.model.analyzeRule.AnalyzeUrl.Companion.paramPattern
import okio.ByteString.Companion.decodeBase64
import java.io.ByteArrayOutputStream

/**
 * 段评气泡入口解析器。
 *
 * 书源有两种写法把“段评入口”塞进正文：
 * 1. `dp:<数量>,{option}` —— 独占一类协议，option 里可带 `pclick`/`click` 脚本；
 * 2. `图片地址,{option}` —— 老格式，靠 `style=TEXT` / `type` / 点击脚本特征判定是不是段评入口。
 *
 * 解析结果统一成 [ParagraphBubbleRenderer] 认识的 `bubble://paragraph?...` 地址，
 * 并把书源给的点击脚本原样带出，由调用方决定怎么执行（原生阅读执行 JS，
 * Web 书架交给 /getReview 在 App 侧执行）。
 *
 * 这里的实现刻意不碰任何 Android API（原实现用 `Uri.decode`/`HtmlCompat`/`Base64`），
 * 以便在纯 JVM 单测里验证；行为与原 `TextChapterLayout` 内的私有实现保持一致。
 */
object ParagraphBubbleParser {

    /** `dp:` 协议前缀 */
    const val DP_PREFIX = "dp:"

    const val STATUS_NORMAL = "normal"
    const val STATUS_EMPHASIS = "emphasis"

    /** 已知的段评入口类型（书源自定义 type 取值） */
    val KNOWN_TYPES = setOf(
        "qd",
        "fqpl",
        "fanqie",
        "cmt",
        "comment",
        "comments",
        "review",
        "paragraph",
        "paragraphcomment",
    )

    private val HTML_TAG_REGEX = Regex("<[^>]*>")

    private val ALPHA_NUM_SAFE = ('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('-', '.', '_', '~')

    private val HEX = "0123456789ABCDEF".toCharArray()

    private val optionGson by lazy { Gson() }

    private val DISPLAY_PARAM_REGEX = Regex(
        """(?:^|[?&,])(?:displayText|num|count|text|label)=([^&,\s]{1,48})""",
        RegexOption.IGNORE_CASE,
    )

    private val COLOR_PARAM_REGEX = Regex(
        """(?:^|[?&,])(?:displayColor|color)=([^&,\s]{1,32})""",
        RegexOption.IGNORE_CASE,
    )

    private val CREATE_SVG_COUNT_REGEX = Regex(
        """createSvg2?\s*\((?:[^,)]*,){3}\s*([0-9]{1,8})""",
        RegexOption.IGNORE_CASE,
    )

    private val SVG_TEXT_REGEX = Regex(
        """<text\b[^>]*>(.*?)</text>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /**
     * 气泡解析结果。
     *
     * @property src 原始 `<img src>`，Web 侧点击段评时要把它回传给 App 端重新解析。
     * @property renderSrc 可直接交给图片加载的地址；命中气泡时为 `bubble://paragraph?...`，
     *   否则与 [src] 相同（表示“不是段评入口”，调用方按普通图片处理）。
     * @property click 书源给的点击脚本（`pclick` 优先），没有则为 null。未命中气泡时恒为 null。
     */
    data class Result(
        val src: String,
        val renderSrc: String,
        val click: String?,
        val displayText: String? = null,
        val status: String = STATUS_NORMAL,
        val color: String? = null,
    ) {
        /** [renderSrc] 是否为气泡地址 */
        val isBubble: Boolean get() = renderSrc.startsWith(ParagraphBubbleRenderer.SCHEME_PREFIX)

        /** 本次解析是否真的把原始地址转换成了气泡地址（已是气泡地址时为 false） */
        val converted: Boolean get() = isBubble && !src.startsWith(ParagraphBubbleRenderer.SCHEME_PREFIX)
    }

    /**
     * 解析一段 `<img src>`。
     *
     * @param forceSoftwareBubble 对应「强制使用软件气泡」开关。关闭时原样透传，
     *   与原生阅读的行为保持一致（该开关关闭后连 `dp:` 也不转换）。
     */
    fun parse(src: String, forceSoftwareBubble: Boolean = true): Result {
        if (src.isBlank()) return notBubble(src)
        if (!forceSoftwareBubble) return notBubble(src)
        if (src.startsWith(ParagraphBubbleRenderer.SCHEME_PREFIX)) return notBubble(src)
        if (src.startsWith(DP_PREFIX, ignoreCase = true)) return parseDp(src)
        val urlMatcher = paramPattern.matcher(src)
        if (!urlMatcher.find()) return notBubble(src)
        val renderSrc = src.substring(0, urlMatcher.start())
        val option = optionOf(src.substring(urlMatcher.end())) ?: return notBubble(src)
        if (!isCandidate(renderSrc, option)) return notBubble(src)
        val displayText = extractDisplayText(src, renderSrc, option) ?: return notBubble(src)
        return buildBubble(src, displayText, option)
    }

    /**
     * 只取点击脚本，不做气泡转换、也不受「强制软件气泡」开关影响。
     * Web 书架判断某个图片能不能弹段评时用。
     */
    fun clickOf(src: String): String? {
        val option = option(src) ?: return null
        return option.clickScript()
    }

    /** 取出 `src` 尾部 option 里的 `js` 字段（原样，不执行） */
    fun jsOf(src: String): String? = option(src)?.valueIgnoreCase("js")?.takeIf { it.isNotBlank() }

    /** 是否值得为它执行 `js` 字段（含 js 字段且像段评入口） */
    fun shouldRunJs(src: String): Boolean {
        val urlMatcher = paramPattern.matcher(src)
        if (!urlMatcher.find()) return false
        val option = optionOf(src.substring(urlMatcher.end())) ?: return false
        if (option.valueIgnoreCase("js").isNullOrBlank()) return false
        // 与原生 isJsBubbleSrc 一致：style=TEXT、已知 type、或点击脚本像段评，三者取其一
        val style = option.valueIgnoreCase("style")
        if (style.equals("TEXT", ignoreCase = true)) return true
        val type = option.valueIgnoreCase("type").orEmpty().lowercase()
        return type in KNOWN_TYPES || option.clickLike()
    }

    /** 解析 `dp:` 协议：`dp:<数量>,{option}` */
    private fun parseDp(src: String): Result {
        val payload = src.substring(DP_PREFIX.length).trim()
        val optionIndex = payload.indexOf(",{")
        val count = if (optionIndex >= 0) payload.substring(0, optionIndex).trim() else payload
        val option = if (optionIndex >= 0) {
            optionOf(payload.substring(optionIndex + 1)).orEmpty()
        } else {
            emptyMap()
        }
        val displayText = extractDisplayText(src, src, option) ?: count
        if (displayText.isBlank()) return notBubble(src)
        return buildBubble(src, displayText, option)
    }

    private fun buildBubble(src: String, displayText: String, option: Map<String, String>): Result {
        val status = option.valueIgnoreCase("status")?.takeIf { it.isNotBlank() } ?: STATUS_NORMAL
        val color = extractColor(src, src, option)
        val encodedText = encodeComponent(displayText)
        val colorQuery = color?.let { "&displayColor=${encodeComponent(it)}" }.orEmpty()
        val renderSrc = buildString {
            append(ParagraphBubbleRenderer.SCHEME_PREFIX)
            append("?displayText=").append(encodedText)
            append("&num=").append(encodedText)
            append("&status=").append(encodeComponent(status))
            append(colorQuery)
        }
        return Result(src, renderSrc, option.clickScript(), displayText, status, color)
    }

    /** 判断图片是否像段评入口 */
    private fun isCandidate(
        src: String,
        option: Map<String, String>,
        rawSrc: String = src,
    ): Boolean {
        val style = option.valueIgnoreCase("style")
        val styleText = style.equals("TEXT", ignoreCase = true)
        if (!style.isNullOrBlank() && !styleText) return false
        val type = option.valueIgnoreCase("type").orEmpty().lowercase()
        val clickLike = option.clickLike()
        val dataSvg = rawSrc.trimStart().startsWith("data:image/svg+xml", ignoreCase = true)
        return type in KNOWN_TYPES || clickLike || (styleText && dataSvg)
    }

    /** 从 option、点击脚本、参数串、内联 SVG 里拿气泡显示文本 */
    private fun extractDisplayText(
        src: String,
        renderSrc: String,
        option: Map<String, String>,
    ): String? {
        option.displayText()?.let { return it }
        option.clickScript()?.let { extractTextFromScript(it) }?.let { return it }
        listOf(src, renderSrc).distinct().forEach { source ->
            DISPLAY_PARAM_REGEX.find(source)?.groupValues?.getOrNull(1)?.let {
                normalizeText(percentDecode(it))?.let { value -> return value }
            }
            val sourcePart = source.substringBeforeOption()
            decodeDataSvg(sourcePart)?.let { svg -> extractTextFromSvg(svg)?.let { return it } }
        }
        return null
    }

    private fun extractColor(
        src: String,
        renderSrc: String,
        option: Map<String, String>,
    ): String? {
        listOf("displayColor", "color").forEach { key ->
            normalizeText(option.valueIgnoreCase(key).orEmpty())?.let { return it }
        }
        listOf(src, renderSrc).distinct().forEach { source ->
            COLOR_PARAM_REGEX.find(source)?.groupValues?.getOrNull(1)?.let {
                normalizeText(percentDecode(it))?.let { value -> return value }
            }
        }
        return null
    }

    private fun extractTextFromScript(script: String): String? {
        if (script.isBlank()) return null
        return CREATE_SVG_COUNT_REGEX.find(script)?.groupValues?.getOrNull(1)?.let(::normalizeText)
    }

    private fun extractTextFromSvg(svg: String): String? {
        val texts = SVG_TEXT_REGEX.findAll(svg).mapNotNull { normalizeText(it.groupValues[1]) }.toList()
        return texts.firstOrNull { text -> text.any { it.isDigit() } }
            ?: texts.singleOrNull()
            ?: texts.firstOrNull()
    }

    private fun decodeDataSvg(sourcePart: String): String? {
        if (!sourcePart.startsWith("data:image/svg+xml", ignoreCase = true)) return null
        return runCatching {
            if (sourcePart.contains(";base64,", ignoreCase = true)) {
                sourcePart.substringAfter(";base64,").decodeBase64()?.utf8()
            } else {
                percentDecode(sourcePart.substringAfter(",", ""))
            }
        }.getOrNull()
    }

    private fun option(src: String): Map<String, String>? {
        val urlMatcher = paramPattern.matcher(src)
        if (!urlMatcher.find()) return null
        return optionOf(src.substring(urlMatcher.end()))
    }

    private fun optionOf(optionStr: String): Map<String, String>? = runCatching {
        optionGson.fromJson(optionStr, Map::class.java)?.map { (key, value) ->
            key.toString() to value?.toString().orEmpty()
        }?.toMap()
    }.getOrNull()

    private fun notBubble(src: String) = Result(src, src, null)

    private fun Map<String, String>.valueIgnoreCase(key: String): String? = entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    private fun Map<String, String>.clickScript(): String? = valueIgnoreCase("pclick")?.takeIf { it.isNotBlank() }
        ?: valueIgnoreCase("click")?.takeIf { it.isNotBlank() }

    private fun Map<String, String>.clickLike(): Boolean {
        val click = listOfNotNull(valueIgnoreCase("click"), valueIgnoreCase("pclick"))
            .joinToString(separator = "\n")
            .lowercase()
        return click.contains("showcmt(") ||
            click.contains("showcomment(") ||
            click.contains("showreview(") ||
            click.contains("paragraph")
    }

    private fun Map<String, String>.displayText(): String? {
        listOf("displayText", "num", "\$num", "\${num}", "{{num}}", "count", "text", "label")
            .forEach { key ->
                normalizeText(valueIgnoreCase(key).orEmpty())?.let { return it }
            }
        return null
    }

    private fun String.substringBeforeOption(): String {
        val matcher = paramPattern.matcher(this)
        return if (matcher.find()) substring(0, matcher.start()) else this
    }

    /** 规范化气泡文本：去标签、去实体、trim、限制长度 */
    private fun normalizeText(raw: String): String? = htmlToText(raw).takeIf { it.isNotBlank() }?.take(24)

    private fun htmlToText(raw: String): String {
        if (raw.isEmpty()) return raw
        return unescapeHtml(raw.replace(HTML_TAG_REGEX, "")).replace('\u00A0', ' ').trim()
    }

    private fun unescapeHtml(raw: String): String {
        if ('&' !in raw) return raw
        return raw.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    /** 按 URI 组件编码（只保留 unreserved 字符），与 `Uri.decode` 对称 */
    private fun encodeComponent(value: String): String {
        val out = StringBuilder(value.length)
        value.toByteArray(Charsets.UTF_8).forEach { byte ->
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (code < 0x80 && char in ALPHA_NUM_SAFE) {
                out.append(char)
            } else {
                out.append('%').append(HEX[code shr 4]).append(HEX[code and 0x0F])
            }
        }
        return out.toString()
    }

    private fun percentDecode(raw: String): String {
        if ('%' !in raw) return raw
        val out = ByteArrayOutputStream(raw.length)
        var index = 0
        while (index < raw.length) {
            val char = raw[index]
            if (char == '%' && index + 2 < raw.length) {
                val code = raw.substring(index + 1, index + 3).toIntOrNull(16)
                if (code != null) {
                    out.write(code)
                    index += 3
                    continue
                }
            }
            val bytes = char.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            index++
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
