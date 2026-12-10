# Web 书架段评气泡

> 适用范围：Web 书架（`modules/web` + 内置 HTTP 服务）阅读正文里的段评入口。
> 状态：仍然有效（2026-12 落地）。原生阅读侧的段评气泡见 `highlight-rule-architecture.md` 与 `bubbleHelp.md`。

## 要解决的问题

很多书源在正文里塞段评入口，写法有两种：

1. `dp:` 协议：`<img src="dp:12,{"pclick":"...","status":"normal"}">`
2. 老格式：`<img src="https://.../b.svg,{"style":"TEXT","type":"comment","click":"..."}">`

原生阅读把两者都解析成 `bubble://paragraph?...`，由 `ParagraphBubbleRenderer` 按用户气泡包渲染，
点击时执行 `pclick`/`click` 脚本，脚本里通常调 `java.showBrowser(url, html, preloadJs, config)`
弹半屏 WebView 看段评。

Web 书架此前完全没有这条链路：`dp:` 被当成普通图片地址送进 `/image`，渲染成裂图。

## 三个硬约束

1. **浏览器执行不了段评脚本**。`click` 是书源 JS，依赖 Rhino 引擎与 `java` 桥（`java.ajax` / `java.showBrowser`），
   所以“点击 → 取段评页”必须回到 App 进程内执行，浏览器只负责渲染。
2. **气泡必须还是 `<img>`**。Web 阅读进度按“每个 `<img>` 算 1 个字”统计章节内偏移（`ChapterContent.vue` 的
   `chapterPos`），把气泡换成 `span`/`div` 会让整章的分段定位与滚动进度错位。
3. **段评规则用不上**。`ReviewRule`（`book_sources.ruleReview`）已废弃（`stringToReviewRule` 恒返回 null），
   段评内容只能来自书源自己写的脚本。

## 链路

```
书源正文 HTML（dp: / 老格式）
  └─ BookController.getBookContent          ← 归一化，仅 Web 通路
       └─ <img class="review-bubble" src="bubble://paragraph?..." data-review="<原始src>">
            ├─ 渲染：GET /image?path=bubble://...&night=0|1   → ParagraphBubbleRenderer（App 气泡包）
            └─ 点击：GET /getReview?url&index&src
                 └─ ParagraphReviewProvider 执行书源脚本
                      └─ ParagraphReviewPage{url, html, preloadJs}
                           └─ ReviewPanel.vue 半屏面板（srcdoc / iframe / 新标签兜底）
```

## 代码落点

| 位置 | 职责 |
| --- | --- |
| `model/review/ParagraphBubbleParser.kt` | 段评入口解析（`dp:` 协议、老格式候选判定、显示文本与配色提取），纯 JVM、可单测。原生阅读与 Web 共用 |
| `model/review/ParagraphReviewProvider.kt` | 执行 `pclick`/`click` 脚本，截获 `showBrowser` 入参 |
| `api/controller/BookController.kt` | `getBookContent` 内归一化气泡；新增 `getReviewPage`；`/image` 对气泡跳过下载缓存 |
| `web/HttpServer.kt` | `/getReview` 路由（走统一 token 鉴权） |
| `modules/web` `ChapterContent.vue` | 气泡图片走 `/image` 代理（带 `night`），点击委托到 `img[data-review]` |
| `modules/web` `ReviewPanel.vue` | 半屏段评面板 |

`TextChapterLayout` 里原本的私有解析实现已整体搬到 `ParagraphBubbleParser`，阅读页只保留
“把结果接到排版列上”的逻辑，行为不变。

## 关键决策

- **配色跟 Web 主题，不跟 App 主题**：Web 有独立夜间主题（`theme == 6`），气泡渲染走 `/image?night=`，
  `ParagraphBubbleRenderer` 的 `night` 参数覆盖 `AppConfig.isNightTheme`；缓存 key 里带上了这个维度。
  不这么做的话，App 处于夜间模式时 Web 浅色纸面上会出现暗色气泡。
- **点不开就不给点击态**：`data-review` 只在书源确实给了点击脚本时才输出，
  没脚本的气泡只是展示，前端也就不会注册点击。
- **`js` 字段不执行**：含 `js` 的气泡需要逐段请求书源生成 SVG，章节加载会从 1 次请求膨胀到几十次，
  Web 端这类段落按普通图片显示（原生阅读仍会执行）。
- **外站页面嵌入兜底**：优先 `html` + `srcdoc`（脚本已带登录态，最稳）；只有地址时直连 `iframe src`；
  被 `X-Frame-Options` / CSP 拒绝时由面板底部“在浏览器中打开”兜底。

## 已知边界

- `/getReview` 每次点击执行一次源脚本，有网络耗时；当前不做结果缓存（点击频率低，缓存价值不大，
  但同一气泡反复点会重复请求，后续可按 `(bookUrl, chapterIndex, src)` 加短时效缓存）。
- `preloadJs` 已回传但不注入（半屏 WebView 场景的预注入脚本在浏览器里没有对应机制）。
- `java.startBrowser` 这条路径截获不到（`RssJsExtensions` 的同名方法非 open，无法在子类覆盖），
  书源若只用 `startBrowser` 打开段评，Web 端会提示“没有可用的段评页面”。
