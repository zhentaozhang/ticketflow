<template>
  <HelpPanel title="常见问题 (FAQ)" desc="">
    <div class="faq-search">
      <el-input
        v-model="keyword"
        placeholder="搜索您遇到的问题..."
        :prefix-icon="Search"
        clearable
        size="large"
      />
    </div>

    <el-collapse v-if="filtered.length" v-model="activeIndex" accordion class="faq-collapse">
      <el-collapse-item v-for="(item, idx) in filtered" :key="item.q" :title="item.q" :name="idx">
        <div class="faq-answer">{{ item.a }}</div>
      </el-collapse-item>
    </el-collapse>

    <TfEmpty
      v-else
      size="sm"
      icon="search"
      title="没有匹配的问题"
      description="换个关键词或浏览左侧其他分类试试"
    />
  </HelpPanel>
</template>

<script setup lang="ts">
/**
 * 帮助中心 - 常见问题。
 *
 * FAQ 列表的 `:key` 必须是问题文本，不能用 `:idx`：检索结果变化时
 * Vue 会按序号复用节点，折叠项标题会错位。
 */
import { computed, ref } from 'vue'
import { Search } from '@element-plus/icons-vue'
import HelpPanel from './HelpPanel.vue'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import { FAQS } from '@/views/help/helpContent'

const keyword = ref('')
const activeIndex = ref<number | null>(0)

const filtered = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  if (!key) return FAQS
  return FAQS.filter(
    (item) => item.q.toLowerCase().includes(key) || item.a.toLowerCase().includes(key),
  )
})
</script>

<style scoped lang="scss">
.faq-search {
  margin-bottom: 20px;
}

.faq-collapse {
  border: none;

  :deep(.el-collapse-item__header) {
    font-size: var(--tf-text-base);
    font-weight: var(--tf-weight-semibold);
    color: var(--tf-text-primary);
    background: transparent;
    border-bottom-color: var(--tf-border);
    padding: 14px 0;
  }

  :deep(.el-collapse-item__wrap) {
    background: transparent;
    border-bottom-color: var(--tf-border);
  }
}

.faq-answer {
  font-size: var(--tf-text-base);
  color: var(--tf-text-secondary);
  line-height: var(--tf-leading-relaxed);
  padding: 8px 0 16px;
}
</style>
