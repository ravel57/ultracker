<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { t } from '../i18n';

export interface ComboOption {
  value: string;
  label: string;
  disabled?: boolean;
}

const props = withDefaults(
  defineProps<{
    modelValue: string;
    options: ComboOption[];
    placeholder?: string;
    size?: 'md' | 'sm' | 'xs';
    disabled?: boolean;
  }>(),
  {
    placeholder: 'Выбрать...',
    size: 'md',
    disabled: false,
  }
);

const emit = defineEmits<{
  (e: 'update:modelValue', val: string): void;
  (e: 'change', val: string): void;
}>();

const open = ref(false);
const query = ref('');
const highlighted = ref(0);
const triggerRef = ref<HTMLButtonElement | null>(null);
const searchRef = ref<HTMLInputElement | null>(null);
const menuStyle = ref<Record<string, string>>({});

const selectedLabel = computed(() => {
  const found = props.options.find((o) => o.value === props.modelValue);
  return found ? found.label : props.placeholder;
});

const filtered = computed(() => {
  const q = query.value.trim().toLowerCase();
  if (!q) return props.options;
  return props.options.filter((o) => o.label.toLowerCase().includes(q));
});

function positionMenu() {
  const btn = triggerRef.value;
  if (!btn) return;
  const r = btn.getBoundingClientRect();
  const width = Math.max(r.width, 190);
  const left = Math.min(r.left, window.innerWidth - width - 8);
  const spaceBelow = window.innerHeight - r.bottom;
  if (spaceBelow < 220 && r.top > 220) {
    menuStyle.value = {
      position: 'fixed',
      left: `${Math.max(8, left)}px`,
      bottom: `${window.innerHeight - r.top + 3}px`,
      width: `${width}px`,
      zIndex: '9999',
    };
  } else {
    menuStyle.value = {
      position: 'fixed',
      left: `${Math.max(8, left)}px`,
      top: `${r.bottom + 3}px`,
      width: `${width}px`,
      zIndex: '9999',
    };
  }
}

function toggle() {
  if (props.disabled) return;
  if (open.value) {
    close();
  } else {
    open.value = true;
    query.value = '';
    highlighted.value = Math.max(0, props.options.findIndex((o) => o.value === props.modelValue));
    positionMenu();
    nextTick(() => searchRef.value?.focus());
  }
}

function close() {
  open.value = false;
}

function choose(opt: ComboOption) {
  if (opt.disabled) return;
  emit('update:modelValue', opt.value);
  emit('change', opt.value);
  close();
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    close();
    triggerRef.value?.focus();
  } else if (e.key === 'ArrowDown') {
    e.preventDefault();
    if (filtered.value.length) highlighted.value = (highlighted.value + 1) % filtered.value.length;
  } else if (e.key === 'ArrowUp') {
    e.preventDefault();
    if (filtered.value.length) highlighted.value = (highlighted.value - 1 + filtered.value.length) % filtered.value.length;
  } else if (e.key === 'Enter') {
    e.preventDefault();
    const item = filtered.value[highlighted.value];
    if (item && !item.disabled) choose(item);
  }
}

function onDocClick(e: MouseEvent) {
  if (!open.value) return;
  const target = e.target as HTMLElement;
  if (!target.closest('.cb-menu') && !triggerRef.value?.contains(target)) {
    close();
  }
}

onMounted(() => document.addEventListener('mousedown', onDocClick));
onBeforeUnmount(() => document.removeEventListener('mousedown', onDocClick));
</script>

<template>
  <button
    ref="triggerRef"
    type="button"
    class="cb-trigger"
    :class="[`cb-${size}`, { 'cb-open': open }]"
    :disabled="disabled"
    @click="toggle"
  >
    <span class="cb-value">{{ selectedLabel }}</span>
    <span class="cb-caret">▾</span>
  </button>

  <Teleport to="body">
    <div v-if="open" class="cb-menu" :style="menuStyle" @keydown="onKeydown">
      <div class="cb-search-row">
        <input
          ref="searchRef"
          v-model="query"
          type="text"
          class="cb-search-input"
          :placeholder="t('common.searchPlaceholder')"
          @input="highlighted = 0"
        />
      </div>
      <div class="cb-list">
        <div v-if="filtered.length === 0" class="cb-empty">{{ t('common.noMatches') }}</div>
        <button
          v-for="(opt, idx) in filtered"
          :key="opt.value"
          type="button"
          class="cb-option"
          :class="{ selected: opt.value === modelValue, highlighted: idx === highlighted }"
          :disabled="opt.disabled"
          @mouseenter="highlighted = idx"
          @click="choose(opt)"
        >
          <span class="cb-opt-label">{{ opt.label }}</span>
        </button>
      </div>
    </div>
  </Teleport>
</template>
