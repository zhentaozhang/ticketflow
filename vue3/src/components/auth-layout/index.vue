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
  background: var(--tf-paper);
  display: flex;
  flex-direction: column;
}

.auth-container {
  flex: 1;
  display: flex;
  min-height: 100vh;
}

.auth-card {
  width: 100%;
  display: grid;
  grid-template-columns: minmax(0, 55fr) minmax(0, 45fr);
  min-height: 100vh;
}

.auth-form-panel {
  background: var(--tf-paper-raised);
  border-left: 1px solid var(--tf-line);
  padding: 56px 48px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;

  > * {
    width: 100%;
    max-width: 360px;
  }
}

.form-title {
  font-family: var(--tf-font-display);
  font-size: var(--tf-text-page);
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
  margin: 0 0 28px 0;
}

/* 下划线输入风格 */
.auth-form-panel :deep(.el-input__wrapper) {
  border-radius: 0;
  background: transparent;
  box-shadow: 0 -1px 0 0 var(--tf-line-strong) inset !important;
  padding-inline: 2px;

  &:hover {
    box-shadow: 0 -1px 0 0 var(--tf-ink-2) inset !important;
  }

  &.is-focus {
    box-shadow: 0 -2px 0 0 var(--tf-ink) inset !important;
  }
}

:deep(.error-tips) {
  display: flex;
  align-items: center;
  gap: 8px;
  background: var(--tf-paper-sunken);
  border-left: 2px solid var(--tf-stamp);
  color: var(--tf-ink);
  padding: 10px 14px;
  font-size: var(--tf-text-caption);
  margin-bottom: 18px;
}

.mobile-back-link {
  display: none;
  align-items: center;
  gap: 6px;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  text-decoration: none;
  margin-bottom: 24px;
  width: fit-content;
  transition: color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    color: var(--tf-ink);
  }
}

:deep(.submit-btn) {
  width: 100%;
  height: 44px;
  font-size: var(--tf-text-body);
  font-weight: 500;
  border-radius: var(--tf-radius-sm);
  margin-top: 16px;
}

:deep(.form-footer) {
  display: flex;
  justify-content: center;
  gap: 6px;
  font-size: var(--tf-text-caption);
  color: var(--tf-ink-3);
  margin-top: 24px;

  a {
    color: var(--tf-ink);
    font-weight: 600;
    text-decoration: underline;
    text-underline-offset: 3px;
  }
}

@media (max-width: 991px) {
  .mobile-back-link {
    display: inline-flex;
  }

  .auth-card {
    grid-template-columns: 1fr;
  }

  .auth-form-panel {
    border-left: 0;
    padding: 40px 24px;
    background: var(--tf-paper);
  }
}
</style>