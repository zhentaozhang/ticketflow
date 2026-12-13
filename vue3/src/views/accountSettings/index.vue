<template>
  <PageCard title="账号设置">
    <div class="settings-list">
        <div class="setting-item" v-for="item in accountLists" :key="item.nameInfo">
          <div class="setting-item__main">
            <div class="setting-item__name">
              <el-icon v-if="item.nameInfoStyle === 'name-info-yes'" class="icon-success">
                <CircleCheckFilled />
              </el-icon>
              <el-icon v-else class="icon-warning"><WarningFilled /></el-icon>
              {{ item.nameInfo }}
            </div>
            <div class="setting-item__desc">{{ item.detailInfo }}</div>
          </div>
          <div class="setting-item__action">
            <template v-if="!IS_EXPERIENCE_ACCOUNT">
              <router-link :to="item.path">
                <el-button
                  :type="item.nameInfoStyle === 'name-info-yes' ? 'default' : 'primary'"
                  plain
                  size="small"
                >
                  {{ item.explainInfo }}
                </el-button>
              </router-link>
            </template>
            <el-tag v-else type="info" size="small">体验不支持</el-tag>
          </div>
        </div>
    </div>
  </PageCard>
</template>

<script setup lang="ts">
/**
 * 账号设置总览
 *
 * 外层结构（Header + .red-line + .section + MenuSideBar）由 AccountLayout 统一提供，
 * 本页只放内容卡片。侧栏高亮由路由自动推导，不要写死 activeIndex="2"；
 * 4 个子页（改密/邮箱/手机/实名）也必须套在 AccountLayout 下，
 * 否则点进去导航整块消失。
 *
 * loading 期间不渲染骨架，只保留原有占位：本页只有 4 行静态项，
 * 骨架闪一下比直接出来更跳，接口失败时 accountLists 为空列表（不报错）。
 */
import { ref, onMounted } from 'vue'
import { useAuth } from '@/composables/useAuth'
import { getPersonInfoId } from '@/api/personInfo'
import { codeIsOn } from '@/utils/code'
import { CircleCheckFilled, WarningFilled } from '@element-plus/icons-vue'
import { IS_EXPERIENCE_ACCOUNT } from '@/config/flags'
import PageCard from '@/components/page-card/index.vue'

interface AccountItem {
  nameInfo: string
  detailInfo: string
  explainInfo: string
  path: string
  nameInfoStyle: string
}

const { userId } = useAuth()

/**
 * 子页路径一律写绝对路径。
 *
 * 不要用 './editPassword' 这类相对路径：<router-link> 会按当前路由解析，
 * 一旦本页将来被挂到更深的层级（或通过别名访问），相对路径就会指到别处。
 */
const accountLists = ref<AccountItem[]>([
  {
    nameInfo: '登录密码',
    detailInfo: '建议定期更换密码，避免使用与其他网站相同的密码',
    explainInfo: '修改',
    path: '/accountSettings/editPassword',
    nameInfoStyle: 'name-info-yes',
  },
  {
    nameInfo: '邮箱验证',
    detailInfo: '验证邮箱可帮助您快速找回密码，并可接收订单、演出通知、促销活动等提醒',
    explainInfo: '立即绑定',
    path: '/accountSettings/email',
    nameInfoStyle: 'name-info-yes',
  },
  {
    nameInfo: '手机验证',
    detailInfo: '尚未验证手机号',
    explainInfo: '更换',
    path: '/accountSettings/mobile',
    nameInfoStyle: 'name-info-yes',
  },
  {
    nameInfo: '实名认证',
    detailInfo: '认证您的实名信息，提高安全等级',
    explainInfo: '立即验证',
    path: '/accountSettings/authentication',
    nameInfoStyle: 'name-info-yes',
  },
])

/**
 * 拉取账号状态
 *
 * 请求统一放在 onMounted 里，不要直接写在 setup 顶层 ——
 * 后者等价于「组件实例创建时立刻发请求」，语义上属于渲染期副作用，
 * 在 SSR / 测试环境里会踩到。
 */
async function getIsValid(): Promise<void> {
  try {
    const response = await getPersonInfoId({ id: userId.value ?? '' })
    const { relAuthenticationStatus, emailStatus, mobile } = response?.data ?? {}
    const phoneItem = accountLists.value.find((item) => item.nameInfo === '手机验证')
    if (phoneItem) {
      phoneItem.detailInfo = mobile ? `您验证的手机：${mobile}` : '尚未验证手机号'
      phoneItem.nameInfoStyle = mobile ? 'name-info-yes' : 'name-info-no'
      phoneItem.explainInfo = mobile ? '更换' : '立即绑定'
    }
    // UserVo.emailStatus / relAuthenticationStatus 都是 Integer（1已验证 0未验证），
    // 不要写 `=== '0'`：0 === '0' 为 false，未验证的用户反而显示成已认证（绿勾）。
    accountLists.value.forEach((item) => {
      if (item.nameInfo === '邮箱验证') {
        const bound = codeIsOn(emailStatus)
        item.nameInfoStyle = bound ? 'name-info-yes' : 'name-info-no'
        item.explainInfo = bound ? '更换' : '立即绑定'
      } else if (item.nameInfo === '实名认证') {
        const verified = codeIsOn(relAuthenticationStatus)
        item.nameInfoStyle = verified ? 'name-info-yes' : 'name-info-no'
        item.explainInfo = verified ? '已认证' : '立即验证'
      }
    })
  } catch {
    // 状态拉取失败时列表已经渲染（保持未验证态），不打断用户操作
  }
}

onMounted(() => {
  void getIsValid()
})
</script>

<style scoped lang="scss">
.settings-list {
  display: flex;
  flex-direction: column;
}

.setting-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 24px 0;
  border-bottom: 1px solid var(--tf-border);

  &:last-child {
    border-bottom: none;
  }

  &__main {
    display: flex;
    flex-direction: column;
    gap: 8px;
    /* 允许文字列收缩并换行：窄屏下描述文案比按钮长，不加会在 991px 以下撑破卡片 */
    min-width: 0;
  }

  &__name {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: var(--tf-text-md);
    font-weight: var(--tf-weight-semibold);
    color: var(--tf-text-primary);

    .icon-success {
      color: var(--tf-success);
      font-size: var(--tf-text-lg);
    }

    .icon-warning {
      color: var(--tf-warning);
      font-size: var(--tf-text-lg);
    }
  }

  &__desc {
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
    padding-left: 26px; /* 与图标后的文字对齐 */
  }

  &__action {
    flex-shrink: 0;
    margin-left: 20px;
  }
}

@media (max-width: 767px) {
  .setting-item {
    align-items: flex-start;
    gap: 12px;

    &__action {
      margin-left: 0;
    }
  }
}
</style>
