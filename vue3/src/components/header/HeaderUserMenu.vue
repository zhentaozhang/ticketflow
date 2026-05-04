<template>
  <div class="tf-header__user">
    <template v-if="hasToken">
      <el-popover :width="160" placement="bottom-end" trigger="click" popper-class="tf-user-popover">
        <template #reference>
          <button type="button" class="tf-header__avatar" aria-haspopup="menu">
            <img :src="photo" alt="" class="tf-header__avatar-img" />
            <span class="tf-header__username">{{ displayName }}</span>
            <el-icon :size="12"><CaretBottom /></el-icon>
          </button>
        </template>
        <template #default>
          <ul class="tf-user-menu">
            <li>
              <router-link to="/personInfo/index">
                <el-icon><User /></el-icon>个人信息
              </router-link>
            </li>
            <li>
              <router-link to="/accountSettings/index">
                <el-icon><Setting /></el-icon>账号设置
              </router-link>
            </li>
            <li>
              <router-link to="/orderManagement/index">
                <el-icon><List /></el-icon>订单管理
              </router-link>
            </li>
            <li>
              <button type="button" class="tf-user-menu__logout" @click="loginOut">
                <el-icon><SwitchButton /></el-icon>退出登录
              </button>
            </li>
          </ul>
        </template>
      </el-popover>
    </template>

    <div v-else class="tf-header__auth-btns">
      <router-link to="/login" class="tf-auth-btn tf-auth-btn--login">登录</router-link>
      <router-link to="/register" class="tf-auth-btn tf-auth-btn--register">注册</router-link>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 顶栏右侧用户区（头像下拉 / 登录注册入口）。
 *
 * 登录态直接 computed 自 Pinia，不额外读 Cookie：store 与 Cookie 双写会导致
 * Cookie 过期后 localStorage 里 token 还在，出现「显示已登录但接口 401」的半登录态。
 */
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { toast } from '@/utils/toast'
import { CaretBottom, List, Setting, SwitchButton, User } from '@element-plus/icons-vue'
import photo from '@/assets/login/photo.png'
import { useAuthStore } from '@/store/modules/auth'

const router = useRouter()
const userStore = useAuthStore()

const hasToken = computed<boolean>(() => !!userStore.token)

/** 超长昵称截断，避免顶栏被撑开 */
const displayName = computed<string>(() => {
  const raw = userStore.name || '我的'
  return raw.length > 8 ? `${raw.slice(0, 8)}...` : raw
})

async function loginOut(): Promise<void> {
  await userStore.logOut()
  toast.success('已退出登录')
  // 用 router 跳转代替 location.href：整页刷新会丢失当前筛选、滚动位置
  router.push({ name: 'Home' })
}
</script>

<style scoped lang="scss">
.tf-header__user {
  margin-left: auto;
  flex-shrink: 0;
}

.tf-header__avatar {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  padding: 5px 10px;
  border-radius: var(--tf-radius-full);
  border: 1px solid var(--tf-border);
  background: transparent;
  font: inherit;
  color: inherit;
  transition: border-color var(--tf-duration) var(--tf-ease),
    background-color var(--tf-duration) var(--tf-ease);

  &:hover {
    border-color: var(--tf-primary);
    background: var(--tf-primary-light);
  }

  &:focus-visible {
    outline: 2px solid var(--tf-primary);
    outline-offset: 2px;
  }

  &-img {
    width: 28px;
    height: 28px;
    border-radius: 50%;
    object-fit: cover;
    border: 1px solid var(--tf-border);
  }
}

.tf-header__username {
  font-size: 14px;
  font-weight: 500;
  color: var(--tf-text-primary);
  max-width: 80px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tf-header__auth-btns {
  display: flex;
  align-items: center;
  gap: 10px;
}

.tf-auth-btn {
  text-decoration: none;
  font-size: 14px;
  font-weight: 600;
  padding: 7px 20px;
  border-radius: var(--tf-radius-full);
  transition: all 0.2s;

  &--login {
    color: var(--tf-primary-text);
    border: 1.5px solid var(--tf-primary);
    background: transparent;

    &:hover {
      background: var(--tf-primary-light);
    }
  }

  &--register {
    background: var(--tf-primary-strong);
    color: var(--tf-on-primary);
    border: 1.5px solid var(--tf-primary-strong);

    &:hover {
      background: var(--tf-primary-hover);
      border-color: var(--tf-primary-hover);
    }
  }
}

.tf-user-menu {
  list-style: none;
  margin: 0;
  padding: 0;

  li {
    a,
    button {
      display: flex;
      align-items: center;
      gap: 8px;
      width: 100%;
      padding: 9px 12px;
      border: 0;
      border-radius: var(--tf-radius-sm);
      background: transparent;
      font: inherit;
      font-size: 13px;
      text-align: left;
      color: var(--tf-text-primary);
      text-decoration: none;
      cursor: pointer;
      transition: background-color var(--tf-duration-fast) var(--tf-ease),
        color var(--tf-duration-fast) var(--tf-ease);

      &:hover {
        background: var(--tf-primary-light);
        color: var(--tf-primary-text);
      }
    }
  }

  li:last-child {
    border-top: 1px solid var(--tf-border);
    margin-top: 4px;
    padding-top: 4px;
  }

  &__logout {
    color: var(--tf-danger);

    &:hover {
      background: var(--tf-surface-sunken);
      color: var(--tf-danger);
    }
  }
}

:deep(.tf-user-popover) {
  padding: 6px !important;
}

@media (max-width: 767px) {
  /* 只隐藏昵称；「登录」按钮必须保留 —— 原来连它一起隐藏，
     未登录用户在手机上只能看到「注册」，没有登录入口。 */
  .tf-header__username {
    display: none;
  }
}
</style>
