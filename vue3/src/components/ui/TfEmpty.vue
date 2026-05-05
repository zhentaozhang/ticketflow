<template>
  <div class="tf-empty" :class="[`tf-empty--${size}`]" role="status">
    <div class="tf-empty__icon" aria-hidden="true">
      <el-icon :size="iconSize">
        <component :is="iconComponent" />
      </el-icon>
    </div>
    <p class="tf-empty__title">{{ title }}</p>
    <p v-if="description" class="tf-empty__desc">{{ description }}</p>
    <div v-if="$slots.action" class="tf-empty__action">
      <slot name="action" />
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 统一现代空状态组件
 *
 * 替代 Element Plus 默认的灰白纸箱 SVG（在暗色卡片上尤为突兀），
 * 以极简线性图标 + 清晰主副文案 + 可选引导动作呈现空态。
 */
import { computed } from 'vue'
import { Document, Search, Ticket, Tickets, User } from '@element-plus/icons-vue'

interface Props {
  title?: string
  description?: string
  icon?: 'ticket' | 'search' | 'order' | 'user' | 'document'
  size?: 'sm' | 'md' | 'lg'
}

const props = withDefaults(defineProps<Props>(), {
  title: '暂无数据',
  description: '',
  icon: 'ticket',
  size: 'md',
})

const ICONS = {
  ticket: Ticket,
  search: Search,
  order: Tickets,
  user: User,
  document: Document,
} as const

const iconComponent = computed(() => ICONS[props.icon] ?? Ticket)
const iconSize = computed(() => (props.size === 'sm' ? 20 : props.size === 'lg' ? 28 : 24))
</script>

<style scoped lang="scss">
.tf-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 36px 20px;
  gap: 8px;

  &--sm {
    padding: 20px 12px;
    gap: 6px;

    .tf-empty__icon {
      width: 40px;
      height: 40px;
    }

    .tf-empty__title {
      font-size: var(--tf-text-sm);
    }
  }

  &--lg {
    padding: 56px 24px;
    gap: 10px;

    .tf-empty__icon {
      width: 56px;
      height: 56px;
    }

    .tf-empty__title {
      font-size: var(--tf-text-md);
    }
  }

  &__icon {
    width: 48px;
    height: 48px;
    border-radius: var(--tf-radius-full);
    background: var(--tf-surface-sunken);
    border: 1px solid var(--tf-border);
    color: var(--tf-text-muted);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 4px;
  }

  &__title {
    margin: 0;
    font-size: var(--tf-text-base);
    font-weight: 600;
    color: var(--tf-text-primary);
    line-height: 1.4;
  }

  &__desc {
    margin: 0;
    font-size: var(--tf-text-xs);
    color: var(--tf-text-secondary);
    line-height: 1.5;
    max-width: 320px;
  }

  &__action {
    margin-top: 8px;
  }
}
</style>
