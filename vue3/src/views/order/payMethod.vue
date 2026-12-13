<template>
  <div class="pay-method-page">
    <div class="pay-card">
      <div class="pay-card__header">
        <el-button :icon="ArrowLeft" circle @click="router.back()" />
        <div class="pay-card__title">订单支付</div>
      </div>
      <div class="pay-card__body">
        <el-skeleton v-if="loading" :rows="3" animated />

        <template v-else-if="orderDetailData">
          <TfTicketStub eyebrow="PAYMENT RECEIPT · 订单支付" :code="orderNumber">
            <div class="order-summary__title tf-display">{{ orderDetailData.programTitle }}</div>
            <template #footer>
              <div class="order-summary__price-row">
                <span class="tf-label">AMOUNT DUE</span>
                <span class="order-summary__price tf-mono">¥{{ orderDetailData.orderPrice }}</span>
              </div>
            </template>
          </TfTicketStub>

          <div class="channel-card">
            <img :src="pay" alt="Alipay" class="channel-card__logo" />
            <div class="channel-card__info">
              <div class="channel-card__name">支付宝安全支付</div>
              <div class="channel-card__tip">支持支付宝 APP / 网页一键快捷支付 · 当前仅支持支付宝</div>
            </div>
          </div>

          <div v-if="!isPayable" class="pay-status-notice">
            当前订单状态为「{{ getOrderStatus(orderDetailData.orderStatus) }}」，暂不支持支付
          </div>

          <el-button
            type="primary"
            size="large"
            class="pay-submit-btn"
            :loading="paying"
            :disabled="!isPayable"
            @click="continuePay"
          >
            {{ isPayable ? '前往支付宝支付' : `订单${getOrderStatus(orderDetailData.orderStatus)}` }}
          </el-button>

          <el-button
            v-if="!isPayable"
            plain
            size="large"
            class="pay-submit-btn"
            @click="router.replace({ name: 'orderDetail', params: { orderNumber } })"
          >
            查看订单详情
          </el-button>

          <div v-if="payChecking" class="pay-check-tip">
            <el-icon class="is-loading"><Loading /></el-icon>
            正在确认支付结果，请勿关闭页面…
          </div>
        </template>

        <TfEmpty
          v-else
          icon="order"
          title="未找到该订单"
          description="请返回订单列表重试或重新发起下单"
        >
          <template #action>
            <el-button type="primary" @click="router.replace({ name: 'OrderManagement' })">
              返回订单列表
            </el-button>
          </template>
        </TfEmpty>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import pay from '@/assets/section/pay.png'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { PAYING_ORDER_KEY } from '@/utils/orderContext'
import { getOrderDetailApi, orderPayApi, payCheckApi } from '@/api/order'
import type { OrderDetailVo } from '@/types/api'
import { toast } from '@/utils/toast'
import { ArrowLeft, Loading } from '@element-plus/icons-vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import TfTicketStub from '@/components/ui/TfTicketStub.vue'
import { isSuccessResponse } from '@/utils/response'
import { getOrderStatus, isPayableStatus } from '@/utils/orderStatus'

/** 支付后状态确认：3 秒一次，最多查 10 分钟（超过就认为用户已离开，不再打扰） */
const PAY_CHECK_INTERVAL_MS = 3000
const PAY_CHECK_MAX_MS = 10 * 60 * 1000
/** 支付成功对应的订单状态，与后端 OrderStatus.PAY 一致 */
const ORDER_STATUS_PAID = 3
/** 非待支付终止态（2 已取消 / 4 已退单 / 5 退款中），命中后立即停止轮询 */
const ORDER_TERMINAL_UNPAYABLE_STATUSES = new Set([2, 4, 5])
/** 支付宝渠道编码，与后端 PayChannel.ALIPAY.getCode() 一致 */
const PAY_CHANNEL_ALIPAY = 1

const route = useRoute()
const router = useRouter()

const orderDetailData = ref<OrderDetailVo | null>(null)
const loading = ref(false)
const paying = ref(false)
const payChecking = ref(false)
let payCheckTimer: ReturnType<typeof setTimeout> | null = null
let payCheckStartedAt = 0

/** 订单号优先取路由参数，其次才用 sessionStorage 兜底（兼容旧跳转） */
const orderNumber = computed<string>(() => {
  const fromRoute = route.params.orderNumber
  if (typeof fromRoute === 'string' && fromRoute) return fromRoute
  return sessionStorage.getItem(PAYING_ORDER_KEY) || ''
})

const isPayable = computed<boolean>(() =>
  orderDetailData.value ? isPayableStatus(orderDetailData.value.orderStatus) : false,
)

onMounted(() => {
  if (!orderNumber.value) {
    toast.warning('缺少订单号，正在返回订单列表')
    router.replace({ name: 'OrderManagement' })
    return
  }
  sessionStorage.setItem(PAYING_ORDER_KEY, orderNumber.value)
  fetchOrderDetail()
})

onBeforeUnmount(() => {
  stopPayCheck()
})

async function fetchOrderDetail(): Promise<void> {
  loading.value = true
  try {
    const response = await getOrderDetailApi({ orderNumber: orderNumber.value })
    orderDetailData.value = response?.data ?? null
  } catch {
    orderDetailData.value = null
  } finally {
    loading.value = false
  }
}

async function continuePay(): Promise<void> {
  if (paying.value) return

  // 详情还没拿到时先补一次，避免用空标题/0 元去发起支付
  if (!orderDetailData.value) {
    await fetchOrderDetail()
  }
  if (!orderDetailData.value) {
    toast.error('订单信息加载失败，请刷新后重试')
    return
  }
  if (!isPayable.value) {
    toast.warning(`当前订单状态为「${getOrderStatus(orderDetailData.value.orderStatus)}」，无法支付`)
    return
  }

  paying.value = true
  try {
    const response = await orderPayApi({
      platform: 3,
      orderNumber: orderNumber.value,
      subject: orderDetailData.value.programTitle || '门票订购',
      price: orderDetailData.value.orderPrice ?? 0,
      channel: 'alipay',
      payBillType: 1,
    })

    if (!isSuccessResponse(response) || !response?.data) {
      toast.error(response?.message || '支付请求失败')
      return
    }

    // 支付宝返回的是一个自动提交的表单 HTML。优先在新标签页中打开收银台，
    // 让主文档保持存活并轮询支付状态；若浏览器拦截弹窗则回退为当前页表单跳转。
    submitPayForm(response.data)
    startPayCheck()
  } catch {
    toast.error('网络异常，支付请求失败')
  } finally {
    paying.value = false
  }
}

function submitPayForm(html: string): void {
  const payWindow = window.open('', '_blank')
  if (payWindow && payWindow.document) {
    payWindow.document.open()
    payWindow.document.write(html)
    payWindow.document.close()
    payPopup = payWindow
    return
  }

  // 弹窗被拦截时，将表单挂载到当前页面隐藏容器直接提交跳转收银台
  const container = document.createElement('div')
  container.style.display = 'none'
  container.innerHTML = html
  document.body.appendChild(container)
  const form = container.querySelector('form')
  if (form) {
    form.submit()
  } else {
    container.remove()
    toast.error('支付表单解析失败，请刷新页面后重试')
  }
}

let payPopup: Window | null = null

/**
 * 轮询支付结果
 *
 * 支付宝同步回调（后端 orderPayReturnUrl）在 SPA 场景下不一定能把用户带回
 * 支付成功页，因此这里主动查订单状态作为主要判据。
 */
function startPayCheck(): void {
  stopPayCheck()
  payChecking.value = true
  payCheckStartedAt = Date.now()
  scheduleNextPayCheck()
}

function scheduleNextPayCheck(): void {
  payCheckTimer = setTimeout(async () => {
    if (Date.now() - payCheckStartedAt > PAY_CHECK_MAX_MS) {
      stopPayCheck()
      toast.info('暂未查询到支付结果，可稍后在「我的订单」中查看')
      return
    }
    try {
      const response = await payCheckApi({
        orderNumber: orderNumber.value,
        payChannelType: PAY_CHANNEL_ALIPAY,
      })
      const status = Number(response?.data?.orderStatus)
      if (status === ORDER_STATUS_PAID) {
        stopPayCheck()
        sessionStorage.removeItem(PAYING_ORDER_KEY)
        router.replace({
          name: 'PaySuccess',
          params: { orderNumber: orderNumber.value },
        })
        return
      }
      if (ORDER_TERMINAL_UNPAYABLE_STATUSES.has(status)) {
        stopPayCheck()
        sessionStorage.removeItem(PAYING_ORDER_KEY)
        if (orderDetailData.value) {
          orderDetailData.value = { ...orderDetailData.value, orderStatus: status }
        }
        toast.warning(`订单状态已变更为「${getOrderStatus(status)}」，已停止查询支付结果`)
        return
      }
    } catch {
      // 单次查询失败不终止轮询，后端可能还在处理回调
    }
    scheduleNextPayCheck()
  }, PAY_CHECK_INTERVAL_MS)
}

function stopPayCheck(): void {
  payChecking.value = false
  if (payCheckTimer) {
    clearTimeout(payCheckTimer)
    payCheckTimer = null
  }
  if (payPopup && !payPopup.closed) {
    try {
      payPopup.close()
    } catch {
      // 跨域窗口关闭受限时忽略
    }
  }
  payPopup = null
}
</script>

<style scoped lang="scss">
.pay-method-page {
  background: var(--tf-paper);
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: 56px 20px 80px;
  box-sizing: border-box;
}

.pay-card {
  width: min(560px, 100%);

  &__header {
    display: flex;
    align-items: center;
    gap: 14px;
    padding-bottom: 20px;
    border-bottom: 1px solid var(--tf-line-strong);
    margin-bottom: 28px;
  }

  &__title {
    font-family: var(--tf-font-display);
    font-size: var(--tf-text-section);
    font-weight: 600;
    letter-spacing: -0.02em;
    color: var(--tf-ink);
  }

  &__body {
    display: flex;
    flex-direction: column;
    gap: 24px;
  }
}

.order-summary__title {
  font-size: 20px;
  font-weight: 600;
  color: var(--tf-ink);
  line-height: 1.35;
}

.order-summary__price-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
}

.order-summary__price {
  font-size: 32px;
  font-weight: 600;
  color: var(--tf-stamp-text);
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.channel-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 18px;
  border: 1px solid var(--tf-line-strong);
  border-left: 2px solid var(--tf-ink);
  border-radius: var(--tf-radius-sm);
  background: var(--tf-paper-sunken);

  &__logo {
    width: 32px;
    height: 32px;
    object-fit: contain;
  }

  &__info {
    display: flex;
    flex-direction: column;
    gap: 2px;
  }

  &__name {
    font-size: var(--tf-text-body);
    font-weight: 600;
    color: var(--tf-ink);
  }

  &__tip {
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
  }
}

.pay-status-notice {
  padding: 12px 16px;
  border-radius: var(--tf-radius-sm);
  background: var(--tf-paper-sunken);
  border-left: 2px solid var(--tf-warning);
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-2);
}

.pay-submit-btn {
  width: 100%;
  height: 44px;
  font-size: var(--tf-text-body);
  font-weight: 500;
  border-radius: var(--tf-radius-sm);
}

.pay-check-tip {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
}
</style>
