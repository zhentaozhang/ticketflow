<template>
  <div v-if="showBox" :class="mode === 'pop' ? 'mask' : ''">
    <div
      :class="mode === 'pop' ? 'verifybox' : ''"
      :style="{ maxWidth: 'calc(100vw - 24px)' }"
    >
      <div v-if="mode === 'pop'" class="verifybox-top">
        请完成安全验证
        <button type="button" class="verifybox-close" aria-label="关闭验证" @click="closeBox">
          <el-icon><Close /></el-icon>
        </button>
      </div>

      <div class="verifybox-bottom" :style="{ padding: mode === 'pop' ? '15px' : '0' }">
        <!-- 目前只有滑块一种验证码，直接用 VerifySlide，不做动态 <component> 分发 -->
        <VerifySlide
          v-if="componentType"
          ref="slideRef"
          :captcha-type="captchaType"
          :type="verifyType"
          :mode="mode"
          :v-space="vSpace"
          :explain="explain"
          :img-size="imgSize"
          :block-size="blockSize"
          :bar-size="barSize"
          @success="onSuccess"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 验证码弹窗外壳（分发到滑块组件）。
 *
 * 三条约束：
 * - 必须是普通 `<script setup>`，可被 vue-tsc 检查；不要用 `text/babel` + Options API；
 * - 子组件用 `emit('success', token)` 回传验证票据，不要走 $parent 反向调用；
 * - 关闭、刷新按钮用 button + Element Plus 图标，不要塞 base64 图标
 *   （4 张 base64 就会让 register 页 CSS 多出约 48KB）。
 */
import { computed, onBeforeUnmount, onMounted, ref, watchEffect } from 'vue'
import { Close } from '@element-plus/icons-vue'
import VerifySlide from './Verify/VerifySlide.vue'

interface Size {
  width: string
  height: string
}

const props = withDefaults(
  defineProps<{
    captchaType: string
    mode?: 'pop' | 'fixed'
    vSpace?: number
    explain?: string
    imgSize?: Size
    blockSize?: Size
    barSize?: Size
  }>(),
  {
    mode: 'pop',
    vSpace: 5,
    explain: '向右滑动完成验证',
    imgSize: () => ({ width: '310px', height: '155px' }),
    blockSize: () => ({ width: '50px', height: '50px' }),
    barSize: () => ({ width: '310px', height: '40px' }),
  },
)

const emit = defineEmits<{
  /** 验证通过，载荷为后端签发的 captchaVerification */
  (e: 'success', captchaVerification: string): void
}>()

const clickShow = ref(false)
const verifyType = ref('2')
const componentType = ref<'VerifySlide' | undefined>()
const slideRef = ref<InstanceType<typeof VerifySlide> | null>(null)

const showBox = computed(() => (props.mode === 'pop' ? clickShow.value : true))

watchEffect(() => {
  if (props.captchaType === 'blockPuzzle') {
    verifyType.value = '2'
    componentType.value = 'VerifySlide'
  }
})

function show(): void {
  if (props.mode === 'pop') clickShow.value = true
}

function refresh(): void {
  slideRef.value?.refresh()
}

function closeBox(): void {
  clickShow.value = false
  refresh()
}

function onSuccess(captchaVerification: string): void {
  emit('success', captchaVerification)
  closeBox()
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && clickShow.value) closeBox()
}

onMounted(() => window.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

defineExpose({ show, refresh })
</script>

<style>
.verifybox {
  position: relative;
  box-sizing: border-box;
  border-radius: var(--tf-radius-md, 10px);
  border: 1px solid var(--tf-border, #e4e7eb);
  background-color: var(--tf-surface, #fff);
  box-shadow: var(--tf-shadow-lg, 0 12px 24px -4px rgba(15, 23, 42, 0.12));
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
}

.verifybox-top {
  padding: 0 15px;
  height: 50px;
  line-height: 50px;
  text-align: left;
  font-size: 16px;
  color: var(--tf-text-primary, #45494c);
  border-bottom: 1px solid var(--tf-border, #e4e7eb);
  box-sizing: border-box;
}

.verifybox-bottom {
  padding: 15px;
  box-sizing: border-box;
}

.verifybox-close {
  position: absolute;
  top: 13px;
  right: 9px;
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--tf-text-secondary, #64748b);
  cursor: pointer;
}

.verifybox-close:hover {
  color: var(--tf-text-primary, #0f172a);
}

.mask {
  position: fixed;
  inset: 0;
  z-index: var(--tf-z-modal);
  width: 100%;
  height: 100vh;
  background: rgba(0, 0, 0, 0.3);
}

.verify-bar-area {
  position: relative;
  background: var(--tf-surface, #fff);
  text-align: center;
  box-sizing: content-box;
  border: 1px solid var(--tf-border, #ddd);
  border-radius: var(--tf-radius-sm, 6px);
}

.verify-bar-area .verify-move-block {
  position: absolute;
  top: 0;
  left: 0;
  background: var(--tf-surface, #fff);
  cursor: pointer;
  box-sizing: content-box;
  box-shadow: 0 0 2px rgba(0, 0, 0, 0.35);
  border-radius: 2px;
}

.verify-bar-area .verify-move-block:hover {
  background-color: var(--tf-primary-strong, #e02b13);
  color: #fff;
}

.verify-bar-area .verify-left-bar {
  position: absolute;
  top: -1px;
  left: -1px;
  background: var(--tf-success-soft, #f0fff0);
  cursor: pointer;
  box-sizing: content-box;
  border: 1px solid var(--tf-border, #ddd);
}

.verify-img-panel {
  margin: 0;
  box-sizing: content-box;
  border-top: 1px solid var(--tf-border, #ddd);
  border-bottom: 1px solid var(--tf-border, #ddd);
  border-radius: var(--tf-radius-sm, 6px);
  position: relative;
  overflow: hidden;
}

.verify-img-panel .verify-refresh {
  width: 25px;
  height: 25px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 5px;
  cursor: pointer;
  position: absolute;
  top: 0;
  right: 0;
  z-index: 2;
  color: #fff;
}


.verify-msg {
  position: absolute;
  left: 0;
  width: 100%;
  height: 100%;
  line-height: inherit;
  text-align: center;
  color: var(--tf-text-secondary, #606266);
  font-size: var(--tf-text-sm);
  z-index: 3;
}

.verify-tips {
  position: absolute;
  left: 0;
  bottom: 0;
  width: 100%;
  height: 30px;
  line-height: 30px;
  color: #fff;
  z-index: 3;
}

.suc-bg {
  background-color: rgba(16, 185, 129, 0.65);
}

.err-bg {
  background-color: rgba(239, 68, 68, 0.65);
}

.tips-enter,
.tips-leave-to {
  bottom: -30px;
}

.tips-enter-active,
.tips-leave-active {
  transition: bottom var(--tf-duration-slow) var(--tf-ease);
}
</style>