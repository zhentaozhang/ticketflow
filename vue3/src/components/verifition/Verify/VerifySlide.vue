<template>
  <div ref="rootEl" style="position: relative">
    <div
      v-if="type === '2'"
      class="verify-img-out"
      :style="{ height: `${parseInt(setSize.imgHeight) + vSpace}px` }"
    >
      <div class="verify-img-panel" :style="{ width: setSize.imgWidth, height: setSize.imgHeight }">
        <img
          v-if="backImgBase"
          :src="`data:image/png;base64,${backImgBase}`"
          alt=""
          style="width: 100%; height: 100%; display: block"
        />
        <div
          v-show="showRefresh && !!backImgBase"
          class="verify-refresh"
          role="button"
          tabindex="0"
          aria-label="刷新验证码"
          @click="refresh"
          @keydown.enter.prevent="refresh"
          @keydown.space.prevent="refresh"
        >
          <el-icon><Refresh /></el-icon>
        </div>
        <transition name="tips">
          <span v-if="tipWords" class="verify-tips" :class="passFlag ? 'suc-bg' : 'err-bg'">
            {{ tipWords }}
          </span>
        </transition>
      </div>
    </div>

    <!-- 公共部分 -->
    <div
      class="verify-bar-area"
      :style="{ width: setSize.imgWidth, height: barSize.height, lineHeight: barSize.height }"
    >
      <span class="verify-msg">{{ text }}</span>
      <div
        class="verify-left-bar"
        :style="{
          width: leftBarWidth !== undefined ? leftBarWidth : barSize.height,
          height: barSize.height,
          borderColor: leftBarBorderColor,
          transition: transitionWidth,
        }"
      >
        <span class="verify-msg">{{ finishText }}</span>
        <div
          class="verify-move-block"
          :style="{
            width: barSize.height,
            height: barSize.height,
            backgroundColor: moveBlockBackgroundColor,
            left: moveBlockLeft,
            transition: transitionLeft,
          }"
          @touchstart="start"
          @mousedown="start"
        >
          <el-icon class="verify-icon" :style="{ color: iconColor }">
            <component :is="iconComponent" />
          </el-icon>
          <div
            v-if="type === '2'"
            class="verify-sub-block"
            :style="{
              width: `${Math.floor((parseInt(setSize.imgWidth) * 47) / 310)}px`,
              height: setSize.imgHeight,
              top: `-${parseInt(setSize.imgHeight) + vSpace}px`,
              backgroundSize: `${setSize.imgWidth} ${setSize.imgHeight}`,
            }"
          >
            <img
              v-if="blockBackImgBase"
              :src="`data:image/png;base64,${blockBackImgBase}`"
              alt=""
              style="width: 100%; height: 100%; display: block; -webkit-user-drag: none"
            />
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 滑块验证码。
 *
 * 由 `<script type="text/babel">` + Options API 迁移为 `<script setup lang="ts">`：
 * - 去掉 `getCurrentInstance().proxy.$el`，改为模板 ref；
 * - 去掉 `proxy.$parent.$emit/clickShow`，验证结果改为 `emit('success', token)`；
 * - 图标从 4 张 base64 PNG 改为 Element Plus 图标。
 */
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { Check, Close, Refresh, Right } from '@element-plus/icons-vue'
import { aesEncrypt } from '../utils/ase'
import { resetSize } from '../utils/util'
import { reqCheck, reqGet } from '../api/index'

interface Size {
  width: string
  height: string
}

const props = withDefaults(
  defineProps<{
    captchaType?: string
    type?: string
    /** pop：弹窗内；fixed：页面内固定 */
    mode?: string
    vSpace?: number
    explain?: string
    imgSize?: Size
    blockSize?: Size
    barSize?: Size
  }>(),
  {
    captchaType: 'blockPuzzle',
    type: '2',
    mode: 'fixed',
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

const rootEl = ref<HTMLElement | null>(null)

let secretKey = ref('') // 后端返回的 ASE 加密秘钥
let passFlag = ref(false)
let backImgBase = ref('')
let blockBackImgBase = ref('')
let backToken = ref('')
let startMoveTime = ref(0)
let endMovetime = ref(0)
let tipWords = ref('')
let text = ref('')
let finishText = ref('')
const setSize = reactive({
  imgHeight: '0px',
  imgWidth: '0px',
  barHeight: '0px',
  barWidth: '0px',
})
let moveBlockLeft = ref<string | undefined>(undefined)
let leftBarWidth = ref<string | undefined>(undefined)
let moveBlockBackgroundColor = ref<string | undefined>(undefined)
let leftBarBorderColor = ref('var(--tf-border)')
let iconColor = ref<string | undefined>(undefined)
let iconName = ref<'right' | 'check' | 'close'>('right')
let status = ref(false)
let isEnd = ref(false)
let showRefresh = ref(true)
let transitionLeft = ref('')
let transitionWidth = ref('')
let startLeft = 0

const iconComponent = computed(() => {
  if (iconName.value === 'check') return Check
  if (iconName.value === 'close') return Close
  return Right
})

const barArea = computed(() => rootEl.value?.querySelector<HTMLElement>('.verify-bar-area') ?? null)

function init(): void {
  text.value = props.explain
  getPicture()
  nextTick(() => {
    const { imgHeight, imgWidth, barHeight, barWidth } = resetSize({
      imgSize: props.imgSize,
      barSize: props.barSize,
      el: rootEl.value,
    })
    setSize.imgHeight = imgHeight
    setSize.imgWidth = imgWidth
    setSize.barHeight = barHeight
    setSize.barWidth = barWidth
  })

  addListeners()
}

function handleMove(event: MouseEvent | TouchEvent): void {
  move(event)
}

function handleEnd(): void {
  end()
}

function removeListeners(): void {
  window.removeEventListener('touchmove', handleMove)
  window.removeEventListener('mousemove', handleMove)
  window.removeEventListener('touchend', handleEnd)
  window.removeEventListener('mouseup', handleEnd)
}

function addListeners(): void {
  removeListeners()
  window.addEventListener('touchmove', handleMove)
  window.addEventListener('mousemove', handleMove)
  window.addEventListener('touchend', handleEnd)
  window.addEventListener('mouseup', handleEnd)
}

watch(
  () => props.type,
  () => init(),
)

onMounted(() => {
  init()
  if (rootEl.value) rootEl.value.onselectstart = () => false
})

onUnmounted(() => {
  removeListeners()
})

function pointX(event: MouseEvent | TouchEvent): number {
  if ('touches' in event && event.touches.length) return event.touches[0].pageX
  return (event as MouseEvent).clientX
}

// 鼠标按下
function start(event: MouseEvent | TouchEvent): void {
  const bar = barArea.value
  if (!bar) return

  const x = pointX(event)
  startLeft = Math.floor(x - bar.getBoundingClientRect().left)
  startMoveTime.value = Date.now()
  if (!isEnd.value) {
    text.value = ''
    moveBlockBackgroundColor.value = '#e02b13'
    leftBarBorderColor.value = '#e02b13'
    iconColor.value = '#fff'
    event.stopPropagation()
    status.value = true
  }
}

// 鼠标移动
function move(event: MouseEvent | TouchEvent): void {
  const bar = barArea.value
  if (!status.value || isEnd.value || !bar) return

  const x = pointX(event)
  const barLeft = bar.getBoundingClientRect().left
  let moveBlockLeftValue = x - barLeft // 小方块相对于父元素的 left 值
  const halfBlock = parseInt(props.blockSize.width) / 2

  if (moveBlockLeftValue >= bar.offsetWidth - halfBlock - 2) {
    moveBlockLeftValue = bar.offsetWidth - halfBlock - 2
  }
  if (moveBlockLeftValue <= 0) {
    moveBlockLeftValue = halfBlock
  }

  moveBlockLeft.value = `${moveBlockLeftValue - startLeft}px`
  leftBarWidth.value = `${moveBlockLeftValue - startLeft}px`
}

// 鼠标松开
function end(): void {
  endMovetime.value = Date.now()
  if (!status.value || isEnd.value) return

  let moveLeftDistance = parseInt((moveBlockLeft.value || '').replace('px', ''))
  moveLeftDistance = (moveLeftDistance * 310) / parseInt(setSize.imgWidth)

  const pointJson = JSON.stringify({ x: moveLeftDistance, y: 5.0 })
  const data = {
    captchaType: props.captchaType,
    pointJson: secretKey.value ? aesEncrypt(pointJson, secretKey.value) : pointJson,
    token: backToken.value,
  }

  reqCheck(data).then((res: { repCode?: string; repMsg?: string }) => {
    if (res.repCode == '0000') {
      moveBlockBackgroundColor.value = '#10b981'
      leftBarBorderColor.value = '#10b981'
      iconColor.value = '#fff'
      iconName.value = 'check'
      showRefresh.value = false
      isEnd.value = true
      passFlag.value = true
      tipWords.value = `${((endMovetime.value - startMoveTime.value) / 1000).toFixed(2)}s验证成功`

      const raw = `${backToken.value}---${JSON.stringify({ x: moveLeftDistance, y: 5.0 })}`
      const captchaVerification = secretKey.value ? aesEncrypt(raw, secretKey.value) : raw

      // 留 600ms 给「验证成功」的视觉反馈，再交给父组件关闭弹窗
      window.setTimeout(() => emit('success', captchaVerification), 600)
    } else {
      moveBlockBackgroundColor.value = '#ef4444'
      leftBarBorderColor.value = '#ef4444'
      iconColor.value = '#fff'
      iconName.value = 'close'
      passFlag.value = false
      tipWords.value = '验证失败'
      window.setTimeout(() => {
        refresh()
        tipWords.value = ''
      }, 1000)
    }
  })

  status.value = false
}

function refresh(): void {
  showRefresh.value = true
  finishText.value = ''

  transitionLeft.value = 'left .3s'
  moveBlockLeft.value = '0px'

  leftBarWidth.value = undefined
  transitionWidth.value = 'width .3s'

  leftBarBorderColor.value = 'var(--tf-border)'
  moveBlockBackgroundColor.value = 'var(--tf-surface)'
  iconColor.value = 'var(--tf-text-primary)'
  iconName.value = 'right'
  isEnd.value = false
  passFlag.value = false

  getPicture()
  window.setTimeout(() => {
    transitionWidth.value = ''
    transitionLeft.value = ''
    text.value = props.explain
  }, 300)
}

// 请求背景图片和验证图片
function getPicture(): void {
  reqGet({ captchaType: props.captchaType }).then(
    (res: {
      repCode?: string
      repMsg?: string
      repData?: { originalImageBase64?: string; jigsawImageBase64?: string; token?: string; secretKey?: string }
    }) => {
      if (res.repCode == '0000') {
        backImgBase.value = res.repData?.originalImageBase64 ?? ''
        blockBackImgBase.value = res.repData?.jigsawImageBase64 ?? ''
        backToken.value = res.repData?.token ?? ''
        secretKey.value = res.repData?.secretKey ?? ''
      } else {
        tipWords.value = res.repMsg ?? ''
      }
    },
  )
}

defineExpose({ refresh })
</script>

<style scoped>
.verify-icon {
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  bottom: 0;
  margin: auto;
  font-size: 18px;
  z-index: 9999;
}

.verify-sub-block {
  position: absolute;
  text-align: center;
  z-index: 3;
  overflow: hidden;
}
</style>