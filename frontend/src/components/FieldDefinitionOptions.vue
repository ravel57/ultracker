<script setup lang="ts">
import { Check } from 'lucide-vue-next';
import CustomFieldInput from './CustomFieldInput.vue';
import { locale } from '../i18n';
import type { FieldOption, IssueTypeDef } from '../types';

defineProps<{
  field: { type: string; name: string; options?: FieldOption[] };
  types: IssueTypeDef[];
  users: { value: string; label: string }[];
}>();
const applicableTypes = defineModel<string[]>('applicableTypes', { required: true });
const required = defineModel<boolean>('required', { required: true });
const defaultValue = defineModel<unknown>('defaultValue', { required: true });

function toggleType(typeId: string) {
  const next = [...applicableTypes.value];
  const idx = next.indexOf(typeId);
  if (idx >= 0) next.splice(idx, 1);
  else next.push(typeId);
  applicableTypes.value = next;
}
</script>

<template>
  <div class="field-definition">
    <div class="field-def-card">
      <div class="field-label" style="margin-bottom:6px">
        {{ locale === 'en' ? 'Applicable issue types (none selected = all)' : 'Применимо к типам задач (ничего не выбрано — ко всем)' }}
      </div>
      <div class="wf-chip-grid">
        <button
          v-for="type in types"
          :key="type.id"
          type="button"
          class="wf-chip"
          :class="{ active: applicableTypes.includes(type.id) }"
          @click="toggleType(type.id)"
        >
          <Check v-if="applicableTypes.includes(type.id)" :size="10" />
          <span v-else class="status-dot" :style="{ background: type.color }"></span>
          <span>{{ type.name }}</span>
        </button>
      </div>
    </div>
    <template v-if="field.type !== 'computed'">
      <div class="field-def-row">
        <label class="field-def-checkbox">
          <input v-model="required" type="checkbox" />
          <span>{{ locale === 'en' ? 'Required field' : 'Обязательное поле' }}</span>
        </label>
        <div class="field-group" style="flex:1;min-width:200px">
          <label class="field-label">{{ locale === 'en' ? 'Default value' : 'Значение по умолчанию' }}</label>
          <CustomFieldInput :field="field" :model-value="defaultValue" :users="users" @change="(value) => (defaultValue = value)" />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.field-definition {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.field-def-card {
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--bg-panel);
}
.field-def-row {
  display: flex;
  align-items: flex-end;
  gap: 14px;
  flex-wrap: wrap;
}
.field-def-checkbox {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  height: 30px;
  cursor: pointer;
}
</style>
