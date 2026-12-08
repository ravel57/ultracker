<script setup lang="ts">
import { X } from 'lucide-vue-next';
import CustomFieldInput from './CustomFieldInput.vue';
import type { MissingField, Project } from '../types';
import { locale } from '../i18n';
import { getProjectRole, store } from '../store';

const props = defineProps<{ project: Project; fields: MissingField[]; error: string; values: Record<string, unknown> }>();
const emit = defineEmits<{ close: []; submit: []; change: [id: string, value: unknown] }>();

function input(field: MissingField) {
  return props.project.customFields.find((item) => item.id === field.id) || {
    type: field.id === 'dueDate' ? 'date' : field.id === 'description' ? 'text' : field.id === 'assigneeId' ? 'user' : 'string',
    name: field.label,
  };
}

function users(field: MissingField) {
  if (field.id === 'assigneeId') return field.options;
  return (store.state?.users || []).filter((user) => getProjectRole(user.id, props.project.id) !== null)
    .map((user) => ({ value: user.id, label: user.name }));
}
</script>

<template>
  <div class="modal-backdrop" @click.self="emit('close')">
    <div class="modal-box" style="max-width:440px">
      <div class="modal-head">
        <span>{{ locale === 'en' ? 'Required fields' : 'Обязательные поля' }}</span>
        <button type="button" class="btn btn-ghost btn-sm" @click="emit('close')"><X :size="14" /></button>
      </div>
      <form class="modal-body" @submit.prevent="emit('submit')">
        <div class="login-alert login-alert-error" role="alert">{{ error }}</div>
        <div v-for="field in fields" :key="field.id" class="field-group">
          <label class="field-label">{{ field.label }} <span class="field-required">*</span></label>
          <CustomFieldInput :field="input(field)" :model-value="values[field.id]"
            :users="users(field)" @change="(value) => emit('change', field.id, value)" />
        </div>
        <div class="modal-foot">
          <button type="button" class="btn btn-sm" @click="emit('close')">{{ locale === 'en' ? 'Cancel' : 'Отмена' }}</button>
          <button type="submit" class="btn btn-primary btn-sm">{{ locale === 'en' ? 'Apply' : 'Применить' }}</button>
        </div>
      </form>
    </div>
  </div>
</template>
