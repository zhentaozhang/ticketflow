<template>
  <div class="pay-success-page">
    <div class="pay-success-container">
      <div class="success-card">
        <div class="success-card__icon">
          <el-icon :size="32"><CircleCheckFilled /></el-icon>
        </div>
        <h1 class="success-card__title">支付成功</h1>
        <p class="order-no-tip tf-tabular" v-if="orderNumber">订单编号：<strong>{{ orderNumber }}</strong></p>
        <p class="success-card__desc">感谢您的购买，您可以在“我的订单”中查看出票状态与票夹入场凭证。</p>
        <div class="success-card__actions">
          <el-button size="large" plain @click="continueQuery">继续逛逛</el-button>
          <el-button size="large" type="primary" @click="orderQuery">查看订单详情</el-button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { CircleCheckFilled } from '@element-plus/icons-vue'
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { PAYING_ORDER_KEY } from '@/utils/orderContext'

const route = useRoute()
const router = useRouter()

/**
 * 订单号来自路由参数。
 *
 * 订单号优先取路由参数：history.state 刷新即丢，localStorage 会把订单号
 * 长期留在本地、并在多个标签页之间互相覆盖。路由参数既能在支付宝回流时
 * 带上，也能被用户刷新/收藏。
 */
const orderNumber = computed<string>(() => {
  const fromRoute = route.params.orderNumber
  if (typeof fromRoute === 'string' && fromRoute) return fromRoute
  return sessionStorage.getItem(PAYING_ORDER_KEY) || ''
})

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

// 支付已完成，清掉支付中的临时标记
sessionStorage.removeItem(PAYING_ORDER_KEY)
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
