<template>
  <div class="auth-showcase">
    <router-link to="/index" class="back-home-btn">
      <el-icon><ArrowLeft /></el-icon>
      <span>返回首页</span>
    </router-link>
    <div class="auth-showcase__overlay"></div>
    <div class="auth-showcase__content">
      <div class="brand-badge">
        <span class="dot"></span> {{ SITE.name }} 官方票务平台
      </div>
      <h1 class="showcase-title">{{ title }}</h1>
      <p class="showcase-subtitle">{{ subtitle }}</p>

      <div class="feature-pills">
        <div v-for="feature in features" :key="feature.title" class="feature-pill">
          <span class="icon" aria-hidden="true">
            <el-icon :size="18"><component :is="iconOf(feature.icon)" /></el-icon>
          </span>
          <div class="txt">
            <strong>{{ feature.title }}</strong>
            <span>{{ feature.desc }}</span>
          </div>
        </div>
      </div>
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
import { ArrowLeft, Lightning, Lock, Present, Ticket } from '@element-plus/icons-vue'
import { SITE } from '@/config/site'

export interface ShowcaseFeature {
  /** 图标名：bolt / ticket / lock / gift，避免在文案里塞 emoji */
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

const ICONS = { bolt: Lightning, ticket: Ticket, lock: Lock, gift: Present } as const

function iconOf(name: ShowcaseFeature['icon']) {
  return ICONS[name] ?? Ticket
}
</script>

<style scoped lang="scss">
.auth-showcase {
  flex: 1;
  min-width: 0;
  background: linear-gradient(135deg, #0f172a 0%, #1e1b4b 50%, #312e81 100%);
  position: relative;
  padding: 48px 40px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  color: #fff;
  overflow: hidden;

  &__overlay {
    position: absolute;
    top: -50%;
    left: -50%;
    width: 200%;
    height: 200%;
    background: radial-gradient(circle, rgba(var(--brand-color-rgb), 0.18) 0%, transparent 60%);
    pointer-events: none;
  }

  &__content {
    position: relative;
    z-index: 10;
    display: flex;
    flex-direction: column;
    gap: 20px;
  }
}

.back-home-btn {
  position: absolute;
  top: 24px;
  left: 24px;
  z-index: 20;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 14px;
  background: rgba(255, 255, 255, 0.12);
  backdrop-filter: blur(12px);
  -webkit-backdrop-filter: blur(12px);
  border: 1px solid rgba(255, 255, 255, 0.2);
  border-radius: var(--tf-radius-full);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  text-decoration: none;
  transition: all 0.25s;

  &:hover {
    background: rgba(255, 255, 255, 0.25);
    border-color: rgba(255, 255, 255, 0.4);
    transform: translateX(-3px);
    box-shadow: 0 4px 12px rgba(0, 0, 0, 0.15);
  }
}

.brand-badge {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 14px;
  background: rgba(255, 255, 255, 0.1);
  backdrop-filter: blur(12px);
  border-radius: var(--tf-radius-full);
  font-size: 13px;
  width: fit-content;
  color: #e2e8f0;

  .dot {
    width: 8px;
    height: 8px;
    background: var(--tf-primary);
    border-radius: 50%;
    box-shadow: 0 0 8px var(--tf-primary);
  }
}

.showcase-title {
  font-size: 32px;
  font-weight: 800;
  margin: 0;
  letter-spacing: 1px;
  background: linear-gradient(135deg, #ffffff 0%, #cbd5e1 100%);
  -webkit-background-clip: text;
  background-clip: text;
  -webkit-text-fill-color: transparent;
}

.showcase-subtitle {
  font-size: 14px;
  color: #cbd5e1;
  margin: 0;
  line-height: 1.6;
}

.feature-pills {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.feature-pill {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 16px;
  background: rgba(255, 255, 255, 0.06);
  backdrop-filter: blur(10px);
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: var(--tf-radius-md);

  .icon {
    width: 36px;
    height: 36px;
    border-radius: var(--tf-radius-control);
    background: rgba(255, 255, 255, 0.1);
    color: #ffffff;
    display: flex;
    align-items: center;
    justify-content: center;
    flex-shrink: 0;
  }

  .txt {
    display: flex;
    flex-direction: column;
    gap: 2px;

    strong {
      font-size: 14px;
      color: #f8fafc;
    }

    span {
      font-size: 12px;
      color: #cbd5e1;
    }
  }
}

@media (max-width: 991px) {
  .auth-showcase {
    display: none;
  }
}
</style>
