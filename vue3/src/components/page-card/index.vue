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
  max-width: 820px;

  &__header {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
    padding-bottom: 18px;
    border-bottom: 1px solid var(--tf-line-strong);
  }

  &__heading {
    display: flex;
    flex-direction: column;
    gap: 6px;
    min-width: 0;
  }

  &__title {
    font-family: var(--tf-font-display);
    font-size: var(--tf-text-section);
    font-weight: 600;
    letter-spacing: -0.02em;
    color: var(--tf-ink);
    line-height: 1.2;
  }

  &__desc {
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-3);
  }

  &__body {
    padding: 28px 0;
  }

  &__body--flush {
    padding: 0;
  }

  :deep(.edit-form) {
    max-width: 440px;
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
      padding-bottom: 14px;
    }

    &__title {
      font-size: 22px;
    }

    &__body {
      padding: 20px 0;
    }

    &__body--flush {
      padding: 0;
    }
  }
}
</style>