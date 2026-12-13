<template>
  <header class="tf-section-head" :class="{ 'is-compact': compact }">
    <div class="tf-section-head__left">
      <span v-if="index" class="tf-section-head__index tf-mono">{{ index }}</span>
      <span v-if="index" class="tf-section-head__slash tf-mono" aria-hidden="true">/</span>
      <component :is="tag" class="tf-section-head__title tf-display">{{ title }}</component>
      <span v-if="count !== undefined && count !== null" class="tf-section-head__count tf-mono">
        {{ count }}
      </span>
    </div>

    <div v-if="moreText || $slots.action" class="tf-section-head__right">
      <slot name="action">
        <button
          v-if="moreText"
          type="button"
          class="tf-section-head__more"
          @click="$emit('more')"
        >
          <span>{{ moreText }}</span>
          <span class="tf-section-head__arrow" aria-hidden="true">→</span>
        </button>
      </slot>
    </div>
  </header>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    index?: string;
    title: string;
    count?: string | number;
    moreText?: string;
    tag?: 'h1' | 'h2' | 'h3';
    compact?: boolean;
  }>(),
  {
    index: '',
    count: undefined,
    moreText: '',
    tag: 'h2',
    compact: false,
  },
);

defineEmits<{
  more: [];
}>();
</script>

<style scoped lang="scss">
.tf-section-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--tf-line);
  margin-bottom: 28px;

  &.is-compact {
    padding-bottom: 12px;
    margin-bottom: 20px;
  }
}

.tf-section-head__left {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}

.tf-section-head__index {
  font-size: var(--tf-text-caption);
  font-weight: 500;
  letter-spacing: 0.06em;
  color: var(--tf-ink-3);
}

.tf-section-head__slash {
  font-size: var(--tf-text-caption);
  color: var(--tf-line-strong);
}

.tf-section-head__title {
  margin: 0;
  font-size: var(--tf-text-section);
  font-weight: 600;
  line-height: 1.18;
  letter-spacing: -0.02em;
  color: var(--tf-ink);
}

.tf-section-head__count {
  font-size: var(--tf-text-micro);
  color: var(--tf-ink-3);
  margin-left: 2px;
}

.tf-section-head__right {
  flex-shrink: 0;
}

.tf-section-head__more {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 0;
  font-size: var(--tf-text-caption);
  font-weight: 500;
  color: var(--tf-ink-2);
  background: transparent;
  border: 0;
  cursor: pointer;
  transition: color var(--tf-dur-fast) var(--tf-ease);

  &:hover {
    color: var(--tf-ink);

    .tf-section-head__arrow {
      transform: translateX(3px);
    }
  }
}

.tf-section-head__arrow {
  display: inline-block;
  transition: transform var(--tf-dur-fast) var(--tf-ease);
}

@media (max-width: 640px) {
  .tf-section-head {
    padding-bottom: 14px;
    margin-bottom: 20px;
  }

  .tf-section-head__title {
    font-size: 22px;
  }
}
</style>
