<template>
  <div class="tf-stepper" role="group" aria-label="数量选择">
    <button
      type="button"
      class="tf-stepper__btn"
      :disabled="modelValue <= min"
      aria-label="减少数量"
      @click="update(modelValue - 1)"
    >
      <el-icon :size="14"><Minus /></el-icon>
    </button>
    <span class="tf-stepper__value tf-tabular">{{ modelValue }}</span>
    <button
      type="button"
      class="tf-stepper__btn"
      :disabled="modelValue >= max"
      aria-label="增加数量"
      @click="update(modelValue + 1)"
    >
      <el-icon :size="14"><Plus /></el-icon>
    </button>
  </div>
</template>

<script setup lang="ts">
/**
 * 紧凑型数量步进器
 *
 * 替代详情页直角矩形的 el-input-number，圆角、边框与票档卡片保持一致。
 */
import { Minus, Plus } from '@element-plus/icons-vue'

interface Props {
  modelValue: number
  min?: number
  max?: number
}

const props = withDefaults(defineProps<Props>(), {
  min: 1,
  max: 6,
})

const emit = defineEmits<{
  (e: 'update:modelValue', value: number): void
}>()

function update(next: number): void {
  const clamped = Math.min(Math.max(next, props.min), props.max)
  if (clamped !== props.modelValue) {
    emit('update:modelValue', clamped)
  }
}
</script>

<style scoped lang="scss">
.tf-stepper {
  display: inline-flex;
  align-items: center;
  height: 36px;
  padding: 2px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-control);
  user-select: none;

  &__btn {
    width: 30px;
    height: 30px;
    border: 0;
    border-radius: calc(var(--tf-radius-control) - 2px);
    background: transparent;
    color: var(--tf-text-primary);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    transition: background-color var(--tf-duration-fast) var(--tf-ease),
      color var(--tf-duration-fast) var(--tf-ease),
      transform var(--tf-duration-fast) var(--tf-ease);

    &:hover:not(:disabled) {
      background: var(--tf-surface-sunken);
      color: var(--tf-primary-text);
    }

    &:active:not(:disabled) {
      transform: scale(0.94);
    }

    &:disabled {
      color: var(--tf-text-muted);
      opacity: 0.45;
      cursor: not-allowed;
    }

    &:focus-visible {
      outline: 2px solid var(--tf-primary);
      outline-offset: 1px;
    }
  }

  &__value {
    min-width: 36px;
    text-align: center;
    font-size: var(--tf-text-base);
    font-weight: 600;
    color: var(--tf-text-primary);
  }
}
</style>
