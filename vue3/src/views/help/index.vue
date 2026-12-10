<template>
  <div class="help-page">
    <div class="help-container">
      <header class="help-hero">
        <h1 class="help-hero__title">{{ SITE.name }} 帮助与服务中心</h1>
        <p class="help-hero__sub">随时为您解答购票、退换、服务条款及公司资讯相关疑问</p>
      </header>

      <div class="help-main">
        <nav class="help-sidebar">
          <div v-for="group in MENU_GROUPS" :key="group.title" class="menu-group">
            <div class="menu-group__title">{{ group.title }}</div>
            <router-link
              v-for="item in group.items"
              :key="item.key"
              :to="{ name: item.routeName }"
              class="menu-item"
              :class="{ 'menu-item--active': isActive(item.key) }"
            >
              <el-icon><component :is="item.icon" /></el-icon>
              <span>{{ item.label }}</span>
            </router-link>
          </div>
        </nav>

        <div class="help-content">
          <!--
            各分区是自己的子路由页面，切换时只换这一块，
            侧栏与页头不重建，地址栏是可分享的真实路径（/help/faq）。
            不要让 8 个面板挤在一个单文件里、靠 route.query.tab 决定渲染哪个，
            那样既不能懒加载也无法在新标签页打开单个条目。
          -->
          <router-view />
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 帮助中心外壳（侧栏 + 内容区）
 *
 * 组件名固定为 Help：keep-alive 的 include 匹配组件 name，SFC 不声明时
 * 取文件名（本文件叫 index.vue，编译后 __name 是 "index"），与 App.vue 的
 * 缓存名单对不上，缓存会静默失效。
 */
defineOptions({ name: 'Help' })

import { useRoute } from 'vue-router'
import {
  Document,
  HelpFilled,
  InfoFilled,
  Lock,
  PhoneFilled,
  RefreshLeft,
  Tickets,
  UserFilled,
} from '@element-plus/icons-vue'
import { SITE } from '@/config/site'
import { getHelpMenuGroups, HELP_TABS } from '@/config/help'

/** 每个分区对应的图标与展示文案，路由信息从 HELP_TABS 查 */
const TAB_ICONS: Record<string, unknown> = {
  faq: HelpFilled,
  'buy-guide': Tickets,
  'refund-policy': RefreshLeft,
  about: InfoFilled,
  contact: PhoneFilled,
  join: UserFilled,
  'user-agreement': Document,
  'privacy-policy': Lock,
}

const MENU_GROUPS = getHelpMenuGroups().map((group) => ({
  title: group.title,
  items: group.items.map((tab) => ({ ...tab, icon: TAB_ICONS[tab.key] ?? Document })),
}))

const route = useRoute()

/**
 * 当前高亮项
 *
 * 用路由 name 判断而不是路径前缀：`/help/user-agreement` 与
 * `/help/privacy-policy` 都在同一层级，前缀比较会把两者混在一起。
 */
function isActive(key: string): boolean {
  const tab = HELP_TABS.find((item) => item.key === key)
  return !!tab && route.name === tab.routeName
}
</script>

<style scoped lang="scss">
.help-page {
  background: var(--tf-paper);
  display: flex;
  flex-direction: column;
}

.help-container {
  max-width: var(--tf-max-width);
  width: 100%;
  margin: 0 auto;
  padding: 40px var(--tf-grid-margin) 72px;
  box-sizing: border-box;
  flex: 1;
}

.help-hero {
  padding-bottom: 24px;
  margin-bottom: 36px;
  border-bottom: 1px solid var(--tf-line-strong);

  &__title {
    font-family: var(--tf-font-display);
    font-size: var(--tf-text-page);
    font-weight: 600;
    letter-spacing: -0.02em;
    margin: 0 0 10px;
    color: var(--tf-ink);
  }

  &__sub {
    font-size: var(--tf-text-body);
    color: var(--tf-ink-2);
    margin: 0;
  }
}

.help-main {
  display: flex;
  gap: 56px;
  align-items: flex-start;
}

.help-sidebar {
  position: sticky;
  top: 84px;
  width: 210px;
  flex-shrink: 0;
  padding-right: 24px;
  border-right: 1px solid var(--tf-line);
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.menu-group__title {
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-label);
  font-weight: 600;
  letter-spacing: 0.1em;
  color: var(--tf-ink-3);
  padding: 0 10px 8px;
}

.menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-left: 2px solid transparent;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-2);
  text-decoration: none;
  cursor: pointer;
  transition: background-color var(--tf-dur-fast) var(--tf-ease),
    border-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    background: var(--tf-paper-sunken);
    color: var(--tf-ink);
  }

  &--active {
    background: var(--tf-paper-sunken);
    border-left-color: var(--tf-ink);
    color: var(--tf-ink);
    font-weight: 600;
  }
}

.help-content {
  flex: 1;
  min-width: 0;
}

@media (max-width: 991px) {
  .help-main {
    flex-direction: column;
    align-items: stretch;
    gap: 28px;
  }

  .help-sidebar {
    position: static;
    width: 100%;
    padding-right: 0;
    padding-bottom: 14px;
    border-right: 0;
    border-bottom: 1px solid var(--tf-line);
    flex-direction: row;
    flex-wrap: nowrap;
    gap: 6px;
    overflow-x: auto;
    scrollbar-width: none;

    &::-webkit-scrollbar {
      display: none;
    }
  }

  .menu-group {
    display: contents;
  }

  .menu-group__title {
    display: none;
  }

  .menu-item {
    flex: 0 0 auto;
    padding: 6px 12px;
    border-left: 0;
    border-bottom: 2px solid transparent;
    white-space: nowrap;

    &--active {
      border-bottom-color: var(--tf-ink);
    }
  }
}

@media (max-width: 767px) {
  .help-container {
    padding: 24px 16px 40px;
  }

  .help-hero__title {
    font-size: 26px;
  }
}
</style>
