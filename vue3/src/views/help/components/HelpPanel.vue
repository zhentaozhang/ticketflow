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
  max-width: 68ch;
  padding: 0;
}

.panel-title {
  font-family: var(--tf-font-display);
  font-size: var(--tf-text-section);
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
  margin: 0 0 10px 0;
}

.panel-desc {
  font-size: var(--tf-text-body);
  color: var(--tf-ink-2);
  margin: 0 0 28px 0;
  padding-bottom: 20px;
  border-bottom: 1px solid var(--tf-line);
}
</style>
