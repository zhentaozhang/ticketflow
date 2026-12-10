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
  background: var(--tf-paper-raised);
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-sm);
  user-select: none;

  &__btn {
    width: 30px;
    height: 30px;
    border: 0;
    border-radius: var(--tf-radius-xs);
    background: transparent;
    color: var(--tf-ink);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    transition: background-color var(--tf-dur-fast) var(--tf-ease),
      color var(--tf-dur-fast) var(--tf-ease);

    &:hover:not(:disabled) {
      background: var(--tf-paper-sunken);
      color: var(--tf-ink);
    }

    &:disabled {
      color: var(--tf-ink-3);
      opacity: 0.4;
      cursor: not-allowed;
    }
  }

  &__value {
    min-width: 36px;
    text-align: center;
    font-family: var(--tf-font-mono);
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
  }
}
</style>
