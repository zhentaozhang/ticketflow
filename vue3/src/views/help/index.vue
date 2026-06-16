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
  background: var(--tf-bg);
  display: flex;
  flex-direction: column;
}

.help-container {
  max-width: var(--tf-max-width, 1200px);
  width: 100%;
  margin: 0 auto;
  padding: 0 20px 40px;
  box-sizing: border-box;
  flex: 1;
}

.help-hero {
  margin: 20px 0 28px;
  padding: 40px 32px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-left: 4px solid var(--tf-primary-strong);
  border-radius: var(--tf-radius-lg);
  color: var(--tf-text-primary);
  box-shadow: var(--tf-shadow-sm);

  &__title {
    font-size: 26px;
    font-weight: 700;
    margin: 0 0 8px;
  }

  &__sub {
    font-size: 14px;
    color: var(--tf-text-secondary);
    margin: 0;
  }
}

.help-main {
  display: flex;
  gap: 24px;
  align-items: flex-start;
}

.help-sidebar {
  width: 240px;
  flex-shrink: 0;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  padding: 16px;
  box-shadow: var(--tf-shadow-sm);
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.menu-group__title {
  font-size: 12px;
  font-weight: 700;
  color: var(--tf-text-muted);
  text-transform: uppercase;
  letter-spacing: 0.5px;
  padding: 0 12px 8px;
}

.menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--tf-radius-md);
  font-size: 14px;
  color: var(--tf-text-secondary);
  text-decoration: none;
  cursor: pointer;
  transition: all 0.2s;

  &:hover {
    background: var(--tf-primary-light);
    color: var(--tf-primary);
  }

  &--active {
    background: var(--tf-primary-light);
    color: var(--tf-primary);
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
  }

  .help-sidebar {
    width: 100%;
    flex-direction: row;
    flex-wrap: wrap;
    gap: 8px;
  }

  .menu-group {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
  }

  .menu-group__title {
    padding: 0 4px;
  }
}

@media (max-width: 767px) {
  .help-container {
    padding: 0 12px 24px;
  }

  .help-hero {
    padding: 28px 20px;
    margin: 12px 0 20px;

    &__title {
      font-size: 20px;
    }
  }

  /*
   * 手机上把侧栏改成一行可横滑的标签条。
   * 991 断点的 flex-wrap 会把 8 个入口折成 4~5 行（分组标题夹在中间、
   * 每行最后一格还常常只剩一个），吃掉 170px 以上的首屏高度，
   * 正文「常见问题」要往下滚才露头。分组标题在横滑条里没有意义，直接隐藏。
   */
  .help-sidebar {
    flex-direction: row;
    flex-wrap: nowrap;
    gap: 4px;
    padding: 8px;
    overflow-x: auto;
    scrollbar-width: none;

    &::-webkit-scrollbar {
      display: none;
    }
  }

  /* display: contents 让分组容器不参与布局，子项直接排进横滑条 */
  .menu-group {
    display: contents;
  }

  .menu-group__title {
    display: none;
  }

  .menu-item {
    flex: 0 0 auto;
    gap: 6px;
    padding: 8px 14px;
    border-radius: var(--tf-radius-full);
    font-size: 13px;
    white-space: nowrap;
  }
}
</style>
