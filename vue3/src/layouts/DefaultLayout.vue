<template>
  <div class="tf-layout">
    <Header />
    <main class="tf-layout__main">
      <slot />
    </main>
    <Footer />

    <!-- 返回顶部放在布局层：登录/注册这类整屏页不走该布局，
         不必为它们挂一个永远用不上的全局滚动监听。 -->
    <transition name="dock-fade">
      <div v-if="showDock" class="global-dock">
        <button type="button" class="dock-btn" title="返回顶部" @click="scrollToTop">
          <el-icon :size="18"><ArrowUp /></el-icon>
        </button>
      </div>
    </transition>
  </div>
</template>

<script setup lang="ts">
/**
 * 默认布局：Header + 内容区 + Footer
 *
 * Header / Footer 与 `min-height: 100vh` 的纵向 flex 容器都由这里统一提供，
 * 视图里不要再各 import 一次并手写在模板里 ——
 * 结果是新增页面漏写、`/register` 忘记隐藏导航、Footer 位置随页面高度飘。
 * 页面只负责自己的内容区。
 *
 * 布局由路由 meta.layout 选择（见 App.vue），URL 完全不变。
 */
import { ref, onMounted, onUnmounted } from 'vue'
import { ArrowUp } from '@element-plus/icons-vue'
import Header from '@/components/header/index.vue'
import Footer from '@/components/footer/index.vue'

const showDock = ref(false)

function handleScroll(): void {
  showDock.value = window.scrollY > 300
}

function scrollToTop(): void {
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

onMounted(() => {
  window.addEventListener('scroll', handleScroll, { passive: true })
})

onUnmounted(() => {
  window.removeEventListener('scroll', handleScroll)
})
</script>

<style scoped lang="scss">
.tf-layout {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--tf-paper);

  &__main {
    flex: 1;
    min-height: 0;
  }
}

.global-dock {
  position: fixed;
  right: 24px;
  bottom: 36px;
  z-index: var(--tf-z-dock);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.dock-btn {
  width: 40px;
  height: 40px;
  border-radius: var(--tf-radius-sm);
  border: 1px solid var(--tf-line-strong);
  background: var(--tf-paper-raised);
  color: var(--tf-ink);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--tf-shadow-1);
  transition: background-color var(--tf-dur-base) var(--tf-ease),
    color var(--tf-dur-base) var(--tf-ease),
    border-color var(--tf-dur-base) var(--tf-ease),
    transform var(--tf-dur-base) var(--tf-ease);

  &:hover {
    background: var(--tf-ink);
    color: var(--tf-on-ink);
    border-color: var(--tf-ink);
    transform: translateY(-2px);
  }

  &:active {
    transform: translateY(0);
  }
}

.dock-fade-enter-active,
.dock-fade-leave-active {
  transition: opacity var(--tf-dur-slow) var(--tf-ease),
    transform var(--tf-dur-slow) var(--tf-ease);
}
.dock-fade-enter-from,
.dock-fade-leave-to {
  opacity: 0;
  transform: translateY(12px);
}
</style>
