<script setup lang="ts">
import { computed } from 'vue';
import { Plus, X } from 'lucide-vue-next';
import ComboBox from './ComboBox.vue';
import { locale, t } from '../i18n';
import { store } from '../store';
import type { Project } from '../types';

export interface EditableCondition {
  field: string;
  operator: string;
  value: string;
  values: string[];
}

const props = withDefaults(
  defineProps<{
    project: Project;
    conditions: EditableCondition[];
    matchMode: 'all' | 'any';
    label?: string;
    emptyHint?: string;
    matchedCount?: number | null;
  }>(),
  {
    label: '',
    emptyHint: '',
    matchedCount: null,
  }
);

const emit = defineEmits<{
  (e: 'update:matchMode', mode: 'all' | 'any'): void;
}>();

const fieldOptions = computed(() => [
  { value: 'statusCategory', label: locale.value === 'en' ? 'Status category' : 'Категория статуса' },
  { value: 'statusId', label: locale.value === 'en' ? 'Status' : 'Статус' },
  { value: 'title', label: locale.value === 'en' ? 'Title' : 'Заголовок' },
  { value: 'key', label: locale.value === 'en' ? 'Issue key' : 'Ключ задачи' },
  { value: 'description', label: locale.value === 'en' ? 'Description' : 'Описание' },
  { value: 'tags', label: locale.value === 'en' ? 'Tags' : 'Теги' },
  { value: 'priorityId', label: locale.value === 'en' ? 'Priority' : 'Приоритет' },
  { value: 'typeId', label: locale.value === 'en' ? 'Type' : 'Тип' },
  { value: 'dueDate', label: t('common.dueDate') },
  { value: 'assigneeId', label: locale.value === 'en' ? 'Assignee' : 'Исполнитель' },
  ...(props.project.customFields || [])
    .filter((f) => !f.archived)
    .map((f) => ({ value: f.id, label: f.type === 'computed' ? `${f.name} (RegExp)` : f.name })),
]);

const intervalOperators = [{ value: 'gt', label: '>' }, { value: 'gte', label: '≥' }, { value: 'lt', label: '<' }, { value: 'lte', label: '≤' }];
const operatorOptions = computed(() => [
  { value: 'eq', label: locale.value === 'en' ? 'Equals (=)' : 'Равно (=)' },
  { value: 'neq', label: locale.value === 'en' ? 'Not equals (≠)' : 'Не равно (≠)' },
  { value: 'in', label: locale.value === 'en' ? 'In list (∈)' : 'Одно из (∈)' },
  { value: 'not_in', label: locale.value === 'en' ? 'Not in list (∉)' : 'Ни одно из (∉)' },
  { value: 'contains', label: locale.value === 'en' ? 'Contains' : 'Содержит' },
  { value: 'regex', label: locale.value === 'en' ? 'Matches RegExp' : 'Совпадает с RegExp' },
  { value: 'is_empty', label: locale.value === 'en' ? 'Is empty' : 'Пусто' },
  { value: 'is_not_empty', label: locale.value === 'en' ? 'Is not empty' : 'Не пусто' },
]);

function rangeType(fieldId: string): string | undefined {
  const kind = fieldId === 'dueDate' ? 'date' : props.project.customFields.find((field) => field.id === fieldId)?.type;
  return kind === 'date' || kind === 'number' ? kind : undefined;
}

function optionsForField(fieldId: string): Array<{ value: string; label: string }> | null {
  if (fieldId === 'statusCategory') {
    return [
      { value: 'todo', label: locale.value === 'en' ? 'To do' : 'К выполнению (todo)' },
      { value: 'in_progress', label: locale.value === 'en' ? 'In progress' : 'В работе (in_progress)' },
      { value: 'done', label: locale.value === 'en' ? 'Closed / Done' : 'Закрытые / Готово (done)' },
    ];
  }
  if (fieldId === 'statusId') return props.project.statuses.filter((s) => !s.archived).map((s) => ({ value: s.id, label: s.name }));
  if (fieldId === 'priorityId') return props.project.priorities.filter((p) => !p.archived).map((p) => ({ value: p.id, label: p.name }));
  if (fieldId === 'typeId') return props.project.issueTypes.filter((tp) => !tp.archived).map((tp) => ({ value: tp.id, label: tp.name }));
  if (fieldId === 'assigneeId') {
    return [
      { value: '', label: t('common.unassigned') },
      ...(store.state?.users || []).map((u) => ({ value: u.id, label: u.name })),
    ];
  }
  const cf = props.project.customFields.find((f) => f.id === fieldId);
  if (cf?.type === 'single_select' || cf?.type === 'multi_select') {
    return cf.options.filter((o) => !o.archived).map((o) => ({ value: o.id, label: o.label }));
  }
  if (cf?.type === 'boolean') {
    return [
      { value: 'true', label: locale.value === 'en' ? 'Yes' : 'Да' },
      { value: 'false', label: locale.value === 'en' ? 'No' : 'Нет' },
    ];
  }
  return null;
}

function isMultiOp(op: string): boolean {
  return op === 'in' || op === 'not_in';
}

function isNoValueOp(op: string): boolean {
  return op === 'is_empty' || op === 'is_not_empty';
}

function addCondition() {
  props.conditions.push({
    field: 'title',
    operator: 'regex',
    value: '',
    values: [],
  });
}

function removeCondition(idx: number) {
  props.conditions.splice(idx, 1);
}

function onFieldChange(cond: EditableCondition) {
  cond.value = '';
  cond.values = [];
  if (!rangeType(cond.field) && intervalOperators.some((operator) => operator.value === cond.operator)) cond.operator = 'eq';
}

function toggleMultiValue(cond: EditableCondition, val: string) {
  const idx = cond.values.indexOf(val);
  if (idx >= 0) cond.values.splice(idx, 1);
  else cond.values.push(val);
}

function onMultiTextInput(cond: EditableCondition, event: Event) {
  const raw = (event.target as HTMLInputElement).value;
  cond.value = raw;
  cond.values = raw
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
}
</script>

<template>
  <div class="multi-cond-editor">
    <div class="multi-cond-head">
      <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
        <span v-if="label" class="sec-label">{{ label }}</span>
        <div v-if="conditions.length > 1" class="segmented">
          <button
            type="button"
            class="segmented-btn"
            :class="{ active: matchMode === 'all' }"
            @click="emit('update:matchMode', 'all')"
          >
            {{ locale === 'en' ? 'ALL (AND)' : 'Все условия (И)' }}
          </button>
          <button
            type="button"
            class="segmented-btn"
            :class="{ active: matchMode === 'any' }"
            @click="emit('update:matchMode', 'any')"
          >
            {{ locale === 'en' ? 'ANY (OR)' : 'Любое условие (ИЛИ)' }}
          </button>
        </div>
        <span v-if="matchedCount !== null" class="badge badge-accent mono">
          {{ locale === 'en' ? `Matches: ${matchedCount}` : `Задач: ${matchedCount}` }}
        </span>
      </div>
      <button type="button" class="btn btn-sm" @click="addCondition">
        <Plus :size="11" />
        <span>{{ locale === 'en' ? 'Add condition' : 'Условие' }}</span>
      </button>
    </div>

    <div v-if="conditions.length === 0 && emptyHint" style="font-size:11.5px;color:var(--text-muted)">
      {{ emptyHint }}
    </div>

    <div v-for="(cond, idx) in conditions" :key="idx" class="rule-cond-row">
      <span v-if="idx > 0" class="badge mono" style="font-size:10px;min-width:30px;justify-content:center">
        {{ matchMode === 'any' ? (locale === 'en' ? 'OR' : 'ИЛИ') : (locale === 'en' ? 'AND' : 'И') }}
      </span>
      <div style="min-width:155px">
        <ComboBox v-model="cond.field" :options="fieldOptions" size="sm" @change="onFieldChange(cond)" />
      </div>
      <div style="min-width:145px">
        <ComboBox v-model="cond.operator" :options="rangeType(cond.field) ? [...operatorOptions, ...intervalOperators] : operatorOptions" size="sm" />
      </div>
      <template v-if="!isNoValueOp(cond.operator)">
        <div v-if="isMultiOp(cond.operator) && optionsForField(cond.field)" class="multi-chip-picker">
          <button
            v-for="opt in optionsForField(cond.field)"
            :key="opt.value"
            type="button"
            class="chip-toggle-btn"
            :class="{ active: cond.values.includes(opt.value) }"
            @click="toggleMultiValue(cond, opt.value)"
          >
            {{ opt.label }}
          </button>
        </div>
        <div v-else-if="isMultiOp(cond.operator)" style="flex:1;min-width:160px">
          <input
            :value="cond.value || cond.values.join(', ')"
            class="input input-sm mono"
            :placeholder="locale === 'en' ? 'Values comma-separated (LIC, MAP, ETH)' : 'Через запятую (LIC, MAP, ETH)'"
            @input="onMultiTextInput(cond, $event)"
          />
        </div>
        <div v-else-if="optionsForField(cond.field) && cond.operator !== 'regex' && cond.operator !== 'contains'" style="flex:1;min-width:150px">
          <ComboBox v-model="cond.value" :options="optionsForField(cond.field)!" size="sm" />
        </div>
        <div v-else style="flex:1;min-width:150px">
          <input
            v-model="cond.value"
            :type="intervalOperators.some((operator) => operator.value === cond.operator) ? rangeType(cond.field) : 'text'"
            step="any"
            class="input input-sm mono"
            :placeholder="cond.operator === 'regex' ? '^LIC-' : (locale === 'en' ? 'Value' : 'Значение')"
          />
        </div>
      </template>
      <button type="button" class="btn btn-ghost btn-sm" style="padding:0 5px" @click="removeCondition(idx)">
        <X :size="12" />
      </button>
    </div>
  </div>
</template>
