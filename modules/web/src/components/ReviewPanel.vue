<template>
  <teleport to="body">
    <div v-if="visible" class="review-mask" @click.self="close">
      <div class="review-panel" :style="panelTheme">
        <div class="review-header">
          <span class="review-title">段评</span>
          <span class="review-close" @click="close">&#10005;</span>
        </div>
        <div class="review-body">
          <div v-if="loading" class="review-tip">正在加载段评…</div>
          <div v-else-if="error" class="review-tip">{{ error }}</div>
          <iframe
            v-else-if="srcdoc"
            class="review-frame"
            :srcdoc="srcdoc"
            sandbox="allow-scripts allow-same-origin allow-popups allow-forms"
          ></iframe>
          <iframe v-else class="review-frame" :src="page.url"></iframe>
        </div>
        <div v-if="!loading && !error && page.url" class="review-footer">
          <span class="review-open" @click="openInNewTab">在浏览器中打开</span>
        </div>
      </div>
    </div>
  </teleport>
</template>

<script setup lang="ts">
import settings from '@/config/themeConfig'
import API from '@api'

/**
 * 段评半屏面板。
 *
 * 段评页由书源脚本在 App 侧抓取（浏览器跑不了 Rhino 与 java 桥），
 * 这里只负责渲染：拿到 html 就用 srcdoc 注入，只有地址就直连 iframe，
 * 外站若禁止被嵌入（X-Frame-Options / CSP），用户可以走底部的“在浏览器中打开”。
 */
const props = defineProps<{
  visible: boolean
  bookUrl: string
  chapterIndex: number
  reviewSrc: string
}>()

const emit = defineEmits(['update:visible'])

const store = useBookStore()
const theme = computed(() => store.config.theme)
const panelTheme = computed(() => ({
  background: settings.themes[theme.value].popup,
}))

const loading = ref(false)
const error = ref('')
const page = ref<{ url: string; html?: string | null }>({ url: '' })

const srcdoc = computed(() => {
  if (!page.value.html) return ''
  // 外站页面里的相对资源要按原地址解析，否则图片/字体全丢
  const base = `<base href="${escapeAttr(page.value.url)}">`
  const meta = '<meta name="viewport" content="width=device-width, initial-scale=1">'
  return base + meta + page.value.html
})

const escapeAttr = (value: string) =>
  value.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;')

const close = () => emit('update:visible', false)

const openInNewTab = () => {
  if (page.value.url) window.open(page.value.url, '_blank', 'noopener')
}

const load = () => {
  error.value = ''
  page.value = { url: '' }
  if (!props.reviewSrc) {
    error.value = '没有拿到段评地址'
    return
  }
  loading.value = true
  API.getReview(props.bookUrl, props.chapterIndex, props.reviewSrc)
    .then(res => {
      if (res.data.isSuccess && res.data.data) {
        page.value = res.data.data
      } else {
        error.value = res.data.errorMsg || '段评加载失败'
      }
    })
    .catch(err => {
      error.value = err?.message || '段评加载失败'
    })
    .finally(() => {
      loading.value = false
    })
}

watch(
  () => props.visible,
  visible => {
    if (visible) load()
  },
)

const onKeyDown = (event: KeyboardEvent) => {
  if (event.key === 'Escape' && props.visible) close()
}
onMounted(() => window.addEventListener('keydown', onKeyDown))
onUnmounted(() => window.removeEventListener('keydown', onKeyDown))
</script>

<style lang="scss" scoped>
.review-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: flex-end;
  background: rgba(0, 0, 0, 0.35);
}

.review-panel {
  display: flex;
  flex-direction: column;
  width: 100%;
  max-height: 72vh;
  min-height: 50vh;
  border-radius: 14px 14px 0 0;
  overflow: hidden;
  box-shadow: 0 -4px 16px rgba(0, 0, 0, 0.18);
}

.review-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  font-size: 14px;
  color: #666;
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
}

.review-close {
  cursor: pointer;
  padding: 0 4px;
  font-size: 15px;
}

.review-body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  background: #fff;
}

.review-frame {
  display: block;
  width: 100%;
  height: 100%;
  border: 0;
}

.review-tip {
  padding: 40px 16px;
  text-align: center;
  font-size: 14px;
  color: #888;
}

.review-footer {
  padding: 8px 16px;
  text-align: right;
  border-top: 1px solid rgba(0, 0, 0, 0.06);
}

.review-open {
  font-size: 13px;
  color: #888;
  cursor: pointer;
}
</style>
