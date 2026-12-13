<template>
  <div class="box-item">
    <div ref="menuEl" class="box-menu" :style="{ top: `${stickyTop}px` }">
      <a
        v-for="tab in tabs"
        :key="tab.id"
        :href="`#${tab.id}`"
        class="menu-children"
        :class="{ menuActive: activeTab === tab.order }"
        :aria-current="activeTab === tab.order ? 'true' : undefined"
        @click.prevent="handleTabClick(tab)"
      >
        <span class="menu-num tf-mono">0{{ tab.order }}</span>
        <span>{{ tab.label }}</span>
      </a>
    </div>

    <div
      v-for="tab in tabs"
      :id="tab.id"
      :key="tab.id"
      class="detail-section"
      :style="{ scrollMarginTop: `${sectionOffset}px` }"
    >
      <div class="section-title tf-display">
        <span class="section-num tf-mono">0{{ tab.order }} /</span>
        <span>{{ tab.sectionTitle }}</span>
      </div>

      <div v-if="tab.id === 'projectDetial'" class="detail-content">
        <!--
          后端 detail 字段实际混存两种格式：
          1) 富文本 HTML（<div class="words">…<img src="//cdn…">）
          2) 单个图片 URL

          不能一律当图片 URL 用 —— 富文本型详情会整块裂图。
          这里按内容形态分流：纯 URL 走 img，其余按 HTML 清洗后渲染。
        -->
        <img
          v-if="detailIsImageUrl"
          :src="detailList.detail"
          alt="活动介绍"
          class="detail-img"
          loading="lazy"
          @error="onImageError"
        />
        <div v-else-if="detailHtml" class="detail-html" v-html="detailHtml"></div>
        <div v-else-if="detailText" class="detail-text">{{ detailText }}</div>
        <TfEmpty v-else size="sm" icon="document" title="暂无活动介绍" />
      </div>

      <div v-else class="rules-grid">
        <template v-if="(tab.id === 'ticketNeed' ? ticketNeedInfo : watchNeedInfo).length">
          <div
            v-for="item in (tab.id === 'ticketNeed' ? ticketNeedInfo : watchNeedInfo)"
            :key="item.name"
            class="rule-card"
          >
            <span class="rule-name">{{ item.name }}</span>
            <div class="rule-value">{{ item.value || '暂无说明' }}</div>
          </div>
        </template>
        <p v-else class="rules-empty">暂无相关须知</p>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 详情页正文：吸顶 Tab + 活动介绍 + 购票须知 + 观演须知。
 *
 * 富文本清洗（DOMPurify）与「detail 字段到底是图片 URL 还是 HTML」的判断
 * 都收在这里，父组件只管取数与传值。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { onImageError } from '@/utils/image'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import type { ProgramDetailVo } from '@/types/api'

interface Props {
  detailList: ProgramDetailVo
  /** detail 字段是否为一个纯图片地址 */
  detailIsImageUrl: boolean
  /** 富文本清洗后的 HTML */
  detailHtml: string
  /** 纯文本活动介绍（非图片 URL 且不含 HTML 标签） */
  detailText?: string
  ticketNeedInfo: Array<{ name: string; value: string }>
  watchNeedInfo: Array<{ name: string; value: string }>
  /** 当前高亮的 Tab 序号（1/2/3） */
  activeTab: number | string
}

const props = defineProps<Props>()

const emit = defineEmits<{
  (e: 'switch-tab', selector: string, order: number): void
  /** 手动滚动导致高亮变化时回传，父组件用它更新 activeTab */
  (e: 'change-active', order: number): void
}>()

const tabs = [
  { id: 'projectDetial', label: '项目详情', sectionTitle: '活动介绍', order: 1 },
  { id: 'ticketNeed', label: '购票须知', sectionTitle: '购票须知', order: 2 },
  { id: 'watchNeed', label: '观演须知', sectionTitle: '观演须知', order: 3 },
] as const

/**
 * 滚动联动（scroll spy）
 *
 * 只有「点 Tab → 滚动」一个方向是不够的：用户自己往下滚到「观演须知」，
 * Tab 仍会停在「项目详情」。这里用 window 的 scroll 事件反向同步。
 *
 * 判定规则：取「顶部已越过吸顶栏下沿」的最后一个可见小节。
 * 不用 intersectionRatio 判大小：活动介绍动辄上万像素，它的可见比例
 * 永远最大，滚到购票须知时高亮还停在项目详情。
 *
 * 用 scroll + requestAnimationFrame 而不是 IntersectionObserver：
 * 后者在「小节高度远大于视口」时只能在进入/离开瞬间回调，
 * 一次 2000px 的跳转它可能一次都不触发，高亮就停在旧值上。
 */
const SECTION_TOP_OFFSET = 150

const sectionEls = ref<HTMLElement[]>([])
const menuEl = ref<HTMLElement | null>(null)
/**
 * 吸顶偏移不能写死 64px：移动端 Header 是两行（实测 111px），
 * 写死会让 Tab 被 Header 盖住约 47px。这里在挂载/缩放时实测，
 * 同时把 scroll-margin-top 一起算出来，锚点跳转才不会停在内容中段。
 */
const stickyTop = ref(64)
const sectionOffset = ref(SECTION_TOP_OFFSET)

function measureOffsets(): void {
  const header = document.querySelector<HTMLElement>('.tf-header')
  const headerHeight = header?.getBoundingClientRect().height ?? (window.innerWidth <= 991 ? 111 : 64)
  const menuHeight = menuEl.value?.offsetHeight ?? 60
  stickyTop.value = Math.round(headerHeight)
  sectionOffset.value = Math.round(headerHeight + menuHeight + 16)
}
/** 点击触发的平滑滚动期间忽略滚动同步，否则中途高亮会来回跳 */
let clicking = false
let clickResetTimer: ReturnType<typeof setTimeout> | null = null
let rafId = 0

function syncActiveByScroll(): void {
  if (clicking) return
  const passed = sectionEls.value.filter(
    (el) => el.getBoundingClientRect().top <= sectionOffset.value,
  )
  // 还没滚过第一个小节时保持第一个高亮，不回退到「都没有」
  const current = passed.length ? passed[passed.length - 1] : sectionEls.value[0]
  if (!current) return
  const tab = tabs.find((item) => item.id === current.id)
  if (tab && tab.order !== Number(props.activeTab)) emit('change-active', tab.order)
}

function onScroll(): void {
  if (rafId) return
  rafId = window.requestAnimationFrame(() => {
    rafId = 0
    syncActiveByScroll()
  })
}

onMounted(() => {
  sectionEls.value = tabs
    .map((tab) => document.querySelector<HTMLElement>(`#${tab.id}`))
    .filter((el): el is HTMLElement => !!el)
  measureOffsets()
  window.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('resize', measureOffsets)
  syncActiveByScroll()
})

onBeforeUnmount(() => {
  window.removeEventListener('scroll', onScroll)
  window.removeEventListener('resize', measureOffsets)
  if (rafId) window.cancelAnimationFrame(rafId)
  if (clickResetTimer) clearTimeout(clickResetTimer)
})

function handleTabClick(tab: (typeof tabs)[number]): void {
  clicking = true
  if (clickResetTimer) clearTimeout(clickResetTimer)
  // 平滑滚动约 400~600ms，留足时间再交还给滚动同步
  clickResetTimer = setTimeout(() => {
    clicking = false
  }, 800)
  emit('switch-tab', tab.id, tab.order)
}
</script>

<style scoped lang="scss">
.box-item {
  padding: 0;
}

.box-menu {
  position: sticky;
  top: 60px;
  z-index: var(--tf-z-sticky);
  display: flex;
  gap: 24px;
  padding: 0;
  margin: 0 0 36px;
  background: var(--tf-paper);
  border-bottom: 1px solid var(--tf-line);

  .menu-children {
    position: relative;
    display: inline-flex;
    align-items: baseline;
    gap: 6px;
    padding: 14px 2px;
    font-size: var(--tf-text-body);
    font-weight: 500;
    color: var(--tf-ink-3);
    text-decoration: none;
    white-space: nowrap;
    transition: color var(--tf-dur-fast) var(--tf-ease);

    .menu-num {
      font-size: var(--tf-text-label);
      color: var(--tf-ink-3);
    }

    &::after {
      content: '';
      position: absolute;
      left: 0;
      right: 0;
      bottom: -1px;
      height: 2px;
      background: var(--tf-ink);
      transform: scaleX(0);
      transform-origin: left center;
      transition: transform var(--tf-dur-base) var(--tf-ease);
    }

    &:hover {
      color: var(--tf-ink);
    }

    &.menuActive {
      color: var(--tf-ink);
      font-weight: 600;

      .menu-num {
        color: var(--tf-ink);
      }

      &::after {
        transform: scaleX(1);
      }
    }
  }
}

.detail-section {
  margin-bottom: 56px;

  &:last-child {
    margin-bottom: 0;
  }
}

.section-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 24px;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
  margin-bottom: 22px;

  .section-num {
    font-size: var(--tf-text-caption);
    font-weight: 500;
    color: var(--tf-ink-3);
  }
}

.detail-content {
  width: 100%;
  overflow: hidden;
  box-sizing: border-box;

  img,
  .detail-img {
    display: block;
    max-width: 100%;
    height: auto;
    margin: 0 auto;
    border-radius: var(--tf-radius-xs);
  }
}

.detail-html,
.detail-text {
  max-width: 66ch;
  font-size: 16px;
  line-height: 1.75;
  color: var(--tf-ink-2);
  word-break: break-word;
}

.detail-text {
  white-space: pre-wrap;
}

.detail-html {

  :deep(img) {
    display: block;
    max-width: 100%;
    height: auto;
    margin: 18px 0;
    border-radius: var(--tf-radius-xs);
  }

  :deep(p) {
    margin: 0 0 14px;
  }

  :deep(table) {
    width: 100%;
    border-collapse: collapse;
  }

  :deep(td),
  :deep(th) {
    border: 1px solid var(--tf-line);
    padding: 10px 12px;
  }

  :deep(a) {
    color: var(--tf-ink);
    text-decoration: underline;
    text-underline-offset: 3px;
  }
}

.rules-grid {
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--tf-line);
}

.rules-empty {
  margin: 0;
  padding: 16px 0;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
}

.rule-card {
  display: grid;
  grid-template-columns: 124px minmax(0, 1fr);
  gap: 20px;
  align-items: baseline;
  padding: 16px 0;
  border-bottom: 1px solid var(--tf-line);

  .rule-name {
    display: block;
    font-size: var(--tf-text-caption);
    font-weight: 500;
    color: var(--tf-ink-3);
  }

  .rule-value {
    max-width: 66ch;
    font-size: var(--tf-text-body);
    color: var(--tf-ink);
    line-height: 1.7;
  }
}

@media (max-width: 767px) {
  .box-menu {
    gap: 16px;
    margin-bottom: 24px;
    overflow-x: auto;
    flex-wrap: nowrap;
  }

  .rule-card {
    grid-template-columns: 1fr;
    gap: 4px;
  }
}
</style>
