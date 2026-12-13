<template>
  <HelpPanel title="联系我们" desc="感谢使用 TicketFlow！欢迎通过 GitHub 与我们联系与交流：">
    <div v-if="SITE.repositoryUrl" class="contact-card">
      <el-icon :size="32" class="contact-icon"><Share /></el-icon>
      <div class="contact-info">
        <div class="contact-title">项目仓库</div>
        <a
          :href="SITE.repositoryUrl"
          target="_blank"
          rel="noopener noreferrer"
          class="contact-url"
        >
          {{ SITE.repositoryUrl }}
        </a>
      </div>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/**
 * 帮助中心 - 联系我们。
 *
 * 地址从写死的字面量改为 config/site 常量：原来同一条 GitHub 链接
 * 在本文件和「加入我们」面板各写一份，改仓库地址要改两处。
 */
import { Share } from '@element-plus/icons-vue'
import HelpPanel from './HelpPanel.vue'
import { SITE } from '@/config/site'
</script>

<style scoped lang="scss">
.contact-card {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 24px 28px;
  background: var(--tf-bg);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);
}

.contact-icon {
  color: var(--tf-primary);
  flex-shrink: 0;
}

.contact-info {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.contact-title {
  font-size: var(--tf-text-md);
  font-weight: var(--tf-weight-bold);
  color: var(--tf-text-primary);
}

.contact-url {
  font-size: var(--tf-text-base);
  color: var(--tf-primary-text);
  text-decoration: none;
  font-weight: var(--tf-weight-semibold);
  word-break: break-all;

  &:hover {
    text-decoration: underline;
  }
}
</style>
