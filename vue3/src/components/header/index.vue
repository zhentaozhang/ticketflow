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
        aria-label="切换暗黑或亮色主题"
        @click="toggleTheme"
      >
        <el-icon :size="14">
          <Moon v-if="isDark" />
          <Sunny v-else />
        </el-icon>
        <span class="theme-btn__label">{{ isDark ? '暗黑' : '亮色' }}</span>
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
  z-index: 1000;
  width: 100%;
  height: var(--tf-header-height);
  background: var(--tf-header-bg);
  backdrop-filter: blur(16px);
  -webkit-backdrop-filter: blur(16px);
  border-bottom: 1px solid var(--tf-border);
  box-shadow: var(--tf-header-shadow);

  &__inner {
    max-width: var(--tf-max-width);
    margin: 0 auto;
    height: 100%;
    display: flex;
    align-items: center;
    gap: 20px;
    padding: 0 24px;
  }

  &__logo {
    flex-shrink: 0;
    display: inline-flex;
    align-items: center;
    text-decoration: none;

    &:hover {
      color: var(--tf-text-primary);
    }
  }

  &__nav {
    display: flex;
    gap: 4px;
    flex-shrink: 0;

    &-item {
      font-size: var(--tf-text-base);
      font-weight: 500;
      color: var(--tf-text-secondary);
      text-decoration: none;
      padding: 6px 14px;
      border-radius: var(--tf-radius-control);
      transition: color var(--tf-duration-fast) var(--tf-ease),
        background-color var(--tf-duration-fast) var(--tf-ease);

      &:hover {
        color: var(--tf-text-primary);
        background: var(--tf-surface-sunken);
      }

      &.router-link-active {
        color: var(--tf-primary-text);
        background: var(--tf-primary-light);
        font-weight: 600;
      }
    }
  }
}

.theme-btn {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-family: inherit;
  font-size: var(--tf-text-sm);
  font-weight: 500;
  color: var(--tf-text-secondary);
  cursor: pointer;
  padding: 6px 12px;
  border-radius: var(--tf-radius-full);
  border: 1px solid var(--tf-border);
  background: var(--tf-surface);
  user-select: none;
  transition: border-color var(--tf-duration-fast) var(--tf-ease),
    background-color var(--tf-duration-fast) var(--tf-ease),
    color var(--tf-duration-fast) var(--tf-ease),
    transform var(--tf-duration-fast) var(--tf-ease);

  &:hover {
    border-color: var(--tf-border-strong);
    color: var(--tf-text-primary);
    background: var(--tf-surface-sunken);
  }

  &:active {
    transform: scale(0.96);
  }

  &:focus-visible {
    outline: 2px solid var(--tf-primary);
    outline-offset: 2px;
  }

  &--dark {
    background: var(--tf-surface-sunken);
    border-color: var(--tf-border);
    color: var(--tf-text-primary);
  }
}

/*
 * 窄屏改造说明
 *
 * 窄屏不能靠 display:none 藏功能：把导航藏掉会丢掉「分类」入口，把搜索框
 * 藏掉等于砍掉「找演出」这条主路径，把 HeaderUserMenu 藏掉会让未登录用户
 * 只剩「注册」。
 *
 * 所以 991 以下统一改两行：
 *   第一行 Logo / 城市 / 主题 / 用户
 *   第二行 导航 + 搜索框（占满剩余宽度）
 * 顶栏高度随之从固定 64px 变为自适应，各区块不再互相挤压。
 */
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

  /* 在第一行末尾插入一个「占满整行的空项」强制换行：
     否则导航会被塞在第一行右侧（紧跟在用户菜单后面），第二行只剩一条搜索框。
     伪元素在 flex 里是第一个子项，同 order 时排在最前，正好卡在导航之前。 */
  .tf-header__inner::before {
    content: '';
    order: 3;
    flex: 0 0 100%;
    height: 0;
  }

  .tf-header__nav {
    order: 4;
    flex-shrink: 0;
  }

  .tf-header__logo :deep(.tf-logo) {
    height: 28px !important;
  }
}

@media (max-width: 767px) {
  .tf-header__inner {
    padding: 8px 12px;
  }

  .tf-header__logo :deep(.tf-logo) {
    height: 26px !important;
  }

  .theme-btn__label {
    display: none;
  }
}
</style>
