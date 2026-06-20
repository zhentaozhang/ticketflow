<template>
  <div class="seat-map">
    <div class="stage-box"><span>舞台</span></div>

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
.stage-box {
  width: 240px;
  max-width: 100%;
  margin: 0 auto 25px;
  padding: 14px 0;
  background: var(--tf-surface);
  border: 2px solid var(--tf-border);
  border-radius: var(--tf-radius-sm);
  text-align: center;
  box-shadow: var(--tf-shadow-sm);

  span {
    font-size: 18px;
    color: var(--tf-text-primary);
    font-weight: 500;
    letter-spacing: 8px;
  }
}

.venue-outline {
  background: var(--tf-surface);
  border-radius: 12px;
  padding: 35px 30px 45px;
  position: relative;
  border: 3px solid var(--tf-border);
  /* 场馆轮廓贴住座位区宽度：撑满整个容器会让座位只占中间一小块，
     左右排号标签被推到两边，中间留下大片空白，看着像座位丢了 */
  display: flex;
  justify-content: center;
  width: fit-content;
  max-width: 100%;
  margin-inline: auto;
}

.seat-map-container {
  position: relative;
  z-index: 1;
  /* 以最宽的一行为基准，各行再各自居中，天然形成梯形 */
  width: fit-content;
  max-width: 100%;
}

.seat-row {
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 8px;
  /* 梯形由行内 padding 表现：--taper 由数据层给出（0=前台最窄，1=最后排），
     座位数据本身不做任何裁剪，前排两侧座位依然可见可选 */
  padding-inline: calc((1 - var(--taper, 1)) * 12%);
}

.row-label {
  width: 45px;
  font-size: 12px;
  color: var(--tf-text-muted);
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
  gap: 3px;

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
  width: 25px;
  height: 16px;
  flex-shrink: 0;
}

@media (max-width: 767px) {
  .venue-outline {
    padding: 20px 12px 28px;
  }

  .row-label {
    width: 30px;
    font-size: 11px;
  }

  .aisle {
    width: 12px;
  }
}
</style>
