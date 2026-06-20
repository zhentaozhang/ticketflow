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
  z-index: 100;
  background: var(--tf-surface);
  box-shadow: 0 -2px 10px rgba(0, 0, 0, 0.08);
  padding: 12px 20px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;

  &__left {
    display: flex;
    align-items: center;
    gap: 20px;
    min-width: 0;
    flex: 1;
  }
}

.price-display {
  white-space: nowrap;

  .currency {
    font-size: 16px;
    color: var(--tf-text-primary);
  }

  .amount {
    font-size: 28px;
    font-weight: bold;
    color: var(--tf-text-primary);
  }
}

.empty-hint {
  font-size: 13px;
  color: var(--tf-text-muted);
}

.selected-seats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 600px;
}

.seat-tag {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  background: var(--tf-primary-light);
  color: var(--tf-primary);
  border: none;
  border-radius: var(--tf-radius-sm);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.2s;

  &:hover {
    /* 用 filter 加深而不是写死第二个粉色，少一个令牌 */
    filter: brightness(0.96);
  }

  &:focus-visible {
    outline: 2px solid var(--tf-primary);
    outline-offset: 2px;
  }
}

.remove-icon {
  margin-left: 4px;
  font-style: normal;
  font-size: 14px;
}

@media (max-width: 767px) {
  .seat-bar {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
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
