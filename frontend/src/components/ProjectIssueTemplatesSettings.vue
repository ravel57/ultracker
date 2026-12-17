<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { Pencil, Plus, Trash2 } from 'lucide-vue-next';
import { apiRequest } from '../api';
import { confirmDialog } from '../confirm';
import ComboBox from './ComboBox.vue';
import { locale, t } from '../i18n';
import { pushToast } from '../store';
import type { Project } from '../types';

export interface IssueTemplateChecklist {
  title: string;
  items: string[];
}

export interface IssueTemplate {
  id: string;
  projectId: string;
  name: string;
  typeId?: string | null;
  priorityId?: string | null;
  titleTemplate: string;
  descriptionTemplate: string;
  tags: string[];
  checklists: IssueTemplateChecklist[];
  createdAt: string;
}

const props = defineProps<{
  project: Project;
  canAdmin: boolean;
}>();

const en = computed(() => locale.value === 'en');
const templates = ref<IssueTemplate[]>([]);
const loading = ref(false);
const formOpen = ref(false);
const editingId = ref<string | null>(null);
const saving = ref(false);

const form = reactive({
  name: '',
  typeId: '',
  priorityId: '',
  titleTemplate: '',
  descriptionTemplate: '',
  tagsRaw: '',
  checklists: [] as Array<{ title: string; itemsText: string }>,
});

const typeOptions = computed(() => [
  { value: '', label: en.value ? 'Project default' : 'По умолчанию проекта' },
  ...props.project.issueTypes.filter((tp) => !tp.archived).map((tp) => ({ value: tp.id, label: tp.name })),
]);

const priorityOptions = computed(() => [
  { value: '', label: en.value ? 'Project default' : 'По умолчанию проекта' },
  ...props.project.priorities.filter((p) => !p.archived).map((p) => ({ value: p.id, label: p.name })),
]);

async function loadTemplates() {
  loading.value = true;
  try {
    const res = await apiRequest<IssueTemplate[]>(`/api/ui/projects/${encodeURIComponent(props.project.id)}/issue-templates`);
    if (res.ok && Array.isArray(res.data)) {
      templates.value = res.data;
    }
  } finally {
    loading.value = false;
  }
}

watch(() => props.project.id, () => {
  formOpen.value = false;
  editingId.value = null;
  void loadTemplates();
}, { immediate: true });

function openCreate() {
  editingId.value = null;
  form.name = '';
  form.typeId = '';
  form.priorityId = '';
  form.titleTemplate = '';
  form.descriptionTemplate = '';
  form.tagsRaw = '';
  form.checklists = [];
  formOpen.value = true;
}

function openEdit(tpl: IssueTemplate) {
  editingId.value = tpl.id;
  form.name = tpl.name;
  form.typeId = tpl.typeId || '';
  form.priorityId = tpl.priorityId || '';
  form.titleTemplate = tpl.titleTemplate || '';
  form.descriptionTemplate = tpl.descriptionTemplate || '';
  form.tagsRaw = (tpl.tags || []).join(', ');
  form.checklists = (tpl.checklists || []).map((cl) => ({
    title: cl.title,
    itemsText: cl.items.join('\n'),
  }));
  formOpen.value = true;
}

function addChecklistGroup() {
  form.checklists.push({ title: en.value ? 'Checklist' : 'Чек-лист', itemsText: '' });
}

function removeChecklistGroup(idx: number) {
  form.checklists.splice(idx, 1);
}

async function saveTemplate() {
  if (!form.name.trim() || saving.value) return;
  saving.value = true;
  try {
    const payload = {
      name: form.name.trim(),
      typeId: form.typeId || null,
      priorityId: form.priorityId || null,
      titleTemplate: form.titleTemplate,
      descriptionTemplate: form.descriptionTemplate,
      tags: form.tagsRaw.split(',').map((s) => s.trim()).filter(Boolean),
      checklists: form.checklists
        .map((cl) => ({
          title: cl.title.trim() || (en.value ? 'Checklist' : 'Чек-лист'),
          items: cl.itemsText.split('\n').map((s) => s.trim()).filter(Boolean),
        }))
        .filter((cl) => cl.items.length > 0),
    };
    const url = editingId.value
      ? `/api/ui/projects/${encodeURIComponent(props.project.id)}/issue-templates/${encodeURIComponent(editingId.value)}`
      : `/api/ui/projects/${encodeURIComponent(props.project.id)}/issue-templates`;
    const res = await apiRequest<IssueTemplate>(url, {
      method: editingId.value ? 'PATCH' : 'POST',
      body: payload,
    });
    if (res.ok) {
      formOpen.value = false;
      editingId.value = null;
      await loadTemplates();
      pushToast('success', en.value ? 'Template saved' : 'Шаблон сохранён');
    } else {
      pushToast('error', res.error || (en.value ? 'Failed to save template' : 'Не удалось сохранить шаблон'));
    }
  } finally {
    saving.value = false;
  }
}

async function deleteTemplate(tpl: IssueTemplate) {
  const ok = await confirmDialog(
    en.value ? `Delete template "${tpl.name}"?` : `Удалить шаблон «${tpl.name}»?`
  );
  if (!ok) return;
  const res = await apiRequest(
    `/api/ui/projects/${encodeURIComponent(props.project.id)}/issue-templates/${encodeURIComponent(tpl.id)}`,
    { method: 'DELETE' }
  );
  if (res.ok) {
    templates.value = templates.value.filter((tItem) => tItem.id !== tpl.id);
    pushToast('success', en.value ? 'Template deleted' : 'Шаблон удалён');
  } else {
    pushToast('error', res.error || (en.value ? 'Failed to delete template' : 'Не удалось удалить шаблон'));
  }
}

function typeLabel(typeId?: string | null) {
  if (!typeId) return '';
  return props.project.issueTypes.find((tp) => tp.id === typeId)?.name || typeId;
}
</script>

<template>
  <div class="flat-section">
    <div class="sec-head-line">
      <span class="sec-label">{{ en ? 'Issue & checklist templates' : 'Шаблоны карточек и чек-листов' }} ({{ templates.length }})</span>
      <button v-if="canAdmin && !formOpen" type="button" class="btn btn-primary btn-sm" @click="openCreate">
        <Plus :size="12" />
        <span>{{ en ? 'New template' : 'Новый шаблон' }}</span>
      </button>
    </div>

    <form v-if="canAdmin && formOpen" class="settings-inline-card" style="display:flex;flex-direction:column;gap:10px;margin-bottom:16px" @submit.prevent="saveTemplate">
      <div class="field-group">
        <label class="field-label">{{ en ? 'Template name' : 'Название шаблона' }} <span class="field-required">*</span></label>
        <input v-model="form.name" class="input input-sm" required :placeholder="en ? 'e.g. Bug report' : 'Например, Баг-репорт'" />
      </div>
      <div class="form-grid">
        <div class="field-group">
          <label class="field-label">{{ t('common.type') }}</label>
          <ComboBox v-model="form.typeId" :options="typeOptions" size="sm" />
        </div>
        <div class="field-group">
          <label class="field-label">{{ t('common.priority') }}</label>
          <ComboBox v-model="form.priorityId" :options="priorityOptions" size="sm" />
        </div>
      </div>
      <div class="field-group">
        <label class="field-label">{{ en ? 'Default title / prefix' : 'Заголовок по умолчанию' }}</label>
        <input v-model="form.titleTemplate" class="input input-sm" :placeholder="en ? 'e.g. [Bug] ' : 'Например, [Баг] '" />
      </div>
      <div class="field-group">
        <label class="field-label">{{ en ? 'Description template (Markdown)' : 'Шаблон описания (Markdown)' }}</label>
        <textarea
          v-model="form.descriptionTemplate"
          class="textarea"
          rows="5"
          :placeholder="en ? '## Steps to reproduce\n1. ...\n\n## Actual result\n...\n\n## Expected result\n...' : '## Шаги воспроизведения\n1. ...\n\n## Фактический результат\n...\n\n## Ожидаемый результат\n...'"
        ></textarea>
      </div>
      <div class="field-group">
        <label class="field-label">{{ en ? 'Tags (comma-separated)' : 'Теги (через запятую)' }}</label>
        <input v-model="form.tagsRaw" class="input input-sm" placeholder="bug, qa" />
      </div>

      <div class="field-group">
        <div class="sec-head-line" style="margin-bottom:4px">
          <label class="field-label">{{ en ? 'Checklists' : 'Чек-листы' }}</label>
          <button type="button" class="btn btn-ghost btn-sm" @click="addChecklistGroup">
            <Plus :size="12" />
            <span>{{ en ? 'Add checklist' : 'Добавить чек-лист' }}</span>
          </button>
        </div>
        <div v-for="(cl, idx) in form.checklists" :key="idx" class="settings-inline-card" style="margin-bottom:8px;display:flex;flex-direction:column;gap:6px">
          <div style="display:flex;gap:6px;align-items:center">
            <input v-model="cl.title" class="input input-sm" style="flex:1" :placeholder="en ? 'Checklist title' : 'Название чек-листа'" />
            <button type="button" class="btn btn-ghost btn-sm" @click="removeChecklistGroup(idx)">
              <Trash2 :size="12" />
            </button>
          </div>
          <textarea
            v-model="cl.itemsText"
            class="textarea"
            rows="3"
            :placeholder="en ? 'One checklist item per line...' : 'По одному пункту на строку...'"
          ></textarea>
        </div>
      </div>

      <div class="form-actions">
        <button type="button" class="btn btn-sm" @click="formOpen = false">{{ t('common.cancel') }}</button>
        <button type="submit" class="btn btn-primary btn-sm" :disabled="saving || !form.name.trim()">
          {{ editingId ? t('common.save') : t('common.create') }}
        </button>
      </div>
    </form>

    <div v-if="loading" class="empty-state">{{ t('search.loading') }}</div>
    <div v-else-if="templates.length === 0" class="empty-state">
      {{ en ? 'No issue templates yet.' : 'Шаблонов карточек пока нет.' }}
    </div>
    <div v-else class="settings-list">
      <div v-for="tpl in templates" :key="tpl.id" class="sub-item-row" style="cursor:default">
        <div style="flex:1;min-width:0">
          <div style="font-weight:600;display:flex;align-items:center;gap:6px;flex-wrap:wrap">
            <span>{{ tpl.name }}</span>
            <span v-if="typeLabel(tpl.typeId)" class="badge">{{ typeLabel(tpl.typeId) }}</span>
            <span v-if="tpl.checklists.length" class="badge mono">
              {{ tpl.checklists.reduce((sum, c) => sum + c.items.length, 0) }} {{ en ? 'items' : 'пунктов' }}
            </span>
          </div>
          <div v-if="tpl.descriptionTemplate" style="font-size:12px;color:var(--text-muted);margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">
            {{ tpl.descriptionTemplate.slice(0, 120) }}
          </div>
        </div>
        <div v-if="canAdmin" style="display:flex;gap:4px">
          <button type="button" class="btn btn-ghost btn-sm" @click="openEdit(tpl)">
            <Pencil :size="12" />
          </button>
          <button type="button" class="btn btn-ghost btn-sm" @click="deleteTemplate(tpl)">
            <Trash2 :size="12" />
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
