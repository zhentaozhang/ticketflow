<template>
  <footer class="tf-footer">
    <div class="tf-footer__inner">
      <div class="tf-footer__main">
        <div class="tf-footer__brand">
          <div class="tf-footer__logo-wrap">
            <TfLogo :height="34" />
          </div>
          <p class="tf-footer__slogan">{{ SITE.slogan }}</p>
        </div>
        <!--
          链接从 HELP_MENU_GROUPS 派生，不手拼 `/help/xxx` 路径：
          帮助中心一改分区就要回来同步，漏改就是死链。
          跳子路由 name，路径拼错在构建期就会被 vue-router 报出来。
        -->
        <div class="tf-footer__links">
          <div v-for="group in MENU_GROUPS" :key="group.title" class="link-group">
            <div class="link-group__title">{{ group.title }}</div>
            <router-link v-for="item in group.items" :key="item.key" :to="{ name: item.routeName }">
              {{ item.label }}
            </router-link>
          </div>
        </div>
      </div>
      <div class="tf-footer__bottom">
        <p>© {{ SITE.copyrightYear }} {{ SITE.name }}. All Rights Reserved.</p>
        <!-- 备案号未配置时不渲染整行，避免线上出现占位数字 -->
        <p v-if="SITE.icp">{{ SITE.icp }}</p>
      </div>
    </div>
  </footer>
</template>

<script setup lang="ts">
/**
 * 页脚
 *
 * 备案号从 config/site 读取，未配置就不渲染该项 —— 不要把占位号写死在模板里，
 * 一串看起来像真实备案号、实际不存在的数字会被直接展示给所有访客。
 */
import { SITE } from '@/config/site'
import { getHelpMenuGroups } from '@/config/help'
import TfLogo from '@/components/brand/TfLogo.vue'

/**
 * 页脚三组链接
 *
 * 与帮助中心侧栏共用同一份分区定义（config/help.ts），只是这里只保留
 * 路由名与文案，不需要图标。
 */
const MENU_GROUPS = getHelpMenuGroups()

</script>

<style scoped lang="scss">
.tf-footer {
  background: var(--tf-paper);
  border-top: 1px solid var(--tf-line-strong);
  padding: 56px 0 32px;
  margin-top: 80px;

  &__inner {
    max-width: var(--tf-max-width);
    margin: 0 auto;
    padding: 0 var(--tf-grid-margin);
  }

  &__main {
    display: flex;
    justify-content: space-between;
    gap: 48px;
    margin-bottom: 48px;
  }

  &__brand {
    max-width: 300px;
  }

  &__logo-wrap {
    margin-bottom: 14px;
  }

  &__slogan {
    font-size: var(--tf-text-caption);
    color: var(--tf-ink-3);
    line-height: 1.7;
  }

  &__links {
    display: flex;
    gap: 72px;

    .link-group {
      display: flex;
      flex-direction: column;
      gap: 10px;

      &__title {
        font-size: var(--tf-text-label);
        font-weight: 600;
        letter-spacing: 0.12em;
        text-transform: uppercase;
        color: var(--tf-ink-3);
        margin-bottom: 6px;
      }

      a {
        font-size: var(--tf-text-caption);
        color: var(--tf-ink-2);
        transition: color var(--tf-dur-fast) var(--tf-ease);
        text-decoration: none;

        &:hover {
          color: var(--tf-ink);
          text-decoration: underline;
          text-underline-offset: 4px;
        }
      }
    }
  }

  &__bottom {
    padding-top: 24px;
    border-top: 1px solid var(--tf-line);
    display: flex;
    justify-content: space-between;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    font-family: var(--tf-font-mono);
    font-size: var(--tf-text-micro);
    color: var(--tf-ink-3);
  }
}

@media (max-width: 991px) {
  .tf-footer {
    padding: 40px 0 24px;
    margin-top: 56px;

    &__inner {
      padding: 0 16px;
    }

    &__main {
      flex-direction: column;
      gap: 32px;
      margin-bottom: 32px;
    }

    &__brand {
      max-width: none;
    }

    &__links {
      display: grid;
      grid-template-columns: repeat(3, minmax(0, 1fr));
      gap: 24px;
    }
  }
}

@media (max-width: 767px) {
  .tf-footer {
    &__links {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    &__bottom {
      flex-direction: column;
      align-items: flex-start;
    }
  }
}
</style>
