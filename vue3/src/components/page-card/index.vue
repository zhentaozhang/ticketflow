<template>
  <section class="page-card">
    <div class="page-card__header">
      <div class="page-card__heading">
        <span class="page-card__title">{{ title }}</span>
        <span v-if="description || $slots.description" class="page-card__desc">
          <slot name="description">{{ description }}</slot>
        </span>
      </div>
      <div v-if="$slots.actions" class="page-card__actions">
        <slot name="actions" />
      </div>
    </div>

    <div class="page-card__body" :class="{ 'page-card__body--flush': flush }">
      <slot />
    </div>
  </section>
</template>

<script setup lang="ts">
/**
 * 账户中心 / 订单 / 个人信息共用的页面卡片外壳。
 *
 * 抽之前 accountSettings、orderManagement、personInfo 各写一份 `.page-card`，
 * 三份的标题字号一致但内边距已经从 20/24/28 漂开。现在只保留这一份，
 * 需要贴边的内容（如订单列表）用 flush 关掉 body 内边距。
 */
interface Props {
  title: string
  /** 标题下的说明文案，也可用 #description 插槽 */
  description?: string
  /** 内容自己带内边距时设为 true（body 不再加 padding） */
  flush?: boolean
}

withDefaults(defineProps<Props>(), {
  description: '',
  flush: false,
})
</script>

<style scoped lang="scss">
.page-card {
  background: var(--tf-surface);
  border-radius: var(--tf-radius-lg);
  border: 1px solid var(--tf-border);
  box-shadow: var(--tf-shadow-sm);
  overflow: hidden;

  &__header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
    padding: 20px 28px 18px;
    border-bottom: 1px solid var(--tf-border);
  }

  &__heading {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }

  &__title {
    font-size: 17px;
    font-weight: 700;
    color: var(--tf-text-primary);
  }

  &__desc {
    font-size: var(--tf-text-xs);
    color: var(--tf-text-secondary);
  }

  &__body {
    padding: 32px 28px;
  }

  &__body--flush {
    padding: 0;
  }

  /* 账户设置 4 个子页共用的表单排版，样式只在这里定义一份 */
  :deep(.edit-form) {
    max-width: 420px;
  }

  :deep(.edit-form__actions) {
    display: flex;
    gap: 12px;
    margin-top: 8px;
  }

  :deep(.edit-form__actions .el-button) {
    flex: 1;
  }

  :deep(.edit-form__actions .el-button + .el-button) {
    margin-left: 0;
  }
}

@media (max-width: 767px) {
  .page-card {
    &__header {
      padding: 16px 20px 14px;
    }

    &__body {
      padding: 20px 16px;
    }

    &__body--flush {
      padding: 0;
    }
  }
}
</style>