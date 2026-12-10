<template>
  <div class="not-found">
    <div class="not-found__content">
      <div class="not-found__num tf-display" aria-hidden="true">404</div>
      <span class="not-found__badge tf-mono">ERROR 404 · PAGE NOT FOUND</span>
      <h1 class="not-found__title tf-display">页面走丢了</h1>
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
  background: var(--tf-paper);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48px 20px;

  &__content {
    max-width: 520px;
    text-align: center;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 14px;
  }

  &__num {
    font-size: clamp(104px, 16vw, 176px);
    font-weight: 700;
    line-height: 0.95;
    letter-spacing: -0.04em;
    color: transparent;
    -webkit-text-stroke: 1.5px var(--tf-ink);
    user-select: none;
    margin-bottom: 4px;
  }

  &__badge {
    font-size: var(--tf-text-label);
    letter-spacing: 0.14em;
    color: var(--tf-ink-3);
  }

  &__title {
    font-size: var(--tf-text-page);
    font-weight: 600;
    color: var(--tf-ink);
    margin: 0;
  }

  &__desc {
    font-size: var(--tf-text-body);
    color: var(--tf-ink-2);
    margin: 0;
    line-height: 1.7;
  }

  &__actions {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 12px;
    margin-top: 16px;
  }
}
</style>
