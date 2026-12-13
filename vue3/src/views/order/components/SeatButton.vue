<template>
  <button
    type="button"
    class="seat"
    :class="seat.visualClass"
    :title="`${seat.rowCode}排${seat.colCode}座 ¥${seat.price}`"
    :aria-label="`${seat.rowCode}排${seat.colCode}座，${seat.price}元，${isAvailable ? '可选' : '已售'}`"
    :disabled="!isAvailable"
    @click="emit('pick', seat)"
  >
    <span
      class="seat-dot"
      :style="{
        borderColor: seat.visualColor,
        color: seat.visualColor,
        opacity: seat.visualOpacity,
      }"
    ></span>
  </button>
</template>

<script setup lang="ts">
/**
 * 单个座位按钮
 *
 * 用 <button type="button"> 而不是 <div>：
 * - 键盘可 Tab 聚焦、回车/空格可切换
 * - disabled 由浏览器保证，不需要自己拦点击再弹「已售出」
 * 视觉状态（颜色/透明度/类名）由父级一次算好写进 seat，这里只负责渲染。
 */
import { computed } from 'vue'
import type { Seat } from '@/types/seat'
import { codeEquals } from '@/utils/code'

interface Props {
  seat: Seat
}

const props = defineProps<Props>()

/**
 * 后端 SeatVo.sellStatus 是 Integer（1未售卖 2锁定 3已售卖），
 * 不能写 `seat.sellStatus !== '1'`：JSON 里是数字 1，`1 !== '1'` 为 true，
 * 于是每个座位都被判成已售、整页全部 disabled。这里统一走 codeEquals 归一化比较。
 */
const isAvailable = computed(() => codeEquals(props.seat.sellStatus, 1))

const emit = defineEmits<{ (e: 'pick', seat: Seat): void }>()
</script>

<style scoped lang="scss">
.seat {
  width: 22px;
  height: 22px;
  padding: 0;
  border: none;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: transform var(--tf-dur-fast) var(--tf-ease);

  &:hover:not(.seat-sold):not(:disabled) {
    transform: translateY(-1px);

    .seat-dot {
      background: var(--tf-paper-sunken);
    }
  }

  &.seat-sold,
  &:disabled {
    cursor: not-allowed;
    pointer-events: none;

    .seat-dot {
      border-color: var(--tf-line-strong) !important;
      background: repeating-linear-gradient(
        -45deg,
        transparent,
        transparent 3px,
        var(--tf-line-strong) 3px,
        var(--tf-line-strong) 4px
      );
      opacity: 0.65 !important;
    }
  }

  &.seat-selected .seat-dot {
    background: var(--tf-ink) !important;
    border-color: var(--tf-ink) !important;
    opacity: 1 !important;
  }

  &:focus-visible {
    outline: 2px solid var(--tf-ink);
    outline-offset: 2px;
    border-radius: 3px;
  }
}

.seat-dot {
  width: 18px;
  height: 18px;
  border-radius: 3px;
  border: 1.5px solid var(--tf-ink-2);
  background: transparent;
  transition: background-color var(--tf-dur-fast) var(--tf-ease),
    border-color var(--tf-dur-fast) var(--tf-ease),
    opacity var(--tf-dur-fast) var(--tf-ease);
}
</style>
