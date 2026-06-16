<template>
  <div class="home-banner">
    <!-- 现代消费级 Hero 横幅：克制、高对比排版，替代原白底技术架构图 -->
    <section v-if="images.length <= 1" class="hero-showcase">
      <div class="hero-showcase__content">
        <span class="hero-showcase__eyebrow">精选演艺 · 现场直达</span>
        <h1 class="hero-showcase__title">为热爱，赴每一场现场</h1>
        <p class="hero-showcase__desc">
          覆盖演唱会、话剧歌剧、体育赛事与沉浸展览，实时选座、极速配票与电子票夹一站直达。
        </p>
        <div class="hero-showcase__actions">
          <router-link to="/allType/index" class="hero-cta-primary">
            探索全部演出
            <el-icon :size="14"><ArrowRight /></el-icon>
          </router-link>
          <router-link to="/help/buy-guide" class="hero-cta-secondary">
            购票指南
          </router-link>
        </div>
      </div>
      <div class="hero-showcase__visual" aria-hidden="true">
        <div class="hero-ticket-card">
          <div class="hero-ticket-card__top">
            <span class="badge-live">LIVE PASS</span>
            <span class="badge-seat">在线选座</span>
          </div>
          <div class="hero-ticket-card__title">热门现场 · 巡演季</div>
          <div class="hero-ticket-card__meta">北京 / 上海 / 广州 / 深圳 · 同步开售</div>
          <div class="hero-ticket-card__divider" />
          <div class="hero-ticket-card__bottom">
            <span class="code tf-tabular">TF-2026-LIVE</span>
            <span class="status">官方直连出票</span>
          </div>
        </div>
      </div>
    </section>

    <el-carousel
      v-else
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

    <nav v-if="categories.length" class="category">
      <ul>
        <li v-for="(item, ind) in categories" :key="item.id ?? ind">
          <router-link
            :to="{ path: '/allType/index', query: { type: item.type, name: item.name, id: item.id } }"
            class="category-card"
          >
            <div class="category-card__icon" :class="'icon-bg--' + ((ind % 5) + 1)">
              <el-icon :size="26"><component :is="categoryIcon(item.name)" /></el-icon>
            </div>
            <span class="category-card__name">{{ item.name }}</span>
          </router-link>
        </li>
      </ul>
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

.hero-showcase {
  margin-top: 20px;
  padding: 36px 40px;
  border-radius: var(--tf-radius-lg);
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-xs);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 32px;

  &__content {
    flex: 1;
    min-width: 0;
    max-width: 560px;
  }

  &__eyebrow {
    display: inline-block;
    font-size: var(--tf-text-xs);
    font-weight: 600;
    color: var(--tf-primary-text);
    background: var(--tf-primary-light);
    padding: 4px 10px;
    border-radius: var(--tf-radius-sm);
    margin-bottom: 12px;
  }

  &__title {
    margin: 0 0 10px;
    font-size: 28px;
    font-weight: 800;
    letter-spacing: -0.5px;
    line-height: 1.25;
    color: var(--tf-text-primary);
  }

  &__desc {
    margin: 0 0 22px;
    font-size: var(--tf-text-base);
    line-height: 1.65;
    color: var(--tf-text-secondary);
  }

  &__actions {
    display: flex;
    align-items: center;
    gap: 12px;
    flex-wrap: wrap;
  }

  &__visual {
    flex-shrink: 0;
  }
}

.hero-cta-primary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 40px;
  padding: 0 20px;
  border-radius: var(--tf-radius-control);
  background: var(--tf-primary-strong);
  color: var(--tf-on-primary);
  font-size: var(--tf-text-base);
  font-weight: 600;
  text-decoration: none;
  transition: background-color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);

  &:hover {
    background: var(--tf-primary-hover);
    color: var(--tf-on-primary);
  }

  &:active {
    transform: scale(0.97);
  }
}

.hero-cta-secondary {
  display: inline-flex;
  align-items: center;
  height: 40px;
  padding: 0 18px;
  border-radius: var(--tf-radius-control);
  border: 1px solid var(--tf-border);
  background: var(--tf-surface);
  color: var(--tf-text-primary);
  font-size: var(--tf-text-base);
  font-weight: 500;
  text-decoration: none;
  transition: border-color var(--tf-duration-fast) var(--tf-ease),
    background-color var(--tf-duration-fast) var(--tf-ease);

  &:hover {
    border-color: var(--tf-border-strong);
    background: var(--tf-surface-sunken);
    color: var(--tf-text-primary);
  }
}

.hero-ticket-card {
  width: 300px;
  padding: 20px;
  border-radius: var(--tf-radius-md);
  background: linear-gradient(145deg, #0f172a 0%, #1e293b 100%);
  border: 1px solid rgba(255, 255, 255, 0.1);
  color: #f8fafc;
  box-shadow: var(--tf-shadow-md);

  &__top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 16px;
  }

  .badge-live {
    font-size: 11px;
    font-weight: 700;
    letter-spacing: 0.6px;
    color: #ffffff;
    background: var(--tf-primary-strong);
    padding: 3px 8px;
    border-radius: 4px;
  }

  .badge-seat {
    font-size: 12px;
    color: #cbd5e1;
  }

  &__title {
    font-size: 18px;
    font-weight: 700;
    margin-bottom: 6px;
  }

  &__meta {
    font-size: 12px;
    color: #94a3b8;
  }

  &__divider {
    margin: 16px 0;
    border-top: 1px dashed rgba(255, 255, 255, 0.16);
  }

  &__bottom {
    display: flex;
    align-items: center;
    justify-content: space-between;
    font-size: 12px;

    .code {
      color: #cbd5e1;
      font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    }

    .status {
      color: #34d399;
      font-weight: 600;
    }
  }
}

@media (max-width: 991px) {
  .hero-showcase {
    padding: 28px 24px;

    &__visual {
      display: none;
    }
  }
}

@media (max-width: 767px) {
  .hero-showcase {
    margin-top: 14px;
    padding: 22px 18px;

    &__title {
      font-size: 22px;
    }
  }
}

.carousel-lamp {
  width: 100%;
  margin-top: 20px;
  border-radius: var(--tf-radius-lg);
  overflow: hidden;
  box-shadow: var(--tf-shadow-md);
}

.carousel-item-wrapper {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background: var(--tf-text-primary);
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

.category {
  margin-top: 24px;
  padding: 20px 24px;
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  box-shadow: var(--tf-shadow-sm);
  border: 1px solid var(--tf-border);
  box-sizing: border-box;
  width: 100%;

  ul {
    list-style: none;
    margin: 0;
    padding: 0;
    display: grid;
    grid-template-columns: repeat(10, 1fr);
    gap: 10px;
  }

  li {
    text-align: center;
  }
}

.category-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 10px 4px;
  border-radius: var(--tf-radius-control);
  transition: background-color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);
  cursor: pointer;
  text-decoration: none;

  &:hover {
    background: var(--tf-surface-sunken);

    .category-card__icon {
      transform: translateY(-2px);
    }

    .category-card__name {
      color: var(--tf-primary-text);
    }
  }

  &:active {
    transform: scale(0.97);
  }

  &__icon {
    width: 48px;
    height: 48px;
    border-radius: 12px;
    display: flex;
    align-items: center;
    justify-content: center;
    transition: transform var(--tf-duration) var(--tf-ease);
  }

  &__name {
    font-size: var(--tf-text-sm);
    color: var(--tf-text-primary);
    font-weight: 500;
    transition: color var(--tf-duration-fast) var(--tf-ease);
    white-space: nowrap;
  }
}

.icon-bg--1 { background: var(--tf-tint-blue); color: #2563eb; }
.icon-bg--2 { background: var(--tf-tint-red); color: #dc2626; }
.icon-bg--3 { background: var(--tf-tint-green); color: #059669; }
.icon-bg--4 { background: var(--tf-tint-amber); color: #d97706; }
.icon-bg--5 { background: var(--tf-tint-violet); color: #7c3aed; }

html[data-theme='dark'] {
  .icon-bg--1 { color: #60a5fa; }
  .icon-bg--2 { color: #f87171; }
  .icon-bg--3 { color: #34d399; }
  .icon-bg--4 { color: #fbbf24; }
  .icon-bg--5 { color: #a78bfa; }
}

@media (max-width: 991px) {
  .category ul {
    grid-template-columns: repeat(5, 1fr);
  }
}

@media (max-width: 767px) {
  .category {
    padding: 16px 12px;

    ul {
      grid-template-columns: repeat(4, 1fr);
      gap: 6px;
    }
  }

  .category-card__icon {
    width: 44px;
    height: 44px;
    border-radius: 12px;
  }
}
</style>
