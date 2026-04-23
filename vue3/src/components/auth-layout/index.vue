<template>
  <div class="auth-page">
    <div class="auth-container">
      <div class="auth-card">
        <AuthShowcase :title="showcaseTitle" :subtitle="showcaseSubtitle" :features="features" />

        <div class="auth-form-panel">
          <router-link to="/index" class="mobile-back-link">
            <el-icon :size="14"><ArrowLeft /></el-icon>
            <span>返回首页</span>
          </router-link>
          <h2 class="form-title">{{ formTitle }}</h2>
          <slot />
        </div>
      </div>
    </div>
    <slot name="after" />
  </div>
</template>

<script setup lang="ts">
/**
 * 登录 / 注册共用的整页外壳：左侧品牌面板 + 右侧表单面板 + 表单通用排版。
 *
 * 抽之前两个页面各写一份 `.login-page/.register-page`、卡片、面板、标题、
 * 提交按钮、页脚链接和 991px 断点（约 200 行近似重复的 SCSS）。
 * 现在差异只剩「标题、卖点、表单内容」，由 props 与默认插槽提供。
 */
import { ArrowLeft } from '@element-plus/icons-vue'
import AuthShowcase, { type ShowcaseFeature } from '@/components/auth-showcase/index.vue'

interface Props {
  formTitle: string
  showcaseTitle: string
  showcaseSubtitle: string
  features: ShowcaseFeature[]
}

defineProps<Props>()
</script>

<style scoped lang="scss">
.auth-page {
  min-height: 100vh;
  background: var(--tf-bg);
  display: flex;
  flex-direction: column;
}

.auth-container {
  flex: 1;
  display: flex;
  justify-content: center;
  align-items: center;
  padding: 60px 20px;
}

.auth-card {
  width: min(960px, 100%);
  min-height: 560px;
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-lg);
  display: flex;
  overflow: hidden;
}

.auth-form-panel {
  width: clamp(320px, 47%, 450px);
  flex-shrink: 0;
  padding: 44px 40px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}

.form-title {
  font-size: 22px;
  font-weight: 700;
  color: var(--tf-text-primary);
  margin: 0 0 20px 0;
}

/* 插槽里的表单元素由本组件统一排版 */
:deep(.error-tips) {
  display: flex;
  align-items: center;
  gap: 8px;
  background: var(--tf-warning-soft);
  border: 1px solid var(--tf-warning-border);
  color: var(--tf-warning-strong);
  padding: 10px 14px;
  border-radius: var(--tf-radius-sm);
  font-size: 13px;
  margin-bottom: 16px;
}

.mobile-back-link {
  display: none;
  align-items: center;
  gap: 5px;
  font-size: var(--tf-text-sm);
  font-weight: 500;
  color: var(--tf-text-secondary);
  text-decoration: none;
  margin-bottom: 16px;
  width: fit-content;
  transition: color var(--tf-duration-fast) var(--tf-ease);

  &:hover {
    color: var(--tf-primary-text);
  }
}

:deep(.submit-btn) {
  width: 100%;
  height: 44px;
  font-size: var(--tf-text-md);
  font-weight: 600;
  border-radius: var(--tf-radius-control);
  margin-top: 12px;
  transition: transform var(--tf-duration-fast) var(--tf-ease),
    background-color var(--tf-duration) var(--tf-ease);

  &:active:not(:disabled) {
    transform: scale(0.98);
  }
}

:deep(.form-footer) {
  display: flex;
  justify-content: center;
  gap: 6px;
  font-size: 14px;
  color: var(--tf-text-secondary);
  margin-top: 20px;

  a {
    color: var(--tf-primary-text);
    font-weight: 600;
    text-decoration: none;

    &:hover {
      text-decoration: underline;
    }
  }
}

@media (max-width: 991px) {
  .mobile-back-link {
    display: inline-flex;
  }

  .auth-container {
    padding: 32px 16px;
  }

  .auth-card {
    width: 100%;
    max-width: 480px;
    min-height: 0;
  }

  .auth-form-panel {
    width: 100%;
    padding: 32px 24px;
  }
}
</style>