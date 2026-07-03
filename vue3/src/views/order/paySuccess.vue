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
  background: var(--tf-bg);
}

.pay-success-container {
  min-height: 60vh;
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 60px 20px;
}

.success-card {
  width: min(520px, 100%);
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-md);
  padding: 48px 40px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;

  &__icon {
    width: 64px;
    height: 64px;
    border-radius: 50%;
    background: var(--tf-success-soft);
    color: var(--tf-success-text);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 20px;
  }

  &__title {
    font-size: var(--tf-text-2xl);
    font-weight: 700;
    color: var(--tf-text-primary);
    margin: 0 0 10px 0;
  }

  .order-no-tip {
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
    background: var(--tf-surface-sunken);
    border: 1px solid var(--tf-border);
    padding: 5px 14px;
    border-radius: var(--tf-radius-control);
    margin: 0 0 16px 0;

    strong {
      color: var(--tf-text-primary);
      font-weight: 600;
      font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    }
  }

  &__desc {
    font-size: 14px;
    color: var(--tf-text-secondary);
    line-height: 1.6;
    margin: 0 0 32px 0;
  }

  &__actions {
    display: flex;
    gap: 16px;
    width: 100%;
    justify-content: center;

    .el-button {
      min-width: 130px;
      font-weight: 600;
    }
  }
}
</style>
