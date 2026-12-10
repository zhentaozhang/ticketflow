<template>
  <aside class="tf-sidebar" aria-label="账户中心导航">
    <div class="tf-sidebar__header">我的 TicketFlow</div>

    <nav class="tf-sidebar__nav">
      <div v-for="group in navGroups" :key="group.title" class="tf-sidebar__group">
        <div class="tf-sidebar__group-title">{{ group.title }}</div>
        <router-link
          v-for="item in group.items"
          :key="item.path"
          :to="item.path"
          class="tf-sidebar__link"
          :class="{ 'is-active': item.path === activePath }"
        >
          <el-icon :size="15" class="tf-sidebar__icon"><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </router-link>
      </div>
    </nav>
  </aside>
</template>

<script setup lang="ts">
/**
 * 账户中心侧边导航（借鉴 Bencho Line Sidebar 轻量结构）
 *
 * 去除重型的 el-menu 与双套 DOM：
 * - 桌面端竖排分组 + 左侧 2px 精细高亮指示线
 * - 窄屏自适应横向流式标签条，共享同一份 DOM 与路由高亮计算
 */
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { Setting, Tickets, User, UserFilled } from '@element-plus/icons-vue'

interface NavItem {
  label: string
  path: string
  match: string
  icon: unknown
}

const navGroups: Array<{ title: string; items: NavItem[] }> = [
  {
    title: '交易中心',
    items: [
      { label: '订单管理', path: '/orderManagement/index', match: '/orderManagement', icon: Tickets },
    ],
  },
  {
    title: '账户中心',
    items: [
      { label: '账号设置', path: '/accountSettings/index', match: '/accountSettings', icon: Setting },
      { label: '个人信息', path: '/personInfo/index', match: '/personInfo/index', icon: User },
      { label: '常用购票人', path: '/personInfo/ticketUser', match: '/personInfo/ticketUser', icon: UserFilled },
    ],
  },
]

const leafItems = navGroups.flatMap((g) => g.items)
const route = useRoute()

const activePath = computed<string>(() => {
  const hit = leafItems
    .filter((item) => route.path.startsWith(item.match))
    .sort((a, b) => b.match.length - a.match.length)[0]
  return hit?.path ?? ''
})
</script>

<style scoped lang="scss">
.tf-sidebar {
  width: 204px;
  padding-right: 24px;
  border-right: 1px solid var(--tf-line);

  &__header {
    padding-bottom: 16px;
    font-family: var(--tf-font-display);
    font-size: 20px;
    font-weight: 600;
    letter-spacing: -0.02em;
    color: var(--tf-ink);
    border-bottom: 1px solid var(--tf-line-strong);
    margin-bottom: 20px;
  }

  &__nav {
    display: flex;
    flex-direction: column;
    gap: 24px;
  }

  &__group {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  &__group-title {
    padding: 0 10px 8px;
    font-family: var(--tf-font-mono);
    font-size: var(--tf-text-label);
    font-weight: 600;
    letter-spacing: 0.1em;
    color: var(--tf-ink-3);
  }

  &__link {
    position: relative;
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 8px 10px;
    border-left: 2px solid transparent;
    font-size: var(--tf-text-caption);
    font-weight: 500;
    color: var(--tf-ink-2);
    text-decoration: none;
    transition: color var(--tf-dur-fast) var(--tf-ease),
      border-color var(--tf-dur-fast) var(--tf-ease),
      background-color var(--tf-dur-fast) var(--tf-ease);

    &:hover {
      color: var(--tf-ink);
      background: var(--tf-paper-sunken);
    }

    &.is-active {
      color: var(--tf-ink);
      border-left-color: var(--tf-ink);
      background: var(--tf-paper-sunken);
      font-weight: 600;
    }
  }

  &__icon {
    flex-shrink: 0;
  }
}

@media (max-width: 991px) {
  .tf-sidebar {
    width: 100%;
    padding-right: 0;
    border-right: 0;
    border-bottom: 1px solid var(--tf-line);
    padding-bottom: 12px;

    &__header {
      padding-bottom: 10px;
      margin-bottom: 10px;
      font-size: 18px;
    }

    &__nav {
      flex-direction: row;
      gap: 6px;
      overflow-x: auto;
      scrollbar-width: none;

      &::-webkit-scrollbar {
        display: none;
      }
    }

    &__group {
      flex-direction: row;
      align-items: center;
      gap: 6px;
    }

    &__group-title {
      display: none;
    }

    &__link {
      flex: 0 0 auto;
      padding: 6px 12px;
      border-left: 0;
      border-bottom: 2px solid transparent;
      white-space: nowrap;

      &.is-active {
        border-left-color: transparent;
        border-bottom-color: var(--tf-ink);
      }
    }
  }
}
</style>
