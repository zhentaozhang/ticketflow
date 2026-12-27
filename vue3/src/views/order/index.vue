<template>
  <div class="order-confirm-page">
    <div class="order-confirm-container">
      <OrderSummaryCard
        :title="detailList.title"
        :area-name="detailList.areaName"
        :place="detailList.place"
        :show-time-text="formatDateWithWeekday(detailList.showTime, detailList.showWeekTime)"
        :unit-price="countPrice"
        :count="requiredCount"
        :seats="isChooseSeat ? selectedSeatsData : []"
      />

      <!-- 表单主体卡片 -->
      <div class="order-card-shell">
        <!-- 服务说明徽标：与详情页共用同一组件，文案与判定只有一处 -->
        <div class="service-strip">
          <ServiceBadges :detail-list="detailList" variant="card" :show-explain="false" />
        </div>

        <OrderTicketUserPicker
          v-model:selected-ids="ticketUserIdArr"
          :list="ticketInfoArr"
          :required-count="requiredCount"
          :loading="loading"
          @add="buyTicketInfo"
        />

        <!-- 配送方式 -->
        <div class="section-block">
          <div class="section-block__title">配送方式</div>
          <div class="delivery-info" v-if="isElectronicTicket">
            <div class="delivery-badge">
              电子票
              <el-tag size="small" type="success" round>直接入场</el-tag>
            </div>
            <div class="delivery-desc">支付成功后，无需取票，前往票夹查看入场凭证</div>
          </div>
          <div class="delivery-info" v-else>
            <div class="delivery-badge">
              {{ detailList.electronicDeliveryTicketExplain || (codeEquals(detailList.electronicDeliveryTicket, 2) ? '快递票' : '纸质票 / 现场取票') }}
            </div>
            <div class="delivery-desc">具体配送与取票方式以演出详情及订单页说明为准</div>
          </div>
        </div>

        <!-- 联系方式 -->
        <div class="section-block">
          <div class="section-block__title">联系方式</div>
          <div class="contact-num">{{ maskMobile(telNum) || telNum || '未绑定手机号' }}</div>
        </div>

        <!-- 支付方式 -->
        <div class="section-block">
          <div class="section-block__title">支付方式</div>
          <div class="pay-option">
            <img :src="pay" alt="Alipay" class="pay-icon" />
            <span class="pay-name">支付宝</span>
            <el-tag size="small" type="success" round effect="plain">已选择</el-tag>
          </div>
        </div>

        <OrderCheckoutBar :total="displayTotal" :loading="submitLoading" @submit="submitOrder" />
      </div>
    </div>

    <!-- 出票结果对话框：排队中显示脉冲状态与步骤提示，失败态提供重试 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogTitle"
      width="420px"
      center
      :close-on-click-modal="queueState !== 'queuing'"
      :show-close="queueState !== 'queuing'"
    >
      <div class="queue-dialog-content">
        <div v-if="queueState === 'queuing'" class="queue-pulse" aria-hidden="true">
          <span class="queue-pulse__ring" />
          <span class="queue-pulse__dot" />
        </div>
        <p class="queue-dialog-msg">{{ dialogMessage }}</p>
        <p v-if="queueState === 'queuing'" class="queue-dialog-sub">
          正在为您锁定票档并分配席位，请勿刷新页面
        </p>
      </div>
      <template v-if="queueState === 'failed'" #footer>
        <div class="dialog-footer">
          <el-button @click="dialogVisible = false">关闭</el-button>
          <el-button type="primary" :loading="submitLoading" @click="retryAsyncOrder">重新提交</el-button>
        </div>
      </template>
      <template v-else-if="queueState === 'timeout'" #footer>
        <div class="dialog-footer">
          <el-button @click="goToOrderList">查看我的订单</el-button>
          <el-button type="primary" @click="continueWaiting">继续等待</el-button>
        </div>
      </template>
    </el-dialog>

  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import pay from "@/assets/section/pay.png"
import { formatDateWithWeekday } from '@/utils/date'
import { maskMobile } from '@/utils/mask'
import { toPositiveInt } from '@/utils/number'
import { useRouter } from 'vue-router'
import ServiceBadges from '@/components/service-badges/index.vue'
import OrderSummaryCard from './components/OrderSummaryCard.vue'
import OrderTicketUserPicker from './components/OrderTicketUserPicker.vue'
import OrderCheckoutBar from './components/OrderCheckoutBar.vue'
import { useAuth } from '@/composables/useAuth'
import { getPersonInfoId } from '@/api/personInfo'
import { selectTicketUserListApi } from '@/api/accountCenter'
import { getOrderCacheApi, orderCreateV2Api } from '@/api/order'
import { toast } from '@/utils/toast'
import { ORDER_ASYNC_TIMEOUT, ORDER_POLLING_INTERVALS } from '@/config/orderVersion'
import { readPendingOrder } from '@/utils/orderContext'
import type { ProgramDetailVo, TicketUserVo } from '@/types/api'
import type { Seat } from '@/types/seat'
import { isSuccessResponse } from '@/utils/response'
import { codeEquals } from '@/utils/code'
import { clearAdmissionPass } from '@/utils/admissionPass'

const { userId } = useAuth()
const router = useRouter()
const detailList = ref<ProgramDetailVo>({})
/** 合计与单价：来自来源页（详情页/选座页），可能是字符串也可能是数字 */
const allPrice = ref<number | string>('')
const countPrice = ref<number | string>('')
const num = ref<number | string>('')
const telNum = ref('')
const ticketInfoArr = ref<TicketUserVo[]>([])
const dialogVisible = ref(false)
const queueState = ref<'queuing' | 'failed' | 'timeout'>('queuing')
const dialogTitle = ref('出票排队提示')
const dialogMessage = ref('系统正在为您高并发排队出票，请稍候...')
const ticketUserIdArr = ref<Array<string | number>>([])
const ticketCategoryId = ref<string | number>('')
const orderNumberCache = ref('')
const pendingOrderNumber = ref('')
const loading = ref(false)
const submitLoading = ref(false)

const seatIdList = ref<Array<string | number>>([])
const isChooseSeat = ref(false)
const selectedSeatsData = ref<Seat[]>([])
let pollingTimer: ReturnType<typeof setTimeout> | null = null

/**
 * 异步出票总超时
 *
 * 超时只能有一个数字：config/orderVersion 里的 ORDER_ASYNC_TIMEOUT（15000ms），
 * 只由轮询内部判断，外层不要再另起 setTimeout。
 * 两套数字（如 `tenSecond = 10000` 给外层、`pollingMaxTime = 20000` 给轮询）
 * 会同时存在两个 timer：第 10 秒外层把轮询停掉并弹一次失败弹窗，
 * 而轮询自己还以为有 10 秒可用，用户看到的是「先失败、再没有下文」。
 */

/**
 * 需要勾选的观演人数量 = 购票张数
 *
 * 文案必须与校验一致：提交校验要求勾选数等于票数，
 * 写成「仅需选择一位」两处语义相反，用户买 3 张只勾 1 位会被拦下却不知道原因。
 */
const requiredCount = computed(() => toPositiveInt(num.value, 1))

/**
 * 是否电子票
 *
 * `electronicDeliveryTicket` 后端是 Integer（0 都没有 / 1 电子票 / 2 快递票）。
 * 不能写 `== '1'`：靠 `1 == '1'` 的隐式转换侥幸能用，但只要换个人按
 * 项目里更常见的 `===` 写法改一下就立刻失效。统一走 codeEquals。
 */
const isElectronicTicket = computed<boolean>(() => codeEquals(detailList.value.electronicDeliveryTicket, 1))

const displayTotal = computed(() => {
  const total = Number(allPrice.value)
  if (Number.isFinite(total) && total > 0) return total
  const single = Number(countPrice.value)
  if (Number.isFinite(single) && single > 0) return single * requiredCount.value
  return 0
})

// 票数下调时，把超出的勾选裁掉，避免带着无效选择去提交
watch(requiredCount, (count) => {
  if (ticketUserIdArr.value.length > count) {
    ticketUserIdArr.value = ticketUserIdArr.value.slice(0, count)
  }
})

onMounted(() => {
  /**
   * 上下文读取统一走 utils/orderContext（先 history.state 再 sessionStorage），
   * 不要在这里自己拼 typeof 分支：解析失败时页面会停在空表单上，用户只能自己猜哪里出错。
   */
  const context = readPendingOrder()
  if (!context) {
    toast.warning('下单信息已失效，请重新选择场次')
    router.replace({ name: 'Home' })
    return
  }

  detailList.value = context.detailList
  allPrice.value = context.allPrice ?? ''
  countPrice.value = context.countPrice ?? ''
  num.value = context.num ?? ''
  ticketCategoryId.value = context.ticketCategoryId ?? ''
  if (context.isChooseSeat) {
    isChooseSeat.value = true
    seatIdList.value = context.seatIdList ?? []
    selectedSeatsData.value = (context.selectedSeats ?? []) as Seat[]
  }

  // 观演人与联系方式在挂载后再拉取，避免组件创建期就发请求
  getPersonInfoIdList()
  getTicketUserList()
})

async function getPersonInfoIdList() {
  const id = userId.value
  if (!id) return
  getPersonInfoId({ id }).then(response => {
    if (response && response.data) {
      let { mobile } = response.data
      telNum.value = mobile ?? ''
    }
  }).catch(() => {})
}

async function getTicketUserList() {
  const id = userId.value
  if (!id) return
  selectTicketUserListApi({ userId: id }).then(response => {
    if (response && response.data) {
      ticketInfoArr.value = response.data
    }
  }).catch(() => {})
}

/**
 * 新增观演人
 *
 * 用 push 而不是 replace：添加页提交成功后是 `router.back()` 回下单页，
 * 若这里用 replace，下单页会从历史里被抹掉 —— 用户添加完观演人按返回，
 * 直接越过下单页回到详情页，已选的票档、座位、勾选全部丢失。
 */
function buyTicketInfo() {
  router.push({ name: 'BuyTicketUser' })
}

function getOrderCache(orderNumber: string) {
  const orderNumberParams = { orderNumber }
  return getOrderCacheApi(orderNumberParams).then(response => {
    if (isSuccessResponse(response) && response.data != null) {
      orderNumberCache.value = response.data
    }
  }).catch(() => {})
}

// 固定 300ms 轮询会在下游积压时继续放大读流量（单人 10s 内约 33 次请求）。
// 间隔序列统一由 config/orderVersion 提供，逐次拉长，后续把读 QPS 明显降下来。
const pollingIntervals = ORDER_POLLING_INTERVALS
let pollingStep = 0

const startPolling = (orderNumber: string, startTime: number) => {
  orderNumberCache.value = ''
  pendingOrderNumber.value = orderNumber
  // 首档 300ms 已用于首次等待，下一档从 400ms 开始，避免 300ms 被连着用两次。
  pollingStep = 1
  const poll = async () => {
    if (Date.now() - startTime >= ORDER_ASYNC_TIMEOUT) {
      stopPolling()
      loadingClose()
      showTimeoutDialog()
      return
    }
    await getOrderCache(orderNumber)
    if (orderNumberCache.value !== null && orderNumberCache.value !== '') {
      stopPolling()
      loadingClose()
      // 只有确认建单成功后才轮换幂等键，避免轮询超时前重发造成重复下单
      submitRequestId = createRequestId()
      // 通行证已由服务端消费，清理本地残留，避免下次下单携带已失效通行证
      clearAdmissionPass()
      pendingOrderNumber.value = ''
      dialogVisible.value = false
      toast.success('异步出票成功，正在跳转支付...')
      router.replace({ name: 'PayMethod', params: { orderNumber: orderNumberCache.value } })
      return
    }
    const delay = pollingIntervals[Math.min(pollingStep, pollingIntervals.length - 1)]
    pollingStep += 1
    pollingTimer = setTimeout(poll, delay)
  }
  pollingTimer = setTimeout(poll, pollingIntervals[0])
}

const stopPolling = () => {
  if (pollingTimer !== null) {
    clearTimeout(pollingTimer)
    pollingTimer = null
  }
}

function buildOrderParams(): Record<string, unknown> {
  const orderCreateParams: Record<string, unknown> = {
    programId: detailList.value.id,
    // 下单用户身份由网关按登录态注入，前端不传 userId，避免越权替他人下单
    ticketUserIdList: ticketUserIdArr.value,
    // 幂等键：一次「下单意图」一个，重试复用同一个。
    // 服务端据此返回同一个订单号——否则双击/超时重发就是两张真实订单（两张票、两次扣款）。
    requestId: submitRequestId,
  }

  if (isChooseSeat.value && selectedSeatsData.value.length > 0) {
    orderCreateParams.seatDtoList = selectedSeatsData.value.map(seat => ({
      id: seat.id,
      ticketCategoryId: seat.ticketCategoryId,
      rowCode: parseInt(String(seat.rowCode), 10),
      colCode: parseInt(String(seat.colCode), 10),
      price: seat.price,
    }))
  } else {
    orderCreateParams.ticketCategoryId = ticketCategoryId.value
    orderCreateParams.ticketCount = num.value
  }
  return orderCreateParams
}

// 只走 V2 异步链路重试：V1 是整节目粗锁 + 同步建单，高负载时会形成过载正反馈
// （benchmark 中 V1 在 120 QPS 成功率仅 12.1%）；V2 由服务端幂等机制保证不重复建单。
function retryAsyncOrder() {
  dialogVisible.value = false
  submitOrder()
}

function continueWaiting() {
  if (!pendingOrderNumber.value) {
    dialogVisible.value = false
    return
  }
  submitLoading.value = true
  queueState.value = 'queuing'
  dialogTitle.value = '正在为您排队出票'
  dialogMessage.value = '正在继续查询出票结果，请稍候...'
  startPolling(pendingOrderNumber.value, Date.now())
}

function goToOrderList() {
  stopPolling()
  dialogVisible.value = false
  router.replace({ name: 'OrderManagement' })
}

let lastSubmitTime = 0

/**
 * 本次「下单意图」的幂等键。
 *
 * 生命周期刻意是「一次意图」而不是「一次点击」：
 * - 首次提交时生成；
 * - 提交失败（弹窗让用户重试）时**保留**，用户点「重新提交」带同一个 id 重试 → 服务端幂等；
 * - 成功拿到订单号后清空，下一次下单是新的意图。
 * 如果每次点击都换新 id，幂等就完全失效了。
 */
let submitRequestId = createRequestId()

function createRequestId(): string {
  const cryptoObj = globalThis.crypto
  if (cryptoObj && typeof cryptoObj.randomUUID === 'function') {
    return cryptoObj.randomUUID()
  }
  // 老浏览器/非安全上下文兜底：时间戳 + 随机数，够唯一即可
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`
}

function submitOrder() {
  if (submitLoading.value) {
    return
  }
  const now = Date.now()
  if (now - lastSubmitTime < 1000) {
    toast.warning('操作过于频繁，请稍候...')
    return
  }
  lastSubmitTime = now

  if (!ticketInfoArr.value || ticketInfoArr.value.length === 0) {
    toast.warning('请先添加至少一位实名观演人！')
    return
  }

  // 不为用户代选观演人：代选会让用户在下单前看不到"这单用谁的证件"，
  // 出票后才发现身份不符只能走退票。这里要求显式勾选。
  if (ticketUserIdArr.value.length !== requiredCount.value) {
    toast.error(
      `您购买了 ${requiredCount.value} 张票，请勾选 ${requiredCount.value} 位实名观演人（当前已选 ${ticketUserIdArr.value.length} 位）`,
    )
    return
  }

  const orderCreateParams = buildOrderParams()

  submitLoading.value = true
  queueState.value = 'queuing'
  dialogTitle.value = '正在为您排队出票'
  dialogMessage.value = '高并发配票处理中，请稍候...'
  dialogVisible.value = true
  orderCreateV2Api(orderCreateParams).then((response) => {
    if (isSuccessResponse(response) && response.data != null) {
      startPolling(response.data, Date.now())
    } else {
      // 不提供同步回落：过载时同步链路会被进一步打垮，形成雪崩正反馈。
      submitLoading.value = false
      dialogShow(response?.message)
    }
  }).catch(() => {
    submitLoading.value = false
    dialogShow()
  })
}

function dialogShow(message?: string) {
  queueState.value = 'failed'
  dialogTitle.value = '出票未成功'
  dialogMessage.value =
    message || '本次出票未成功，请稍后点击「重新提交」重试；请勿短时间内重复下单。'
  dialogVisible.value = true
}

function showTimeoutDialog() {
  queueState.value = 'timeout'
  dialogTitle.value = '出票排队中'
  dialogMessage.value =
    '订单已提交并正在排队处理中，您可以继续等待结果，或前往「我的订单」查看最新状态。'
  dialogVisible.value = true
}

function loadingClose() {
  submitLoading.value = false
}

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<style scoped lang="scss">
.order-confirm-page {
  background: var(--tf-paper);
}

.order-confirm-container {
  width: min(740px, 100% - 32px);
  margin: 40px auto 72px;
  display: flex;
  flex-direction: column;
  gap: 32px;
}

.service-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  padding-bottom: 20px;
  border-bottom: 1px solid var(--tf-line);
}

.order-card-shell {
  display: flex;
  flex-direction: column;
  gap: 32px;
}

.section-block {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-bottom: 24px;
  border-bottom: 1px solid var(--tf-line);

  &__title {
    font-size: var(--tf-text-label);
    font-family: var(--tf-font-mono);
    font-weight: 600;
    letter-spacing: 0.1em;
    text-transform: uppercase;
    color: var(--tf-ink-3);
    display: flex;
    align-items: center;
    gap: 8px;
  }
}

.delivery-info {
  display: flex;
  flex-direction: column;
  gap: 6px;

  .delivery-badge {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .delivery-desc {
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-3);
  }
}

.contact-num {
  font-size: var(--tf-text-body);
  color: var(--tf-ink);
  font-weight: 500;
  font-family: var(--tf-font-mono);
}

.pay-option {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid var(--tf-line-strong);
  border-left: 2px solid var(--tf-ink);
  background: var(--tf-paper-sunken);
  border-radius: var(--tf-radius-sm);
  width: 100%;
  box-sizing: border-box;

  .pay-icon {
    width: 24px;
    height: 24px;
    object-fit: contain;
  }

  .pay-name {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
    margin-right: auto;
  }
}

.queue-dialog-content {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 10px;
  padding: 20px 8px;
}

.queue-dialog-msg {
  margin: 0;
  font-size: var(--tf-text-lead);
  font-weight: 600;
  color: var(--tf-ink);
}

.queue-dialog-sub {
  margin: 0;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
}

.queue-pulse {
  position: relative;
  width: 36px;
  height: 36px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;

  &__dot {
    width: 10px;
    height: 10px;
    border-radius: var(--tf-radius-pill);
    background: var(--tf-ink);
  }

  &__ring {
    position: absolute;
    inset: 0;
    border-radius: var(--tf-radius-pill);
    border: 1.5px solid var(--tf-ink);
    opacity: 0;
    animation: tf-queue-ping 1.5s cubic-bezier(0, 0, 0.2, 1) infinite;
  }
}

@keyframes tf-queue-ping {
  0% {
    transform: scale(0.4);
    opacity: 0.75;
  }
  100% {
    transform: scale(1.2);
    opacity: 0;
  }
}
</style>