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
  width: 220px;
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-xs);
  overflow: hidden;

  &__header {
    padding: 16px 18px;
    font-size: var(--tf-text-md);
    font-weight: 700;
    color: var(--tf-text-primary);
    border-bottom: 1px solid var(--tf-border);
  }

  &__nav {
    padding: 12px 10px;
    display: flex;
    flex-direction: column;
    gap: 14px;
  }

  &__group {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  &__group-title {
    padding: 4px 10px 6px;
    font-size: var(--tf-text-xs);
    font-weight: 600;
    color: var(--tf-text-muted);
  }

  &__link {
    position: relative;
    display: flex;
    align-items: center;
    gap: 9px;
    padding: 9px 12px;
    border-radius: var(--tf-radius-control);
    font-size: var(--tf-text-base);
    font-weight: 500;
    color: var(--tf-text-secondary);
    text-decoration: none;
    transition: color var(--tf-duration-fast) var(--tf-ease),
      background-color var(--tf-duration-fast) var(--tf-ease);

    &::before {
      content: '';
      position: absolute;
      left: 0;
      top: 8px;
      bottom: 8px;
      width: 2.5px;
      border-radius: 2px;
      background: var(--tf-primary);
      transform: scaleY(0);
      transition: transform 180ms cubic-bezier(0.22, 1, 0.36, 1);
    }

    &:hover {
      color: var(--tf-text-primary);
      background: var(--tf-surface-sunken);
    }

    &.is-active {
      color: var(--tf-primary-text);
      background: var(--tf-primary-light);
      font-weight: 600;

      &::before {
        transform: scaleY(1);
      }
    }
  }

  &__icon {
    flex-shrink: 0;
  }
}

@media (max-width: 991px) {
  .tf-sidebar {
    width: 100%;

    &__header {
      padding: 12px 16px;
      font-size: var(--tf-text-base);
    }

    &__nav {
      flex-direction: row;
      padding: 8px 10px;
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
      padding: 7px 12px;
      font-size: var(--tf-text-sm);
      white-space: nowrap;

      &::before {
        display: none;
      }
    }
  }
}
</style>
