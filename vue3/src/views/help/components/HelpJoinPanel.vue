<template>
  <HelpPanel title="加入我们">
    <div class="join-banner">
      <h3>
        <el-icon aria-hidden="true"><Connection /></el-icon>
        寻找志同道合的朋友
      </h3>
      <p>
        我们热爱探讨优秀的软件架构与高品质的前端交互体验。如果您对 TicketFlow
        项目感兴趣，欢迎共同探讨、提交 Issue 或提交 Pull Request，一起把项目打造得更完善！
      </p>
    </div>

    <div v-if="SITE.repositoryUrl" class="join-actions">
      <el-button type="primary" size="large" @click="openRepository">访问 GitHub 参与交流</el-button>
    </div>
  </HelpPanel>
</template>

<script setup lang="ts">
/**
 * 帮助中心 - 加入我们。
 *
 * 用按钮直接触发 window.open，不要写 `<a href="..."><el-button>…</el-button></a>`：
 * 按钮嵌套在链接里，键盘 Tab 会得到两个可聚焦目标，
 * 且 el-button 自己的点击处理与外层 a 的默认行为会互相干扰。
 */
import HelpPanel from './HelpPanel.vue'
import { Connection } from '@element-plus/icons-vue'
import { SITE } from '@/config/site'

function openRepository(): void {
  window.open(SITE.repositoryUrl, '_blank', 'noopener,noreferrer')
}
</script>

<style scoped lang="scss">
.join-banner {
  padding: 28px;
  background: var(--tf-bg);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-md);

  h3 {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 0 0 12px;
    font-size: var(--tf-text-lg);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);

    .el-icon {
      color: var(--tf-primary);
    }
  }

  p {
    margin: 0;
    font-size: var(--tf-text-base);
    color: var(--tf-text-secondary);
    line-height: var(--tf-leading-relaxed);
  }
}

.join-actions {
  margin-top: 24px;
}
</style>
