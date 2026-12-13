<template>
  <div class="seat-bar">
    <div class="seat-bar__left">
      <div class="price-display">
        <span class="currency">¥</span>
        <span class="amount">{{ total }}</span>
      </div>
      <div v-if="seats.length" class="selected-seats">
        <button
          v-for="seat in seats"
          :key="seat.id"
          type="button"
          class="seat-tag"
          :title="`点击移除 ${seat.rowCode}排${seat.colCode}座`"
          :aria-label="`移除 ${seat.rowCode}排${seat.colCode}座`"
          @click="emit('remove', seat)"
        >
          {{ seat.rowCode }}排{{ seat.colCode }}座
          <i class="remove-icon" aria-hidden="true">×</i>
        </button>
      </div>
      <span v-else class="empty-hint">还未选择座位</span>
    </div>

    <el-button
      type="primary"
      size="large"
      class="submit-btn"
      :disabled="seats.length === 0"
      @click="emit('submit')"
    >
      确认选座并结算
    </el-button>
  </div>
</template>

<script setup lang="ts">
/**
 * 选座页 - 底部结算栏（已选座位标签 + 合计 + 提交）。
 *
 * 座位标签必须是 <button type="button"> 而不是 <span @click>：
 * 一是键盘可达，二是避免与页面其它 span 的点击区域混淆。
 */
import type { Seat } from '@/types/seat'

interface Props {
  seats: Seat[]
  total: number
}

defineProps<Props>()

const emit = defineEmits<{
  (e: 'remove', seat: Seat): void
  (e: 'submit'): void
}>()
</script>

<style scoped lang="scss">
.seat-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: var(--tf-z-sticky);
  background: var(--tf-paper-raised);
  border-top: 1px dashed var(--tf-line-strong);
  box-shadow: var(--tf-shadow-2);
  padding: 14px var(--tf-grid-margin);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 20px;

  &__left {
    display: flex;
    align-items: center;
    gap: 24px;
    min-width: 0;
    flex: 1;
  }
}

.price-display {
  white-space: nowrap;
  font-family: var(--tf-font-mono);
  font-variant-numeric: tabular-nums;

  .currency {
    font-size: 16px;
    color: var(--tf-stamp-text);
    margin-right: 2px;
  }

  .amount {
    font-size: 32px;
    font-weight: 600;
    color: var(--tf-stamp-text);
    letter-spacing: -0.02em;
  }
}

.empty-hint {
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
}

.selected-seats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 640px;
}

.seat-tag {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  background: var(--tf-paper-sunken);
  color: var(--tf-ink);
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-sm);
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-micro);
  cursor: pointer;
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    border-color: var(--tf-ink);
  }
}

.remove-icon {
  margin-left: 6px;
  font-style: normal;
  font-size: 14px;
  color: var(--tf-ink-3);
}

@media (max-width: 767px) {
  .seat-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 10px;
    padding: 12px 16px;
  }

  .seat-bar__left {
    justify-content: space-between;
    gap: 12px;
  }

  .selected-seats {
    max-width: none;
  }
}
</style>
