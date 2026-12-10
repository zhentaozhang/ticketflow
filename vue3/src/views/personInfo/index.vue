<template>
  <div>
    <!-- 用户信息卡片 -->
    <div class="user-hero-card">
      <div class="user-hero-avatar">
        <img src="@/assets/login/photo.png" alt="" width="60" height="60" />
      </div>
      <div class="user-hero-info">
        <h2 class="user-hero-name">{{ perInfoForm.name || '未设置昵称' }}</h2>
        <p class="user-hero-sub">完善实名与个人资料，购票与电子票入场更便捷</p>
      </div>
    </div>

    <PageCard title="个人信息">
      <template #description>完善更多个人信息，有助于我们为您提供更加个性化的服务</template>

        <!-- 加载态与表单分开：表单直接用空串初始化时，
             接口未返回用户就能开始打字，随后被回填的数据覆盖掉 -->
        <el-skeleton v-if="loading" :rows="5" animated />

        <el-form
          v-else
          ref="perInfoRef"
          :model="perInfoForm"
          :rules="perInfoRules"
          label-width="96px"
          class="perInfo-form"
        >
          <el-form-item label="昵称" prop="name">
            <el-input v-model="perInfoForm.name" placeholder="请输入昵称" maxlength="20" />
          </el-form-item>
          <el-form-item label="真实姓名" prop="relName">
            <el-input v-model="perInfoForm.relName" placeholder="请输入真实姓名" maxlength="30" />
          </el-form-item>
          <el-form-item label="性别" prop="gender">
            <el-radio-group v-model="perInfoForm.gender">
              <el-radio value="1">男</el-radio>
              <el-radio value="2">女</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="身份证号" prop="idNumber">
            <el-input
              v-model="perInfoForm.idNumber"
              placeholder="请输入 18 位身份证号"
              maxlength="18"
            />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="saving" @click.prevent="savePersonInfo">
              保存信息
            </el-button>
          </el-form-item>
        </el-form>
    </PageCard>
  </div>
</template>

<script setup lang="ts">
/**
 * 个人信息
 *
 * 外层结构由 AccountLayout 统一提供，本页不要再自带 Header + .red-line +
 * .section + MenuSideBar，侧栏高亮由路由推导、不要写死 activeIndex="3"。
 *
 * 三处容易写错的地方：
 * 1. `proxy.$refs.perInfoRef.validate` 用 `(proxy as any)` 绕过类型，且
 *    el-form 没有 ref 类型，任何 prop 名改动都要到运行时才发现；
 * 2. 身份证号完全没有格式校验，随便填 3 个字也能保存；
 * 3. 性别用了 `<el-radio value="1">`，只写 value 不写 label，
 *    在 Element Plus 2.9 下等价于没有文本的选项。
 */
import { ref, reactive, onMounted } from 'vue'
import type { FormInstance, FormRules } from 'element-plus/es/components/form/index'
import { getPersonInfoId, updatePersonInfo } from '@/api/personInfo'
import { toast } from '@/utils/toast'
import { useAuth } from '@/composables/useAuth'
import { ID_CARD_PATTERN } from '@/utils/validators'
import { isSuccessResponse } from '@/utils/response'
import PageCard from '@/components/page-card/index.vue'

interface PersonInfoForm {
  name: string
  relName: string
  gender: string
  idNumber: string
  id: string | undefined
}

const { userId } = useAuth()
const perInfoRef = ref<FormInstance>()
const loading = ref(false)
const saving = ref(false)

const perInfoForm = reactive<PersonInfoForm>({
  name: '',
  relName: '',
  gender: '1',
  idNumber: '',
  id: userId.value,
})

const perInfoRules: FormRules<PersonInfoForm> = {
  name: [
    { required: true, message: '请输入昵称', trigger: 'blur' },
    { min: 2, max: 20, message: '昵称长度为 2-20 个字符', trigger: 'blur' },
  ],
  gender: [{ required: true, message: '请选择性别', trigger: 'change' }],
  idNumber: [
    {
      // 身份证可以为空（非必填），但一旦填写就必须是 18 位
      validator: (_rule, value: string, callback) => {
        if (!value) {
          callback()
          return
        }
        if (!ID_CARD_PATTERN.test(value)) {
          callback(new Error('请输入正确的 18 位身份证号'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
}

async function fetchPersonInfo(): Promise<void> {
  loading.value = true
  try {
    const response = await getPersonInfoId({ id: userId.value ?? '' })
    // 后端返回的 id 是「这条用户记录的主键」，与 store 里的登录用户 id 同名，
    // 这里显式改名避免与 useAuth 的 userId 遮蔽
    const { gender, id: recordId, idNumber, name, relName } = response?.data ?? {}
    perInfoForm.name = name ?? ''
    perInfoForm.relName = relName ?? ''
    perInfoForm.gender = gender === undefined || gender === null ? '1' : String(gender)
    perInfoForm.idNumber = idNumber ?? ''
    perInfoForm.id = recordId === undefined || recordId === null ? userId.value : String(recordId)
  } catch {
    // 拉取失败时保留空表单，用户可以手动填写后保存
  } finally {
    loading.value = false
  }
}

async function savePersonInfo(): Promise<void> {
  if (!perInfoRef.value) return
  const valid = await perInfoRef.value.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const response = await updatePersonInfo(perInfoForm)
    if (isSuccessResponse(response)) {
      toast.success('保存成功')
    } else {
      toast.error(response?.message || '保存失败，请稍后重试')
    }
  } catch {
    // 错误提示由请求层统一弹出
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  void fetchPersonInfo()
})
</script>

<style scoped lang="scss">
.user-hero-card {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 20px 24px;
  background: var(--tf-surface);
  border: 1px solid var(--tf-border);
  border-radius: var(--tf-radius-lg);
  margin-bottom: 20px;
  flex-wrap: wrap;

  .user-hero-avatar img {
    width: 56px;
    height: 56px;
    border-radius: var(--tf-radius-full);
    border: 1px solid var(--tf-border);
    display: block;
    object-fit: cover;
  }

  .user-hero-info {
    flex: 1;
    min-width: 0;

    .user-hero-name {
      margin: 0 0 4px;
      font-size: var(--tf-text-xl);
      font-weight: var(--tf-weight-bold);
      color: var(--tf-text-primary);
    }

    .user-hero-sub {
      margin: 0;
      font-size: var(--tf-text-sm);
      color: var(--tf-text-secondary);
    }
  }
}

.perInfo-form {
  max-width: 480px;
  margin-top: 8px;
}

@media (max-width: 767px) {
  .perInfo-form {
    /* 窄屏下 label 与输入框并排会把输入框压到无法使用 */
    :deep(.el-form-item__label) {
      width: auto !important;
      float: none;
      justify-content: flex-start;
    }

    :deep(.el-form-item__content) {
      margin-left: 0 !important;
    }
  }
}
</style>
