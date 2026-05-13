<template>
  <DefaultLayout>
    <div class="tf-account-layout__inner">
      <MenuSideBar class="tf-account-layout__sidebar" />
      <div class="tf-account-layout__content">
        <slot />
      </div>
    </div>
  </DefaultLayout>
</template>

<script setup lang="ts">
/**
 * 账户中心布局：默认布局 + 左侧导航
 *
 * 账户页不要在各自页面里重复写「Header + .red-line + .section + MenuSideBar」，
 * 需要注意：
 * - MenuSideBar 的高亮必须由路由自动推导（见 menuSidebar），不要靠父组件传
 *   字面量 `activeIndex`：漏传或写错就静默不高亮（el-menu 未开 router 模式）；
 * - section 宽度只在这里定义一处，各页写死不同宽度会导致切页面时内容区左右跳动；
 * - 子页面（改密/邮箱/手机/实名）也必须套在本布局下，否则左侧导航整块消失，
 *   用户只能靠浏览器返回。
 */
import DefaultLayout from './DefaultLayout.vue'
import MenuSideBar from '@/components/menuSidebar/index.vue'
</script>

<style scoped lang="scss">
.tf-account-layout {
  &__inner {
    width: min(1200px, 100% - 48px);
    margin: 24px auto 0;
    display: flex;
    gap: 20px;
    align-items: flex-start;
  }

  &__sidebar {
    flex-shrink: 0;
  }

  &__content {
    flex: 1;
    /* min-width: 0 让宽内容在 flex 子项里正常收缩，
       否则会把容器撑破、给整个页面顶出横向滚动条 */
    min-width: 0;
    padding-bottom: 24px;
  }
}

/* 窄屏：侧边栏移到上方，避免 220px 固定宽加 1100px 内容在 1024 屏上溢出 */
@media (max-width: 991px) {
  .tf-account-layout {
    &__inner {
      width: calc(100% - 32px);
      flex-direction: column;
      /*
       * 竖排后必须 stretch。
       * 基样式是 align-items: flex-start，竖排时它作用于交叉轴（水平方向），
       * 子项会缩到内容宽度：768px 视口下订单列表只剩 ~470px，
       * 右边空出一大片，看起来像布局没铺满。
       */
      align-items: stretch;
      gap: 16px;
    }

    &__sidebar {
      width: 100%;
    }
  }
}
</style>
