<script setup lang="ts">
import { computed } from 'vue';
import ComboBox from './ComboBox.vue';
import { locale } from '../i18n';
import type { FieldOption } from '../types';

const props = defineProps<{
  field: { type: string; name: string; options?: FieldOption[] };
  modelValue?: unknown;
  users?: { value: string; label: string }[];
  disabled?: boolean;
  includeArchived?: boolean;
  commitOnChange?: boolean;
}>();
const emit = defineEmits<{ change: [value: unknown]; draft: [value: unknown] }>();
const current = computed(() => props.modelValue);
const selected = computed(() => Array.isArray(current.value) ? current.value.map(String) : []);
const options = computed(() => (props.field.options || []).filter((option) =>
  props.includeArchived || !option.archived || current.value === option.id || selected.value.includes(option.id)
));
const unset = computed(() => ({ value: '', label: locale.value === 'en' ? 'Not set' : 'Не задано' }));
const selectOptions = computed(() => {
  if (props.field.type === 'boolean') return [unset.value, { value: 'true', label: locale.value === 'en' ? 'Yes' : 'Да' }, { value: 'false', label: locale.value === 'en' ? 'No' : 'Нет' }];
  const values = props.field.type === 'user' ? props.users || [] : options.value.map((option) => ({
    value: option.id, label: option.label, disabled: option.archived && !props.includeArchived,
  }));
  return [unset.value, ...values];
});

function changeSelect(value: string) {
  emit('change', value === '' ? null : props.field.type === 'boolean' ? value === 'true' : value);
}

function updateInput(event: Event, commit: boolean) {
  const input = event.target as HTMLInputElement;
  const value = input.value;
  if (!commit && props.commitOnChange) {
    if (input.checkValidity()) {
      const parsed = value === '' ? null : props.field.type === 'number' ? input.valueAsNumber : value;
      if (props.field.type !== 'number' || parsed === null || Number.isFinite(parsed as number)) {
        emit('draft', parsed);
      }
    }
    return;
  }
  if (commit !== Boolean(props.commitOnChange)) return;
  if (commit && !input.reportValidity()) return;
  emit('change', value === '' ? null : props.field.type === 'number' ? input.valueAsNumber : value);
}

function toggle(id: string) {
  emit('change', selected.value.includes(id) ? selected.value.filter((option) => option !== id) : [...selected.value, id]);
}
</script>

<template>
  <div v-if="field.type === 'multi_select'" class="field-options" role="group" :aria-label="field.name">
    <label v-for="option in options" :key="option.id">
      <input type="checkbox" :checked="selected.includes(option.id)" :disabled="disabled || (option.archived && !selected.includes(option.id) && !includeArchived)" @change="toggle(option.id)">
      {{ option.label }}
    </label>
  </div>
  <ComboBox v-else-if="['boolean', 'user', 'single_select'].includes(field.type)"
    :model-value="String(current ?? '')" :options="selectOptions" size="sm" :disabled="disabled" @change="changeSelect" />
  <textarea v-else-if="field.type === 'text'" class="textarea" rows="2" :aria-label="field.name" :disabled="disabled"
    :value="String(current ?? '')" @input="(event) => updateInput(event, false)" @change="(event) => updateInput(event, true)" />
  <input v-else class="input input-sm" :aria-label="field.name" :step="field.type === 'number' ? 'any' : undefined"
    :type="['number','date','url'].includes(field.type) ? field.type : 'text'" :disabled="disabled" :value="String(current ?? '')" @input="(event) => updateInput(event, false)" @change="(event) => updateInput(event, true)">
</template>

<style scoped>
.field-options { display: flex; flex-wrap: wrap; gap: 4px 10px; }
.field-options label { display: inline-flex; align-items: center; gap: 4px; }
</style>
