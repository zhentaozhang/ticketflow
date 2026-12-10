<template>
  <HelpPanel :title="doc.title">
    <div class="legal-doc">
      <p><strong>{{ doc.meta }}</strong></p>
      <p>{{ doc.intro }}</p>
      <template v-for="section in doc.sections" :key="section.heading">
        <h3>{{ section.heading }}</h3>
        <p>{{ section.body }}</p>
      </template>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/**
 * 帮助中心 - 用户协议 / 隐私政策（同一套排版，按 key 取内容）。
 *
 * 协议段落放在 data/help 的 LEGAL_DOCS 里，不要在模板里平铺 v-if 逐条写死。
 */
import { computed } from 'vue'
import HelpPanel from './HelpPanel.vue'
import { LEGAL_DOCS, type LegalDoc } from '@/views/help/helpContent'

interface Props {
  /** 'user-agreement' | 'privacy-policy' */
  docKey: string
}

const props = defineProps<Props>()

const EMPTY_DOC: LegalDoc = { key: '', title: '条款', meta: '', intro: '', sections: [] }

const doc = computed(
  () => LEGAL_DOCS.find((item) => item.key === props.docKey) ?? EMPTY_DOC,
)
</script>

<style scoped lang="scss">
.legal-doc {
  max-width: 72ch;
  font-size: var(--tf-text-base);
  color: var(--tf-text-secondary);
  line-height: var(--tf-leading-relaxed);

  h3 {
    font-size: var(--tf-text-md);
    font-weight: var(--tf-weight-semibold);
    color: var(--tf-text-primary);
    margin: 20px 0 10px;
  }

  p {
    margin: 0 0 8px;
    white-space: pre-line;
  }
}
</style>
