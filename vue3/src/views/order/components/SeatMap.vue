<template>
  <div class="seat-map">
    <div class="stage-arc" aria-hidden="true">
      <svg viewBox="0 0 360 36" fill="none" class="stage-arc__svg">
        <path
          d="M 16 30 Q 180 -6 344 30"
          stroke="currentColor"
          stroke-width="1.5"
          stroke-linecap="round"
        />
      </svg>
      <span class="stage-arc__label tf-mono">STAGE · 舞台方向</span>
    </div>

    <div class="venue-outline">
      <div class="seat-map-container">
        <div
          v-for="row in rows"
          :key="row.rowCode"
          class="seat-row"
          :style="{ '--taper': row.taper }"
        >
          <span class="row-label">{{ row.rowCode }}排</span>
          <div class="seats">
            <div class="seat-section left-section">
              <SeatButton v-for="seat in row.leftSeats" :key="seat.id" :seat="seat" @pick="emit('pick', $event)" />
            </div>
            <div class="aisle"></div>
            <div class="seat-section center-section">
              <SeatButton v-for="seat in row.centerSeats" :key="seat.id" :seat="seat" @pick="emit('pick', $event)" />
            </div>
            <div class="aisle"></div>
            <div class="seat-section right-section">
              <SeatButton v-for="seat in row.rightSeats" :key="seat.id" :seat="seat" @pick="emit('pick', $event)" />
            </div>
          </div>
          <span class="row-label">{{ row.rowCode }}排</span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 选座页 - 座位图（舞台 + 场馆轮廓 + 座位网格）。
 *
 * 左/中/右三块座位区共用 SeatButton 这一份渲染逻辑，
 * 不要各写一遍 <button type="button"> 片段。
 *
 * 梯形由 CSS padding-inline + --taper 表现，座位数据不做任何 slice，
 * 前排两侧座位依然可见可选。
 */
import SeatButton from './SeatButton.vue'
import type { Seat, SeatRow } from '@/types/seat'

interface Props {
  rows: SeatRow[]
}

defineProps<Props>()

const emit = defineEmits<{ (e: 'pick', seat: Seat): void }>()
</script>

<style scoped lang="scss">
.stage-arc {
  width: 360px;
  max-width: 100%;
  margin: 0 auto 36px;
  text-align: center;
  color: var(--tf-ink-2);

  &__svg {
    width: 100%;
    height: 36px;
    display: block;
  }

  &__label {
    display: inline-block;
    margin-top: -6px;
    font-size: var(--tf-text-label);
    letter-spacing: 0.16em;
    color: var(--tf-ink-3);
  }
}

.venue-outline {
  background: var(--tf-paper-raised);
  border-radius: var(--tf-radius-sm);
  padding: 36px 32px 44px;
  position: relative;
  border: 1px solid var(--tf-line-strong);
  display: flex;
  justify-content: center;
  width: fit-content;
  max-width: 100%;
  margin-inline: auto;
}

.seat-map-container {
  position: relative;
  z-index: 1;
  width: fit-content;
  max-width: 100%;
}

.seat-row {
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 10px;
  padding-inline: calc((1 - var(--taper, 1)) * 12%);
}

.row-label {
  width: 48px;
  font-family: var(--tf-font-mono);
  font-size: var(--tf-text-label);
  color: var(--tf-ink-3);
  text-align: center;
  flex-shrink: 0;
}

.seats {
  display: flex;
  justify-content: center;
  align-items: center;
  flex: 1;
}

.seat-section {
  display: flex;
  gap: 5px;

  &.left-section {
    justify-content: flex-end;
  }

  &.center-section {
    justify-content: center;
  }

  &.right-section {
    justify-content: flex-start;
  }
}

.aisle {
  width: 28px;
  height: 22px;
  flex-shrink: 0;
}

@media (max-width: 767px) {
  .venue-outline {
    padding: 20px 12px 28px;
  }

  .row-label {
    width: 32px;
  }

  .seat-section {
    gap: 3px;
  }

  .aisle {
    width: 14px;
  }
}
</style>
