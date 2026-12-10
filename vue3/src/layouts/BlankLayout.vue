<template>
  <div class="tf-blank-layout">
    <slot />
  </div>
</template>

<script setup lang="ts">
/**
 * 空白布局：不加 Header / Footer
 *
 * 用于整屏页：登录、注册、404。
 *
 * 这三个页面不能挂 `Header`。也不要靠 Header 内部的
 * `isShowHeader.value = route.path !== '/login'` 这类判断来隐藏：
 * 它只在 setup 执行时算一次，既不响应后续路由变化，也漏掉了 /register ——
 * 注册页会显示完整的搜索框、城市选择、主题切换和登录/注册按钮。
 */
</script>

<style scoped lang="scss">
.tf-blank-layout {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--tf-paper);
}
</style>
