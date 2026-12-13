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
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 34px;
  cursor: pointer;
  padding: 0 10px 0 4px;
  border-radius: var(--tf-radius-sm);
  border: 1px solid var(--tf-line);
  background: transparent;
  font: inherit;
  color: var(--tf-ink);
  transition: border-color var(--tf-dur-fast) var(--tf-ease),
    background-color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    border-color: var(--tf-line-strong);
    background: var(--tf-paper-sunken);
  }

  &-img {
    width: 24px;
    height: 24px;
    border-radius: var(--tf-radius-xs);
    object-fit: cover;
    border: 1px solid var(--tf-line);
  }
}

.tf-header__username {
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink);
  max-width: 80px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tf-header__auth-btns {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tf-auth-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 34px;
  text-decoration: none;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  padding: 0 14px;
  border-radius: var(--tf-radius-sm);
  transition: background-color var(--tf-dur-fast) var(--tf-ease),
    border-color var(--tf-dur-fast) var(--tf-ease),
    color var(--tf-dur-fast) var(--tf-ease);

  &:active {
    transform: translateY(1px);
  }

  &--login {
    color: var(--tf-ink-2);
    border: 1px solid var(--tf-line);
    background: transparent;

    &:hover {
      background: var(--tf-paper-sunken);
      border-color: var(--tf-line-strong);
      color: var(--tf-ink);
    }
  }

  &--register {
    background: var(--tf-ink);
    color: var(--tf-on-ink);
    border: 1px solid var(--tf-ink);

    &:hover {
      opacity: 0.88;
      color: var(--tf-on-ink);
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
      padding: 8px 10px;
      border: 0;
      border-radius: var(--tf-radius-sm);
      background: transparent;
      font: inherit;
      font-size: var(--tf-text-caption);
      text-align: left;
      color: var(--tf-ink);
      text-decoration: none;
      cursor: pointer;
      transition: background-color var(--tf-dur-fast) var(--tf-ease),
        color var(--tf-dur-fast) var(--tf-ease);

      &:hover {
        background: var(--tf-paper-sunken);
        color: var(--tf-ink);
      }
    }

    .tf-user-menu__logout {
      color: var(--tf-stamp-text);

      &:hover {
        background: var(--tf-stamp-soft);
        color: var(--tf-stamp-text);
      }
    }
  }

  li:last-child {
    border-top: 1px solid var(--tf-line);
    margin-top: 4px;
    padding-top: 4px;
  }
}

@media (max-width: 767px) {
  .tf-header__username {
    display: none;
  }

  .tf-header__auth-btns {
    gap: 6px;
  }

  .tf-auth-btn {
    height: 32px;
    padding: 0 10px;
    font-size: var(--tf-text-micro);
  }

  .tf-header__avatar {
    height: 32px;
    padding: 0 6px 0 4px;
    gap: 4px;

    &-img {
      width: 22px;
      height: 22px;
    }
  }
}
</style>
