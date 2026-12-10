<template>
  <header class="tf-header">
    <div class="tf-header__inner">
      <router-link to="/index" class="tf-header__logo" aria-label="TicketFlow 首页">
        <TfLogo :height="32" />
      </router-link>

      <nav class="tf-header__nav">
        <router-link to="/index" class="tf-header__nav-item">首页</router-link>
        <router-link to="/allType/index" class="tf-header__nav-item">分类</router-link>
      </nav>

      <CityPicker />

      <HeaderSearch />

      <button
        type="button"
        class="theme-btn"
        :class="{ 'theme-btn--dark': isDark }"
        :aria-pressed="isDark"
        :title="isDark ? '切换为亮色模式' : '切换为暗色模式'"
        aria-label="切换暗黑或亮色主题"
        @click="toggleTheme"
      >
        <el-icon :size="15">
          <Moon v-if="isDark" />
          <Sunny v-else />
        </el-icon>
      </button>

      <HeaderUserMenu />
    </div>
  </header>
</template>

<script setup lang="ts">
/**
 * 全站顶栏。
 *
 * 六块职责分开，本文件只保留骨架与主题切换按钮。注意不要把这几个组件的
 * 样式抄回本文件：scoped 样式只作用于自己模板里的元素，抄进来也命中不到
 * CityPicker 的 .city-dropdown / .city-grid / .city-hot-chip，是纯死代码。
 *
 * 拆分如下：
 * - CityPicker       城市选择（已有独立组件，样式自带）
 * - HeaderSearch     搜索框（关键词只进 URL query）
 * - HeaderUserMenu   头像下拉 / 登录注册
 * 本文件只保留骨架与主题切换按钮。
 */
import { Moon, Sunny } from '@element-plus/icons-vue'
import TfLogo from '@/components/brand/TfLogo.vue'
import CityPicker from './CityPicker.vue'
import HeaderSearch from './HeaderSearch.vue'
import HeaderUserMenu from './HeaderUserMenu.vue'
import { useTheme } from '@/composables/useTheme'

const { isDark, toggleTheme } = useTheme()
</script>

<style scoped lang="scss">
.tf-header {
  position: sticky;
  top: 0;
  z-index: var(--tf-z-header);
  width: 100%;
  height: var(--tf-header-height);
  background: var(--tf-header-bg);
  border-bottom: 1px solid var(--tf-line);
  transition: height var(--tf-dur-base) var(--tf-ease),
    border-color var(--tf-dur-base) var(--tf-ease);

  &__inner {
    max-width: var(--tf-max-width-wide);
    margin: 0 auto;
    height: 100%;
    display: flex;
    align-items: center;
    gap: 20px;
    padding: 0 var(--tf-grid-margin);
  }

  &__logo {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    text-decoration: none;
    color: var(--tf-ink);

    &:hover {
      color: var(--tf-ink);
    }
  }

  &__nav {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
    height: 100%;

    &-item {
      position: relative;
      display: inline-flex;
      align-items: center;
      height: 100%;
      font-size: var(--tf-text-body);
      font-weight: 500;
      color: var(--tf-ink-2);
      text-decoration: none;
      padding: 0 10px;
      transition: color var(--tf-dur-fast) var(--tf-ease);

      &::after {
        content: '';
        position: absolute;
        left: 10px;
        right: 10px;
        bottom: 0;
        height: 2px;
        background: var(--tf-ink);
        transform: scaleX(0);
        transform-origin: left center;
        transition: transform var(--tf-dur-base) var(--tf-ease);
      }

      &:hover {
        color: var(--tf-ink);
      }

      &.router-link-active {
        color: var(--tf-ink);
        font-weight: 600;

        &::after {
          transform: scaleX(1);
        }
      }
    }
  }
}

@supports (animation-timeline: scroll()) {
  @keyframes tf-header-shrink {
    from {
      height: 64px;
      border-bottom-color: var(--tf-line);
    }
    to {
      height: 56px;
      border-bottom-color: var(--tf-line-strong);
    }
  }

  @media (min-width: 992px) {
    .tf-header {
      animation: tf-header-shrink linear both;
      animation-timeline: scroll(root);
      animation-range: 0 120px;
    }
  }
}

.theme-btn {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  padding: 0;
  color: var(--tf-ink-2);
  cursor: pointer;
  border-radius: var(--tf-radius-sm);
  border: 1px solid var(--tf-line);
  background: transparent;
  user-select: none;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    border-color: var(--tf-line-strong);
    color: var(--tf-ink);
    background: var(--tf-paper-sunken);
  }

  &:active {
    transform: translateY(1px);
  }
}

@media (max-width: 991px) {
  .tf-header {
    height: auto;
  }

  .tf-header__inner {
    flex-wrap: wrap;
    height: auto;
    gap: 8px 12px;
    padding: 8px 16px;
  }

  .tf-header__inner::before {
    content: '';
    order: 3;
    flex: 0 0 100%;
    height: 0;
  }

  .tf-header__nav {
    order: 4;
    flex-shrink: 0;
    height: 34px;
  }

  .tf-header__logo :deep(.tf-logo) {
    height: 28px !important;
  }
}

@media (max-width: 767px) {
  .tf-header__inner {
    padding: 8px 14px;
    gap: 6px 8px;
  }

  .tf-header__logo :deep(.tf-logo) {
    height: 24px !important;
  }

  .tf-header__nav-item {
    height: 32px;
    padding: 0 8px;
    font-size: var(--tf-text-caption);

    &::after {
      left: 8px;
      right: 8px;
    }
  }

  .theme-btn {
    width: 32px;
    height: 32px;
  }
}
</style>
