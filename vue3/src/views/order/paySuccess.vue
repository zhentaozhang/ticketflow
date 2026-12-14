<template>
  <div class="pay-success-page">
    <div class="pay-success-container">
      <div class="success-card">
        <div class="success-card__icon" :class="{ 'is-warning': status !== 'paid' }">
          <el-icon :size="32">
            <CircleCheckFilled v-if="status === 'paid'" />
            <WarningFilled v-else />
          </el-icon>
        </div>
        <h1 class="success-card__title">{{ title }}</h1>
        <p class="order-no-tip tf-tabular" v-if="orderNumber">订单编号：<strong>{{ orderNumber }}</strong></p>
        <p class="success-card__desc">{{ description }}</p>
        <div class="success-card__actions">
          <el-button
            v-if="status !== 'paid' && orderNumber"
            size="large"
            :loading="checking"
            @click="refreshStatus"
          >
            刷新支付状态
          </el-button>
          <el-button size="large" plain @click="continueQuery">继续逛逛</el-button>
          <el-button size="large" type="primary" @click="orderQuery">查看订单详情</el-button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { CircleCheckFilled, WarningFilled } from '@element-plus/icons-vue'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { PAYING_ORDER_KEY } from '@/utils/orderContext'
import { payCheckApi } from '@/api/order'
import { resolvePaySuccessOrderNumber } from '@/utils/orderStatus'

const route = useRoute()
const router = useRouter()
const PAY_CHANNEL_ALIPAY = 1
const ORDER_STATUS_PAID = 3

/**
 * 订单号优先级：路由 params → 支付宝同步回流 query.out_trade_no → sessionStorage 兜底。
 *
 * 后端 ORDER_PAY_RETURN_URL 默认指向 `/order/paySuccess`（不带路径段），
 * 支付宝回跳会把订单号附在 `?out_trade_no=...` 上；同时在仅靠 sessionStorage 兜底时
 * 把订单号写回路由参数，避免用户刷新当前页后变成「未找到订单」。
 */
const initialOrderNumber = resolvePaySuccessOrderNumber(
  route.params.orderNumber,
  route.query.out_trade_no,
  sessionStorage.getItem(PAYING_ORDER_KEY),
)
const orderNumber = ref<string>(initialOrderNumber)

/** 支付已完成，清掉支付中的临时标记（必须在抄走订单号之后） */
sessionStorage.removeItem(PAYING_ORDER_KEY)
if (orderNumber.value && !route.params.orderNumber && !route.query.out_trade_no) {
  void router.replace({ name: 'PaySuccess', params: { orderNumber: orderNumber.value } })
}

type PayStatus = 'checking' | 'paid' | 'unknown' | 'missing'
const status = ref<PayStatus>(orderNumber.value ? 'checking' : 'missing')
const checking = ref(false)

const title = computed<string>(() => {
  if (status.value === 'paid') return '支付成功'
  if (status.value === 'missing') return '未找到订单'
  if (status.value === 'unknown') return '支付结果待确认'
  return '正在确认支付结果'
})

const description = computed<string>(() => {
  if (status.value === 'paid') {
    return '感谢您的购买，您可以在“我的订单”中查看出票状态与票夹入场凭证。'
  }
  if (status.value === 'missing') {
    return '没有拿到订单号，请到“我的订单”中查看最近的支付结果。'
  }
  return '支付结果可能还在处理中，请稍后刷新；不要以支付宝页面提示作为最终出票依据。'
})

/**
 * 支付成功页不能只看 URL 就宣布成功：用户可能在收银台取消后手动回到这里。
 * 以订单服务的 payCheck 为准，只有 orderStatus=PAY 才显示成功。
 */
async function refreshStatus(): Promise<void> {
  if (!orderNumber.value || checking.value) return
  checking.value = true
  status.value = 'checking'
  try {
    const response = await payCheckApi({
      orderNumber: orderNumber.value,
      payChannelType: PAY_CHANNEL_ALIPAY,
    })
    status.value = Number(response?.data?.orderStatus) === ORDER_STATUS_PAID ? 'paid' : 'unknown'
  } catch {
    status.value = 'unknown'
  } finally {
    checking.value = false
  }
}

const continueQuery = () => {
  router.replace({ name: 'Home' })
}

const orderQuery = () => {
  if (orderNumber.value) {
    router.push({ name: 'orderDetail', params: { orderNumber: orderNumber.value } })
  } else {
    router.push({ name: 'OrderManagement' })
  }
}

onMounted(() => {
  void refreshStatus()
})
</script>

<style scoped lang="scss">
.pay-success-page {
  background: var(--tf-paper);
}

.pay-success-container {
  min-height: 60vh;
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 64px 20px;
}

.success-card {
  width: min(520px, 100%);
  background: var(--tf-paper-raised);
  border-radius: var(--tf-radius-sm);
  border: 1px solid var(--tf-line-strong);
  box-shadow: var(--tf-shadow-1);
  padding: 48px 40px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;

  &__icon {
    width: 52px;
    height: 52px;
    border-radius: var(--tf-radius-sm);
    background: var(--tf-paper-sunken);
    color: var(--tf-success);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 20px;

    &.is-warning {
      color: var(--tf-warning);
    }
  }

  &__title {
    font-family: var(--tf-font-display);
    font-size: var(--tf-text-page);
    font-weight: 600;
    letter-spacing: -0.02em;
    color: var(--tf-ink);
    margin: 0 0 14px 0;
  }

  .order-no-tip {
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-3);
    padding: 6px 14px;
    border-top: 1px dashed var(--tf-line-strong);
    border-bottom: 1px dashed var(--tf-line-strong);
    margin: 0 0 18px 0;

    strong {
      color: var(--tf-ink);
      font-weight: 600;
      font-family: var(--tf-font-mono);
    }
  }

  &__desc {
    font-size: var(--tf-text-body);
    color: var(--tf-ink-2);
    line-height: 1.7;
    margin: 0 0 32px 0;
  }

  &__actions {
    display: flex;
    gap: 12px;
    width: 100%;
    justify-content: center;

    .el-button {
      min-width: 136px;
    }
  }
}
</style>
