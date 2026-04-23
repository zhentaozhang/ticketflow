<template>
  <span class="tf-logo" :style="{ height: `${height}px` }">
    <svg
      xmlns="http://www.w3.org/2000/svg"
      viewBox="0 0 164 40"
      fill="none"
      class="tf-logo__svg"
      role="img"
      aria-label="TicketFlow"
    >
      <rect x="2" y="4" width="32" height="32" rx="9" fill="var(--tf-primary-strong)" />
      <path
        d="M10.5 14.5C10.5 13.6716 11.1716 13 12 13H24C24.8284 13 25.5 13.6716 25.5 14.5V17.2C24.4 17.5 23.6 18.5 23.6 19.7C23.6 20.9 24.4 21.9 25.5 22.2V25C25.5 25.8284 24.8284 26.5 24 26.5H12C11.1716 26.5 10.5 25.8284 10.5 25V22.2C11.6 21.9 12.4 20.9 12.4 19.7C12.4 18.5 11.6 17.5 10.5 17.2V14.5Z"
        stroke="#FFFFFF"
        stroke-width="1.8"
        stroke-linejoin="round"
      />
      <path
        d="M16 16.5V23"
        stroke="#FFFFFF"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-dasharray="1.8 2.4"
      />
      <text
        x="42"
        y="26.5"
        font-family="-apple-system, BlinkMacSystemFont, 'PingFang SC', 'Segoe UI', sans-serif"
        font-size="19"
        font-weight="800"
        letter-spacing="-0.4"
        fill="currentColor"
      >
        TicketFlow
      </text>
    </svg>
  </span>
</template>

<script setup lang="ts">
withDefaults(defineProps<{ height?: number }>(), {
  height: 36,
})
</script>

<style scoped lang="scss">
.tf-logo {
  display: inline-flex;
  align-items: center;
  color: var(--tf-text-primary);
  user-select: none;

  &__svg {
    height: 100%;
    width: auto;
    display: block;
  }
}
</style>
