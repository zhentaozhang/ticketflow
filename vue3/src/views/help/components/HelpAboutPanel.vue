<template>
  <HelpPanel title="关于 TicketFlow" desc="TicketFlow 是面向下一代的新型现场娱乐票务与体验平台。">
    <div class="about-grid">
      <div v-for="card in ABOUT_CARDS" :key="card.title" class="about-card">
        <div class="about-card__icon" aria-hidden="true">
          <el-icon :size="32"><component :is="iconOf(card.icon)" /></el-icon>
        </div>
        <h3>{{ card.title }}</h3>
        <p>{{ card.desc }}</p>
      </div>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/** 帮助中心 - 公司介绍。卡片数据在 data/help.ts。 */
import HelpPanel from './HelpPanel.vue'
import { ABOUT_CARDS, type AboutCard } from '@/views/help/helpContent'
import { CircleCheckFilled, Film, Lightning } from '@element-plus/icons-vue'

const ICONS = { theater: Film, bolt: Lightning, safe: CircleCheckFilled } as const

function iconOf(name: AboutCard['icon']) {
  return ICONS[name] ?? Film
}
</script>

<style scoped lang="scss">
.about-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.about-card {
  padding: 24px;
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);
  background: var(--tf-bg);
  text-align: center;

  &__icon {
    display: flex;
    justify-content: center;
    color: var(--tf-primary);
    line-height: 1;
    margin-bottom: 12px;
  }

  h3 {
    margin: 0 0 8px;
    font-size: var(--tf-text-base);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);
  }

  p {
    margin: 0;
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
    line-height: var(--tf-leading-relaxed);
  }
}

@media (max-width: 991px) {
  .about-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
