<template>
  <div class="auth-showcase">
    <div class="auth-showcase__top">
      <router-link to="/index" class="back-home-btn">
        <span aria-hidden="true">←</span>
        <span>返回首页</span>
      </router-link>
      <span class="tf-label">{{ SITE.name }} · BOX OFFICE</span>
    </div>

    <div class="auth-showcase__content">
      <h1 class="showcase-title tf-display">{{ title }}</h1>
      <p class="showcase-subtitle">{{ subtitle }}</p>

      <TfTicketStub eyebrow="ADMIT ONE · MEMBER PASS" code="TF-MEMBER-2026" class="auth-stub">
        <div class="auth-stub__headline tf-display">现场直达 · 电子票夹</div>
        <p class="auth-stub__meta">实时选座 · 官方直连出票 · 订单进度实时同步</p>
        <template #footer>
          <div class="auth-stub__foot tf-mono">
            <span>TICKETFLOW</span>
            <span>EST. 2026</span>
          </div>
        </template>
      </TfTicketStub>
    </div>

    <div class="auth-showcase__foot tf-mono">
      © {{ SITE.copyrightYear }} {{ SITE.name }}
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 登录 / 注册页左侧品牌展示面板
 *
 * login.vue 与 register.vue 共用这一份结构与 SCSS，两页只有标题、副标题、
 * 三条卖点文案不同；改样式改一处两页同步。
 *
 * 面板固定使用深色渐变（#0F172A → #1E1B4B → #312E81），两种主题下都保持深，
 * 因此这里的颜色刻意不接主题令牌。
 */
import TfTicketStub from '@/components/ui/TfTicketStub.vue'
import { SITE } from '@/config/site'

export interface ShowcaseFeature {
  icon: 'bolt' | 'ticket' | 'lock' | 'gift'
  title: string
  desc: string
}

interface Props {
  title: string
  subtitle: string
  features: ShowcaseFeature[]
}

defineProps<Props>()
</script>

<style scoped lang="scss">
.auth-showcase {
  min-width: 0;
  background: var(--tf-paper);
  padding: 40px 56px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  color: var(--tf-ink);
}

.auth-showcase__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.back-home-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  text-decoration: none;
  transition: color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    color: var(--tf-ink);
  }
}

.auth-showcase__content {
  max-width: 480px;
  margin: auto 0;
  padding: 40px 0;
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.showcase-title {
  font-size: clamp(34px, 3.6vw, 48px);
  font-weight: 600;
  line-height: 1.15;
  letter-spacing: -0.025em;
  color: var(--tf-ink);
  margin: 0;
}

.showcase-subtitle {
  font-size: var(--tf-text-lead);
  color: var(--tf-ink-2);
  margin: 0 0 12px;
  line-height: 1.65;
}

.auth-stub {
  max-width: 380px;

  &__headline {
    font-size: 20px;
    font-weight: 600;
    color: var(--tf-ink);
    margin-bottom: 6px;
  }

  &__meta {
    margin: 0;
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-3);
  }

  &__foot {
    display: flex;
    justify-content: space-between;
    font-size: var(--tf-text-label);
    letter-spacing: 0.1em;
    color: var(--tf-ink-3);
  }
}

.auth-showcase__foot {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
}

@media (max-width: 991px) {
  .auth-showcase {
    display: none;
  }
}
</style>
