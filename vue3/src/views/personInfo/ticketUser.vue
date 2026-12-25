<template>
  <div>
    <div class="section-header">
      <div class="section-header__left">
        <h2 class="section-title">常用购票人</h2>
        <span class="section-sub">管理您的常用观演人信息，购票时快速选择</span>
      </div>
      <el-button type="primary" :icon="Plus" @click="addTicketUser">
        新增购票人
      </el-button>
    </div>

    <el-skeleton v-if="loading" :rows="3" animated />

    <template v-else>
      <div class="ticket-user-grid" v-if="ticketUserListData.length">
        <div class="user-card" v-for="item in ticketUserListData" :key="item.id">
          <div class="user-card__avatar">
            <el-icon :size="22"><User /></el-icon>
          </div>
          <div class="user-card__info">
            <div class="user-card__name">{{ item.relName }}</div>
            <div class="user-card__id-type">
              <el-tag size="small" round>{{ getIdTypeName(item.idType) }}</el-tag>
            </div>
            <div class="user-card__id-num tf-tabular">{{ maskIdNumber(item.idNumber) }}</div>
          </div>
          <button
            v-if="pendingDeleteId !== item.id"
            type="button"
            class="user-card__del"
            :title="`删除观演人 ${item.relName}`"
            @click="armDelete(item.id)"
          >
            <el-icon><Delete /></el-icon>
          </button>
          <button
            v-else
            type="button"
            class="user-card__del-confirm"
            @click="confirmDelete(item)"
          >
            确认删除
          </button>
        </div>
      </div>

      <div class="empty-state" v-else>
        <TfEmpty
          icon="user"
          title="暂无常用购票人"
          description="添加实名观演人后，下单时可一键快速勾选"
        >
          <template #action>
            <el-button type="primary" :icon="Plus" @click="addTicketUser">新增购票人</el-button>
          </template>
        </TfEmpty>
      </div>
    </template>

    <!-- 新增购票人抽屉：避免表单插在页面底部造成高度跳动 -->
    <el-drawer
      v-model="drawerOpen"
      title="新增常用购票人"
      size="min(420px, 100%)"
      @closed="reset"
    >
      <el-form
        ref="ticketRef"
        :model="formTicket"
        :rules="formTicketRules"
        label-position="top"
        class="ticket-form"
      >
        <el-form-item label="真实姓名" prop="relName">
          <el-input v-model="formTicket.relName" placeholder="请填写真实姓名" maxlength="30" />
        </el-form-item>
        <el-form-item label="证件类型" prop="idType">
          <el-select v-model="formTicket.idType" class="ticket-form__select" placeholder="请选择证件类型">
            <el-option
              v-for="item in idTypeOptions"
              :key="item.value"
              :value="item.value"
              :label="item.name"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="证件号码" prop="idNumber">
          <el-input
            v-model="formTicket.idNumber"
            placeholder="请填写证件号码"
            maxlength="30"
          />
        </el-form-item>
        <div class="drawer-actions">
          <el-button @click="closeTicket">取消</el-button>
          <el-button type="primary" :loading="saving" @click.prevent="saveTicket">保存</el-button>
        </div>
      </el-form>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
/**
 * 常用购票人
 *
 * 外层结构由 AccountLayout 统一提供，本页不要再自带 Header + .red-line +
 * .section + MenuSideBar，侧栏高亮由路由推导、不要写死 activeIndex="4"；
 * `selectTicketUserList()` 放 onMounted，不要写在 setup 顶层。
 *
 * 两处容易写错的地方：
 * 1. 删除没有二次确认 —— 观演人是实名信息，误点一下就没了，
 *    卡片右上角的删除按钮又正好挨着头像；
 * 2. 证件号码没有格式校验，身份证填 3 个字也能存，
 *    下单时才会因为证件不合法被后端拒绝。
 */
import { ref, onMounted, onBeforeUnmount } from 'vue'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { delTicketUserApi, selectTicketUserListApi } from '@/api/accountCenter'
import { saveTicketUser } from '@/api/buyTicketUser'
import type { TicketUserVo } from '@/types/api'
import { getIdTypeName } from '@/utils/idType'
import { maskIdNumber } from '@/utils/mask'
import { useAuth } from '@/composables/useAuth'
import { ID_TYPE } from '@/utils/constants'
import { ID_CARD_PATTERN } from '@/utils/validators'
import { toast } from '@/utils/toast'
import TfEmpty from '@/components/ui/TfEmpty.vue'
import { User, Delete, Plus } from '@element-plus/icons-vue'
import { isSuccessResponse } from '@/utils/response'
import { codeEquals } from '@/utils/code'


interface TicketForm {
  relName?: string
  idType: string
  idNumber?: string
  userId?: string
}

const { userId } = useAuth()
const ticketRef = ref<FormInstance>()
const ticketUserListData = ref<TicketUserVo[]>([])
const drawerOpen = ref(false)
const pendingDeleteId = ref<string | number | null>(null)
let pendingTimer: ReturnType<typeof setTimeout> | null = null
const loading = ref(false)
const saving = ref(false)
const idTypeOptions = ref(ID_TYPE)

const formTicket = ref<TicketForm>({ idType: '1' })

const formTicketRules: FormRules<TicketForm> = {
  relName: [
    { required: true, message: '请输入姓名', trigger: 'blur' },
    { min: 2, max: 30, message: '姓名长度为 2-30 个字符', trigger: 'blur' },
  ],
  idType: [{ required: true, message: '请选择证件类型', trigger: 'change' }],
  idNumber: [
    { required: true, message: '请输入证件号码', trigger: 'blur' },
    {
      validator: (_rule, value: string, callback) => {
        // 只有身份证（1）有确定格式可校验，其他证件类型后端自有规则。
        // 本地下拉给的是字符串 '1'，但 TicketUserVo.idType 从后端来是 Integer，
        // 统一走 codeEquals 归一化，避免以后接入回填时 1 === '1' 恒假。
        if (codeEquals(formTicket.value.idType, 1) && value && !ID_CARD_PATTERN.test(value)) {
          callback(new Error('请输入正确的 18 位身份证号'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
}

/**
 * 观演人列表
 *
 * userId 要传：后端 TicketUserListDto.userId 是 @NotNull，
 * 而 TicketUserService.resolveCurrentUserId 以网关注入的身份为准，
 * 前端传值只作兜底，不构成越权。
 */
async function selectTicketUserList(): Promise<void> {
  loading.value = true
  try {
    const response = await selectTicketUserListApi({ userId: userId.value ?? '' })
    ticketUserListData.value = Array.isArray(response?.data) ? response.data : []
  } catch {
    ticketUserListData.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 删除观演人（Bencho Inline Confirm 思路：点击一次转为“确认删除”，3 秒自动复原）
 */
function armDelete(id: string | number): void {
  pendingDeleteId.value = id
  if (pendingTimer) clearTimeout(pendingTimer)
  pendingTimer = setTimeout(() => {
    pendingDeleteId.value = null
  }, 3000)
}

async function confirmDelete(item: TicketUserVo): Promise<void> {
  pendingDeleteId.value = null
  if (pendingTimer) {
    clearTimeout(pendingTimer)
    pendingTimer = null
  }
  try {
    await delTicketUserApi({ id: item.id })
    toast.success('删除成功')
    await selectTicketUserList()
  } catch {
    // 错误提示由请求层统一弹出
  }
}

function addTicketUser(): void {
  reset()
  drawerOpen.value = true
}

async function saveTicket(): Promise<void> {
  if (!ticketRef.value) return
  const valid = await ticketRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const payload: TicketForm = { ...formTicket.value, userId: userId.value }
    const response = await saveTicketUser(payload)
    if (isSuccessResponse(response)) {
      toast.success('保存成功')
      drawerOpen.value = false
      reset()
      await selectTicketUserList()
    } else {
      toast.error(response?.message || '保存失败，请稍后重试')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}

function closeTicket(): void {
  drawerOpen.value = false
  reset()
}

function reset(): void {
  formTicket.value = { idType: '1' }
  ticketRef.value?.clearValidate()
}

onMounted(() => {
  void selectTicketUserList()
})

onBeforeUnmount(() => {
  if (pendingTimer) clearTimeout(pendingTimer)
})
</script>

<style scoped lang="scss">
.section-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 24px;
  flex-wrap: wrap;

  &__left {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .section-title {
    margin: 0;
    font-size: var(--tf-text-xl);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);
  }

  .section-sub {
    font-size: var(--tf-text-sm);
    color: var(--tf-text-secondary);
  }
}

/* 窄屏：标题与按钮竖排。不要用 flex-wrap: wrap，按钮会被挤到第二行左侧、
   与标题左对齐，看起来像没排好；竖排后按钮铺满一行，触控目标也更大。 */
@media (max-width: 767px) {
  .section-header {
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
    margin-bottom: 16px;

    .el-button {
      width: 100%;
    }
  }
}

.ticket-user-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 16px;
  margin-bottom: 24px;
}

.user-card {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 20px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  box-shadow: var(--tf-shadow-sm);
  position: relative;
  transition: box-shadow var(--tf-duration) var(--tf-ease),
    border-color var(--tf-duration) var(--tf-ease);

  &:hover {
    box-shadow: var(--tf-shadow-md);
    border-color: var(--tf-border-strong);
  }

  &__avatar {
    width: 44px;
    height: 44px;
    border-radius: var(--tf-radius-full);
    background: var(--tf-primary-light);
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--tf-primary);
    flex-shrink: 0;
  }

  &__info {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 6px;
    /* 给右上角删除按钮留出空间，否则长姓名会被按钮压住 */
    padding-right: 28px;
  }

  &__name {
    font-size: var(--tf-text-md);
    font-weight: var(--tf-weight-bold);
    color: var(--tf-text-primary);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  &__id-num {
    font-size: var(--tf-text-xs);
    color: var(--tf-text-muted);
    font-family: var(--tf-font-mono);
    letter-spacing: 0.5px;
  }

  &__del {
    position: absolute;
    top: 12px;
    right: 12px;
    background: transparent;
    border: none;
    color: var(--tf-text-muted);
    cursor: pointer;
    padding: 4px;
    border-radius: var(--tf-radius-sm);
    display: flex;
    align-items: center;
    transition: color var(--tf-duration-fast) var(--tf-ease),
      background-color var(--tf-duration-fast) var(--tf-ease);
    /* 触屏下 24px 的可点区域太小，撑到 32px */
    min-width: 32px;
    min-height: 32px;
    justify-content: center;

    &:hover {
      color: var(--tf-danger);
      background: var(--tf-danger-soft);
    }
  }

  &__del-confirm {
    position: absolute;
    top: 12px;
    right: 12px;
    padding: 4px 10px;
    border-radius: var(--tf-radius-sm);
    border: 1px solid var(--tf-danger);
    background: var(--tf-danger);
    color: var(--tf-on-primary);
    font-family: inherit;
    font-size: var(--tf-text-xs);
    font-weight: var(--tf-weight-semibold);
    cursor: pointer;
    transition: opacity var(--tf-duration-fast) var(--tf-ease),
      transform var(--tf-duration-fast) var(--tf-ease);

    &:active {
      transform: scale(0.96);
    }
  }
}

.empty-state {
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
}

.ticket-form {
  display: flex;
  flex-direction: column;
  gap: 4px;

  &__select {
    width: 100%;
  }
}

.drawer-actions {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 16px;
}
</style>
