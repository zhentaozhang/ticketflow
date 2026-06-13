<template>
  <section class="content-panel">
    <h2 class="panel-title">{{ title }}</h2>
    <p v-if="desc" class="panel-desc">{{ desc }}</p>
    <slot />
  </section>
</template>

<script setup lang="ts">
/**
 * 帮助中心各面板共用的卡片外壳。
 *
 * 8 个面板共用这一层 `.content-panel` + `.panel-title`：
 * 标题字号、内边距、圆角只在这里定义，不要在各面板里另写一份。
 */
interface Props {
  title: string
  desc?: string
}

withDefaults(defineProps<Props>(), { desc: '' })
</script>

<style scoped lang="scss">
.content-panel {
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  padding: 32px;
  box-shadow: var(--tf-shadow-sm);
}

.panel-title {
  font-size: 20px;
  font-weight: 700;
  color: var(--tf-text-primary);
  margin: 0 0 8px 0;
}

.panel-desc {
  font-size: 14px;
  color: var(--tf-text-secondary);
  margin: 0 0 24px 0;
}

@media (max-width: 767px) {
  .content-panel {
    padding: 20px 16px;
  }
}
</style>
