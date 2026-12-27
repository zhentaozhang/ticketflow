<template>
  <div class="seat-select-page">
    <div class="seat-select-container">
      <div class="seat-select-toolbar">
        <span>座位状态以刷新时为准</span>
        <div>
          <el-radio-group v-model="viewMode" size="small">
            <el-radio-button value="classic">经典视图</el-radio-button>
            <el-radio-button value="bitmap">位图视图</el-radio-button>
          </el-radio-group>
          <el-button size="small" plain :loading="loading" @click="fetchSeatData">
            刷新座位
          </el-button>
        </div>
      </div>
      <SeatPriceFilter
        v-model:selected="selectedPrice"
        :show-time="seatData.showTime"
        :show-week-time="seatData.showWeekTime"
        :price-list="sortedPriceList"
        :color-of="colorOf"
      />

      <div class="seat-area">
        <el-skeleton v-if="loading" :rows="8" animated />
        <template v-else-if="viewMode === 'bitmap'">
          <SeatBitmapMap
            v-if="bitmapCategoryId"
            :program-id="detailList.id ?? ''"
            :ticket-category-id="bitmapCategoryId"
          />
          <TfEmpty v-else icon="ticket" title="请选择票档查看座位位图" />
        </template>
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
import { DEFAULT_MAX_SEATS, SEAT_STATUS_AVAILABLE, useSeatMap } from '@/views/order/useSeatMap'
import { codeEquals } from '@/utils/code'
import type { Seat } from '@/types/seat'
import type { ProgramDetailVo } from '@/types/api'
import SeatPriceFilter from './components/SeatPriceFilter.vue'
import SeatBitmapMap from './components/SeatBitmapMap.vue'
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
/** 服务端座位图版本：回传后若未变更，服务端只回 notModified，不传座位体 */
const seatVersion = ref('')
const loading = ref(false)
const viewMode = ref<'classic' | 'bitmap'>('classic')

/** 限购张数跟随节目详情，接口没下发时才退回默认 6 */
const maxSeats = computed(() =>
  toPositiveInt(detailList.value.perOrderLimitPurchaseCount, DEFAULT_MAX_SEATS),
)

/**
 * 位图视图的票档：优先已选座位所属票档，未选座时取节目第一个票档。
 */
const bitmapCategoryId = computed(() =>
  selectedSeats.value.length
    ? selectedSeats.value[0].ticketCategoryId
    : detailList.value.ticketCategoryVoList?.[0]?.id ?? '',
)

const {
  selectedSeats,
  selectedPrice,
  sortedPriceList,
  colorOf,
  rows,
  totalPrice,
  toggleSeat,
  removeSeat,
} = useSeatMap(() => seatData.value, () => maxSeats.value)

function onPickSeat(seat: Seat): void {
  const result = toggleSeat(seat)
  if (result === 'sold') {
    toast.warning('该座位已售出')
  } else if (result === 'limit') {
    toast.warning(`每笔订单最多选择 ${maxSeats.value} 个座位`)
  }
}

/**
 * 刷新后收敛已选座位
 *
 * 刷新会整份替换 seatVoMap，但 selectedSeats 里存的是旧对象：被他人买走/已被锁定的座位
 * 会继续以「已选中」高亮留在结算栏里，直到提交才被后端以「座位已锁定」拒绝。
 * 这里按最新一份座位状态剔除不可售的已选项，并明确告知用户，而不是静默改变数量。
 */
function pruneUnavailableSelections(): void {
  if (!selectedSeats.value.length) return
  const latestSeatMap = new Map<string, Seat>()
  Object.values(seatData.value.seatVoMap).forEach((seats) => {
    seats.forEach((seat) => latestSeatMap.set(String(seat.id), seat))
  })
  const kept = selectedSeats.value.filter((seat) =>
    codeEquals(latestSeatMap.get(String(seat.id))?.sellStatus, SEAT_STATUS_AVAILABLE),
  )
  if (kept.length === selectedSeats.value.length) return
  selectedSeats.value = kept
  toast.warning(`部分已选座位已被占用，已从选择中移除（剩余 ${kept.length} 个）`)
}

async function fetchSeatData(): Promise<void> {
  loading.value = true
  try {
    // 首屏不带 rowCodes：此时还不知道场馆有多少排，且梯形布局需要完整座位集合。
    // 刷新按钮复用同一份 seatVersion；版本没变时服务端直接回 notModified，
    // 页面保留本地座位，不会因为一次空响应把已选座位清掉。
    const response = await getSeatList({
      programId: detailList.value.id ?? '',
      seatVersion: seatVersion.value || undefined,
    })
    if (isSuccessResponse(response) && response.data) {
      const data = response.data
      seatVersion.value = data.seatVersion ?? seatVersion.value
      // 版本未变：服务端没传座位体，沿用本地那份，别把页面清空
      if (data.notModified) {
        return
      }
      // 逐字段归一：接口里 programId/price 等是 string | number，
      // 本地 state 用固定形状，避免把 undefined 带进模板渲染成 "undefined"
      seatData.value = {
        showTime: data.showTime ?? '',
        showWeekTime: data.showWeekTime ?? '',
        priceList: data.priceList ?? [],
        seatVoMap: data.seatVoMap ?? {},
      }
      pruneUnavailableSelections()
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
  background: var(--tf-paper);
  padding-bottom: 112px;
}

.seat-select-container {
  width: 100%;
  max-width: var(--tf-max-width-wide);
  margin: 0 auto;
  padding: 28px var(--tf-grid-margin) 0;
  box-sizing: border-box;
}

.seat-select-toolbar {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
  font-size: var(--tf-text-caption);
  color: var(--tf-text-muted);
}

.seat-area {
  padding: 36px 24px 48px;
  min-height: 480px;
  overflow-x: auto;
}

@media (max-width: 767px) {
  .seat-select-container {
    padding: 16px 14px 0;
  }

  .seat-area {
    padding: 20px 8px 32px;
    min-height: 320px;
  }
}
</style>
