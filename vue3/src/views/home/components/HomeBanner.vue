<template>
  <div class="home-banner">
    <section v-if="images.length <= 1" class="hero-editorial">
      <div class="hero-editorial__inner">
        <div class="hero-editorial__content">
          <div class="hero-editorial__eyebrow">
            <span class="tf-label">BOX OFFICE · 2026 SEASON</span>
            <TfStatus label="实时开票中" tone="stamp" />
          </div>
          <h1 class="hero-editorial__title tf-display">为热爱，赴每一场现场</h1>
          <p class="hero-editorial__desc">
            覆盖演唱会、话剧歌剧、体育赛事与沉浸展览，实时选座、极速配票与电子票夹一站直达。
          </p>
          <div class="hero-editorial__actions">
            <router-link to="/allType/index" class="tf-btn tf-btn--stamp tf-btn--lg">
              <span>探索全部演出</span>
              <span aria-hidden="true">→</span>
            </router-link>
            <router-link to="/help/buy-guide" class="tf-btn tf-btn--outline tf-btn--lg">
              购票指南
            </router-link>
          </div>
        </div>

        <div class="hero-editorial__visual" aria-hidden="true">
          <div class="hero-stub-stack">
            <div class="hero-stub-ghost" />
            <TfTicketStub eyebrow="ADMIT ONE · LIVE PASS" code="TF-2026-0815" class="hero-stub-main">
              <div class="stub-show-title tf-display">热门现场 · 巡演季</div>
              <p class="stub-show-meta">北京 · 上海 · 广州 · 深圳 · 同步开售</p>
              <dl class="stub-specs">
                <div class="stub-specs__item">
                  <dt>SEAT</dt>
                  <dd class="tf-mono">在线选座</dd>
                </div>
                <div class="stub-specs__item">
                  <dt>DELIVERY</dt>
                  <dd class="tf-mono">电子票夹</dd>
                </div>
                <div class="stub-specs__item">
                  <dt>GATE</dt>
                  <dd class="tf-mono">A-01</dd>
                </div>
              </dl>
              <template #footer>
                <div class="stub-foot-row">
                  <TfStatus label="官方直连出票" tone="success" />
                  <span class="tf-mono stub-foot-tag">VERIFIED</span>
                </div>
              </template>
            </TfTicketStub>
          </div>
        </div>
      </div>
    </section>

    <div v-else class="carousel-wrap">
      <el-carousel
        :height="bannerHeight"
        :autoplay="true"
        :interval="5000"
        arrow="hover"
        class="carousel-lamp"
      >
        <el-carousel-item v-for="item in images" :key="item">
          <div class="carousel-item-wrapper">
            <img :src="item" alt="" aria-hidden="true" class="carousel-bg-blur" />
            <img :src="item" :alt="imageAlt" class="carousel-img" fetchpriority="high" />
          </div>
        </el-carousel-item>
      </el-carousel>
    </div>

    <nav v-if="categories.length" class="category-rail" aria-label="演出分类">
      <div class="category-rail__inner">
        <ul class="category-rail__list">
          <li v-for="(item, ind) in categories" :key="item.id ?? ind">
            <router-link
              :to="{ path: '/allType/index', query: { type: item.type, name: item.name, id: item.id } }"
              class="category-rail__item"
            >
              <span class="category-rail__num tf-mono">{{ String(ind + 1).padStart(2, '0') }}</span>
              <span class="category-rail__name">{{ item.name }}</span>
            </router-link>
          </li>
        </ul>
      </div>
    </nav>
  </div>
</template>

<script setup lang="ts">
/**
 * 首页顶部：Banner 轮播 + 一级分类导航。
 *
 * 分类图标不能依赖精灵图 `/src/assets/section/sprit.png`：
 * 该文件在仓库中不存在，构建后 CSS 仍保留源码绝对路径，会导致首页 10 个分类
 * 图标全部 404；这里按分类名映射 Element Plus 图标，底色仍由 .icon-bg--N 的令牌提供。
 */
import {
  ArrowRight,
  Basketball,
  Coffee,
  MagicStick,
  MapLocation,
  Medal,
  Microphone,
  Present,
  Reading,
  Star,
  Tickets,
} from '@element-plus/icons-vue'
import TfTicketStub from '@/components/ui/TfTicketStub.vue'
import TfStatus from '@/components/ui/TfStatus.vue'
import type { ProgramCategoryItem } from '@/types/api'
import { computed, onMounted, onUnmounted, ref } from 'vue'

interface Props {
  /** 轮播图地址，单张时自动关掉轮播动效 */
  images: string[]
  /** 一级分类 */
  categories: ProgramCategoryItem[]
  imageAlt?: string
}

withDefaults(defineProps<Props>(), { imageAlt: 'TicketFlow 票务 Banner' })

/**
 * 轮播高度
 *
 * el-carousel 的 height 是 prop，Element Plus 会把它写成容器上的**内联样式**，
 * 内联样式优先级高于任何选择器，所以之前在媒体查询里写
 * `:deep(.el-carousel__container){height:180px}` 完全无效 ——
 * 手机上容器始终 440px，而图片按 object-fit:contain 只有 183px 高，
 * 下面 257px 全是深色底，看着像渲染失败。
 *
 * 这里改成随视口算出的响应式值，桌面/平板/手机分别是 440/280/180。
 */
const BANNER_HEIGHT_WIDE = 440
const BANNER_HEIGHT_TABLET = 280
const BANNER_HEIGHT_MOBILE = 180

const viewportWidth = ref(window.innerWidth)
const bannerHeight = computed(() => {
  if (viewportWidth.value <= 767) return `${BANNER_HEIGHT_MOBILE}px`
  if (viewportWidth.value <= 991) return `${BANNER_HEIGHT_TABLET}px`
  return `${BANNER_HEIGHT_WIDE}px`
})

let resizeTimer: ReturnType<typeof setTimeout> | null = null
function handleResize(): void {
  // resize 每帧都会触发，节流到 120ms 一次，避免拖动窗口时反复触发重排
  if (resizeTimer) return
  resizeTimer = setTimeout(() => {
    resizeTimer = null
    viewportWidth.value = window.innerWidth
  }, 120)
}

onMounted(() => window.addEventListener('resize', handleResize, { passive: true }))
onUnmounted(() => {
  window.removeEventListener('resize', handleResize)
  if (resizeTimer) clearTimeout(resizeTimer)
})

const CATEGORY_ICONS: Record<string, unknown> = {
  演唱会: Microphone,
  话剧歌剧: Reading,
  体育: Basketball,
  儿童亲子: Present,
  展览休闲: Coffee,
  音乐会: Tickets,
  曲苑杂坛: Star,
  舞蹈芭蕾: Medal,
  二次元: MagicStick,
  旅游展览: MapLocation,
}

/** 未命中的分类回退到通用票券图标，避免出现空白块 */
function categoryIcon(name: string): unknown {
  return CATEGORY_ICONS[name] ?? Tickets
}
</script>

<style scoped lang="scss">
.home-banner {
  width: 100%;
}

.hero-editorial {
  width: 100%;
  border-bottom: 1px solid var(--tf-line);
}

.hero-editorial__inner {
  max-width: var(--tf-max-width-wide);
  margin: 0 auto;
  padding: 64px var(--tf-grid-margin) 72px;
  display: grid;
  grid-template-columns: minmax(0, 7fr) minmax(0, 5fr);
  align-items: center;
  gap: 56px;
}

.hero-editorial__content {
  min-width: 0;
}

.hero-editorial__eyebrow {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 24px;
}

.hero-editorial__title {
  margin: 0 0 22px;
  font-size: var(--tf-text-hero);
  font-weight: 600;
  line-height: 1.12;
  letter-spacing: -0.025em;
  color: var(--tf-ink);
}

.hero-editorial__desc {
  margin: 0 0 36px;
  max-width: 44ch;
  font-size: var(--tf-text-lead);
  line-height: 1.7;
  color: var(--tf-ink-2);
}

.hero-editorial__actions {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}

.hero-editorial__visual {
  display: flex;
  justify-content: flex-end;
}

.hero-stub-stack {
  position: relative;
  width: 100%;
  max-width: 396px;
  padding-top: 12px;
  padding-right: 12px;
}

.hero-stub-ghost {
  position: absolute;
  top: 0;
  right: 0;
  left: 16px;
  bottom: 14px;
  background: var(--tf-paper-sunken);
  border: 1px solid var(--tf-line);
  border-radius: var(--tf-radius-sm);
}

.hero-stub-main {
  position: relative;
  z-index: 1;
}

.stub-show-title {
  font-size: 24px;
  font-weight: 600;
  line-height: 1.25;
  color: var(--tf-ink);
  margin-bottom: 6px;
}

.stub-show-meta {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  margin: 0 0 18px;
}

.stub-specs {
  margin: 0;
  padding-top: 14px;
  border-top: 1px solid var(--tf-line);
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.stub-specs__item {
  dt {
    font-family: var(--tf-font-mono);
    font-size: var(--tf-text-label);
    letter-spacing: 0.1em;
    color: var(--tf-ink-3);
    margin-bottom: 4px;
  }

  dd {
    margin: 0;
    font-size: var(--tf-text-caption);
    font-weight: 500;
    color: var(--tf-ink);
  }
}

.stub-foot-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.stub-foot-tag {
  font-size: var(--tf-text-label);
  letter-spacing: 0.12em;
  color: var(--tf-ink-3);
}

.carousel-wrap {
  max-width: var(--tf-max-width-wide);
  margin: 24px auto 0;
  padding: 0 var(--tf-grid-margin);
}

.carousel-lamp {
  width: 100%;
  border-radius: var(--tf-radius-sm);
  overflow: hidden;
  border: 1px solid var(--tf-line);
}

.carousel-item-wrapper {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background: var(--tf-ink);
}

.carousel-bg-blur {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  filter: blur(28px) brightness(0.65);
  transform: scale(1.15);
  user-select: none;
  pointer-events: none;
}

.carousel-img {
  position: relative;
  z-index: 2;
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

/* 分类编号轨：无框通栏 + 细线 */
.category-rail {
  width: 100%;
  border-bottom: 1px solid var(--tf-line);
}

.category-rail__inner {
  max-width: var(--tf-max-width-wide);
  margin: 0 auto;
  padding: 0 var(--tf-grid-margin);
}

.category-rail__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  overflow-x: auto;
  scrollbar-width: none;

  &::-webkit-scrollbar {
    display: none;
  }
}

.category-rail__item {
  position: relative;
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  padding: 18px 8px;
  text-decoration: none;
  color: var(--tf-ink-2);
  white-space: nowrap;
  transition: color var(--tf-dur-fast) var(--tf-ease);

  &::after {
    content: '';
    position: absolute;
    left: 8px;
    right: 8px;
    bottom: 0;
    height: 2px;
    background: var(--tf-ink);
    transform: scaleX(0);
    transform-origin: left center;
    transition: transform var(--tf-dur-base) var(--tf-ease);
  }

  &:hover {
    color: var(--tf-ink);

    .category-rail__num {
      color: var(--tf-ink);
    }

    &::after {
      transform: scaleX(1);
    }
  }
}

.category-rail__num {
  font-size: var(--tf-text-label);
  color: var(--tf-ink-3);
  letter-spacing: 0.06em;
  transition: color var(--tf-dur-fast) var(--tf-ease);
}

.category-rail__name {
  font-size: var(--tf-text-body);
  font-weight: 500;
}

@media (max-width: 1024px) {
  .hero-editorial__inner {
    grid-template-columns: 1fr;
    padding: 48px 24px 52px;
    gap: 36px;
  }

  .hero-editorial__visual {
    justify-content: flex-start;
  }

  .category-rail__inner {
    padding: 0 24px;
  }
}

@media (max-width: 767px) {
  .hero-editorial__inner {
    padding: 36px 16px 40px;
    gap: 28px;
  }

  .hero-editorial__title {
    font-size: 36px;
  }

  .hero-editorial__desc {
    font-size: var(--tf-text-body);
    margin-bottom: 24px;
  }

  .hero-editorial__visual {
    display: none;
  }

  .category-rail__inner {
    padding: 0 16px;
  }

  .category-rail__item {
    padding: 14px 6px;
  }

  .category-rail__name {
    font-size: var(--tf-text-caption);
  }
}
</style>
