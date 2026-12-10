package io.legado.app.model.review

import androidx.annotation.Keep
import com.script.rhino.runScriptWithContext
import io.legado.app.constant.BookType
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.ui.rss.read.RssJsExtensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 段评页面（书源自带的评论区）。
 *
 * @property url 页面地址，也是 [html] 里相对资源的基准地址
 * @property html 书源脚本自己抓好的页面内容；为空表示让宿主直接打开 [url]
 * @property preloadJs 书源要求的预注入脚本（半屏 WebView 场景用得上）
 */
@Keep
data class ParagraphReviewPage(
    val url: String,
    val html: String? = null,
    val preloadJs: String? = null,
)

/**
 * 段评页面获取器。
 *
 * 段评页不是靠规则抓的：书源在正文图片的 `pclick`/`click` 里写一段 JS，原生阅读直接执行它，
 * 脚本内调 `java.showBrowser(url, html, preloadJs, config)` 弹出半屏 WebView。
 * 浏览器里跑不了 Rhino 和这个 java 桥，所以 Web 书架点击气泡时回调 App，
 * 由这里执行同一段脚本，只把 `showBrowser` 的入参截下来回传给浏览器。
 */
object ParagraphReviewProvider {

    private val DIRECT_URL_REGEX = Regex("""^\s*(https?://\S+)\s*$""", RegexOption.IGNORE_CASE)

    /**
     * 执行段评入口脚本并取回页面。
     *
     * @throws NoStackTraceException 书源没给入口，或脚本没有打开任何页面
     */
    suspend fun load(
        book: Book,
        chapter: BookChapter,
        source: BookSource,
        src: String,
    ): ParagraphReviewPage {
        val script = ParagraphBubbleParser.clickOf(src)
            ?.takeIf { it.isNotBlank() }
            ?: throw NoStackTraceException("该书源未提供段评入口")
        // 少数书源直接把地址写在 click 里，不必进脚本引擎
        DIRECT_URL_REGEX.find(script)?.groupValues?.getOrNull(1)?.let {
            return ParagraphReviewPage(it)
        }
        val bridge = ReviewPageBridge(source)
        withContext(Dispatchers.IO) {
            runScriptWithContext {
                source.evalJS(script) {
                    put("java", bridge)
                    put("book", book)
                    put("chapter", chapter)
                    put("result", src)
                }
            }
        }
        return bridge.captured ?: throw NoStackTraceException("该书源的段评脚本没有打开页面")
    }
}

/**
 * 截获 `java.showBrowser(...)` 的 JS 桥。
 *
 * 继承 [RssJsExtensions] 而不是 [io.legado.app.ui.login.SourceLoginJsExtensions]：
 * 后者不是 open 类，而这里只需要把 `showBrowser` 换成本地记录，其余宿主能力照旧可用。
 * 保名（@Keep）是必需的——Rhino 按方法名反射调用，release 包混淆后会直接报找不到函数。
 */
@Keep
private class ReviewPageBridge(source: BaseSource) : RssJsExtensions(null, source, BookType.text) {

    var captured: ParagraphReviewPage? = null
        private set

    @JvmOverloads
    fun showBrowser(
        url: String,
        html: String? = null,
        preloadJs: String? = null,
        config: String? = null,
    ) {
        captured = ParagraphReviewPage(
            url = url,
            html = html?.takeIf { it.isNotBlank() },
            preloadJs = preloadJs?.takeIf { it.isNotBlank() },
        )
    }
}
