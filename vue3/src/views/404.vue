<template>
  <div class="not-found">
    <div class="not-found__content">
      <span class="not-found__badge tf-tabular">404 · PAGE NOT FOUND</span>
      <h1 class="not-found__title">页面走丢了</h1>
      <p class="not-found__desc">您要找的演出可能已下架，或访问的链接地址已变更</p>
      <div class="not-found__actions">
        <el-button type="primary" size="large" @click="goHome">
          <el-icon><House /></el-icon>
          返回首页
        </el-button>
        <el-button size="large" plain @click="goOrders">
          我的订单
        </el-button>
        <el-button size="large" plain @click="goBack">
          返回上一页
        </el-button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'
import { House } from '@element-plus/icons-vue'

const router = useRouter()

function goHome(): void {
  router.push({ name: 'Home' })
}

function goOrders(): void {
  router.push({ name: 'OrderManagement' })
}

function goBack(): void {
  if (window.history.state?.back) {
    router.back()
    return
  }
  goHome()
}
</script>

<style scoped lang="scss">
.not-found {
  flex: 1;
  background: var(--tf-bg);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px 20px;

  &__content {
    max-width: 460px;
    text-align: center;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 14px;
  }

  &__badge {
    display: inline-block;
    padding: 4px 12px;
    border-radius: var(--tf-radius-sm);
    background: var(--tf-primary-light);
    color: var(--tf-primary-text);
    font-size: var(--tf-text-xs);
    font-weight: 700;
    letter-spacing: 0.5px;
  }

  &__title {
    font-size: var(--tf-text-2xl);
    font-weight: 700;
    color: var(--tf-text-primary);
    margin: 4px 0 0;
  }

  &__desc {
    font-size: var(--tf-text-base);
    color: var(--tf-text-secondary);
    margin: 0;
    line-height: 1.6;
  }

  &__actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 10px;
    margin-top: 12px;
  }
}
</style>
