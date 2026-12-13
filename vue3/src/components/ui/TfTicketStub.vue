<template>
  <aside class="tf-stub" :class="{ 'tf-stub--compact': compact }">
    <div class="tf-stub__body">
      <div v-if="eyebrow || code" class="tf-stub__head">
        <span v-if="eyebrow" class="tf-label">{{ eyebrow }}</span>
        <span v-if="code" class="tf-stub__code tf-mono">{{ code }}</span>
      </div>
      <slot />
    </div>

    <div v-if="$slots.footer" class="tf-stub__tear" aria-hidden="true">
      <span class="tf-stub__line" />
    </div>

    <div v-if="$slots.footer" class="tf-stub__foot">
      <slot name="footer" />
    </div>
  </aside>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    eyebrow?: string;
    code?: string;
    compact?: boolean;
  }>(),
  {
    eyebrow: '',
    code: '',
    compact: false,
  },
);
</script>

<style scoped lang="scss">
.tf-stub {
  position: relative;
  background: var(--tf-paper-raised);
  border: 1px solid var(--tf-line-strong);
  border-radius: var(--tf-radius-sm);
  box-shadow: var(--tf-shadow-1);
  color: var(--tf-ink);
}

.tf-stub__body {
  padding: 20px 22px;
}

.tf-stub--compact .tf-stub__body {
  padding: 16px 18px;
}

.tf-stub__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.tf-stub__code {
  font-size: var(--tf-text-label);
  letter-spacing: 0.08em;
  color: var(--tf-ink-3);
}

.tf-stub__tear {
  position: relative;
  height: 16px;
  display: flex;
  align-items: center;
  padding: 0 14px;

  &::before,
  &::after {
    content: '';
    position: absolute;
    top: 50%;
    width: 14px;
    height: 14px;
    border-radius: var(--tf-radius-pill);
    background: var(--tf-paper);
    border: 1px solid var(--tf-line-strong);
    transform: translateY(-50%);
  }

  &::before {
    left: -8px;
    border-left-color: transparent;
    border-top-color: transparent;
    transform: translateY(-50%) rotate(-45deg);
  }

  &::after {
    right: -8px;
    border-right-color: transparent;
    border-bottom-color: transparent;
    transform: translateY(-50%) rotate(-45deg);
  }
}

.tf-stub__line {
  width: 100%;
  border-top: 1px dashed var(--tf-line-strong);
}

.tf-stub__foot {
  padding: 12px 22px 18px;
}

.tf-stub--compact .tf-stub__foot {
  padding: 10px 18px 14px;
}
</style>
