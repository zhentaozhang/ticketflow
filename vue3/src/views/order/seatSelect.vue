<template>
  <div class="seat-select-page">
    <div class="seat-select-container">
      <SeatPriceFilter
        v-model:selected="selectedPrice"
        :show-time="seatData.showTime"
        :show-week-time="seatData.showWeekTime"
        :price-list="seatData.priceList"
        :color-of="colorOf"
      />

      <div class="seat-area">
        <el-skeleton v-if="loading" :rows="8" animated />
        <TfEmpty v-else-if="!rows.length" icon="ticket" title="该场次暂未开放选座" />
        <SeatMap v-else :rows="rows" @pick="onPickSeat" />
      </div>
    </div>

    <SeatSummaryBar
      :seats="selectedSeats"
      :total="totalPrice"
      @remove="removeSeat"
      @submit="submitOrder"
    />
  </div>
</template>

<script setup lang="ts">
/**
 * 选座页
 *
 * 页面骨架 + 4 个组件 + 1 个 composable：
 * - SeatPriceFilter：场次与价位筛选
 * - SeatMap / SeatButton：座位网格与单个座位
 * - SeatSummaryBar：底部结算栏
 * - useSeatMap：行聚合、视觉状态、选中态（纯计算，可单测）
 *
 * 三条必须守住的约定：
 * 1. 数据层 slice 裁座位 → 全量返回，梯形只由 CSS 表现
 * 2. 每座位 3 次 O(n) 线性查找 → 预计算 Map，模板查表
 * 3. 左/中/右三块座位区各写一遍相同 button → 抽成 SeatButton
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { toast } from '@/utils/toast'
import { getSeatList } from '@/api/seatDetail'
import {
  readSeatContext,
  savePendingOrder,
  toRouterState,
  type PendingOrderContext,
} from '@/utils/orderContext'
import { DEFAULT_MAX_SEATS, useSeatMap } from '@/views/order/useSeatMap'
import type { Seat } from '@/types/seat'
import type { ProgramDetailVo } from '@/types/api'
import SeatPriceFilter from './components/SeatPriceFilter.vue'
import SeatMap from './components/SeatMap.vue'
import SeatSummaryBar from './components/SeatSummaryBar.vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import { isSuccessResponse } from '@/utils/response'
import { toPositiveInt } from '@/utils/number'

const router = useRouter()

const detailList = ref<ProgramDetailVo>({})
const seatData = ref({
  showTime: '',
  showWeekTime: '',
  priceList: [] as Array<string | number>,
  seatVoMap: {} as Record<string, Seat[]>,
})
const loading = ref(false)

/** 限购张数跟随节目详情，接口没下发时才退回默认 6 */
const maxSeats = computed(() =>
  toPositiveInt(detailList.value.perOrderLimitPurchaseCount, DEFAULT_MAX_SEATS),
)

const { selectedSeats, selectedPrice, colorOf, rows, totalPrice, toggleSeat, removeSeat } =
  useSeatMap(() => seatData.value, () => maxSeats.value)

function onPickSeat(seat: Seat): void {
  const result = toggleSeat(seat)
  if (result === 'sold') {
    toast.warning('该座位已售出')
  } else if (result === 'limit') {
    toast.warning(`每笔订单最多选择 ${maxSeats.value} 个座位`)
  }
}

async function fetchSeatData(): Promise<void> {
  loading.value = true
  try {
    const response = await getSeatList({ programId: detailList.value.id ?? '' })
    if (isSuccessResponse(response) && response.data) {
      // 逐字段归一：接口里 programId/price 等是 string | number，
      // 本地 state 用固定形状，避免把 undefined 带进模板渲染成 "undefined"
      const data = response.data
      seatData.value = {
        showTime: data.showTime ?? '',
        showWeekTime: data.showWeekTime ?? '',
        priceList: data.priceList ?? [],
        seatVoMap: data.seatVoMap ?? {},
      }
    } else {
      toast.error(response?.message || '获取座位信息失败')
    }
  } catch {
    toast.error('获取座位信息失败')
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  // 节目上下文走 utils/orderContext：先 history.state 再 sessionStorage，
  // 与下单页共用同一份解析/归一化逻辑
  const context = readSeatContext()
  if (!context) {
    toast.error('缺少节目信息，正在返回详情页')
    router.replace({ name: 'Home' })
    return
  }
  detailList.value = context
  fetchSeatData()
})

function submitOrder(): void {
  if (selectedSeats.value.length === 0) {
    toast.warning('请先选择座位')
    return
  }

  const first = selectedSeats.value[0]
  const context: PendingOrderContext = {
    detailList: detailList.value,
    allPrice: totalPrice.value,
    countPrice: first.price,
    num: selectedSeats.value.length,
    ticketCategoryId: first.ticketCategoryId,
    isChooseSeat: true,
    seatIdList: selectedSeats.value.map((seat) => seat.id),
    selectedSeats: selectedSeats.value,
  }
  savePendingOrder(context)

  router.replace({ name: 'orderIndex', state: toRouterState(context) })
}
</script>

<style scoped lang="scss">
.seat-select-page {
  background: var(--tf-bg);
  /* 底部结算栏是 fixed，给内容留出高度，避免最后一行座位被盖住 */
  padding-bottom: 100px;
}

.seat-select-container {
  width: 100%;
  max-width: 1400px;
  margin: 0 auto;
  padding: 20px 20px 0;
  box-sizing: border-box;
}

.seat-area {
  background: var(--tf-surface);
  border-radius: var(--tf-radius-md);
  padding: 30px 20px;
  min-height: 500px;
  /* 座位图天然比窄屏宽，允许横向滚动而不是把座位压扁或裁掉 */
  overflow-x: auto;
}

@media (max-width: 767px) {
  .seat-select-container {
    padding: 12px 12px 0;
  }

  .seat-area {
    padding: 16px 8px;
    min-height: 320px;
  }
}
</style>
