<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue';
import { ChevronDown, ChevronRight, SlidersHorizontal, X } from 'lucide-vue-next';
import { apiRequest } from '../api';
import ComboBox from './ComboBox.vue';
import CustomFieldInput from './CustomFieldInput.vue';
import type { IssueTemplate } from './ProjectIssueTemplatesSettings.vue';
import { locale, t } from '../i18n';
import { CARD_COLOR_PRESETS } from '../utils/slug';
import { canEditProject, getProject, getProjectRole, mutate, store } from '../store';
import type { Project } from '../types';

const props = defineProps<{
  open: boolean;
  projectId: string;
  initialTitle?: string;
  initialDesc?: string;
  parentId?: string | null;
  canvasConvert?: { canvasId: string; nodeId: string } | null;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'created', issueKey: string, issueId: string, replayed: boolean): void;
}>();

const titleInputRef = ref<HTMLInputElement | null>(null);
const formError = ref('');
const showMoreOptions = ref(false);
const targetProjectId = ref(props.projectId);
const issueTemplates = ref<IssueTemplate[]>([]);
const selectedTemplateId = ref('');
const project = computed<Project | undefined>(() => getProject(props.canvasConvert ? targetProjectId.value : props.projectId));

const templateOptions = computed(() => [
  { value: '', label: locale.value === 'en' ? 'No template' : 'Без шаблона' },
  ...issueTemplates.value.map((tpl) => ({ value: tpl.id, label: tpl.name })),
]);

async function loadIssueTemplates(pid: string) {
  if (!pid) return;
  const res = await apiRequest<IssueTemplate[]>(`/api/ui/projects/${encodeURIComponent(pid)}/issue-templates`);
  if (res.ok && Array.isArray(res.data)) {
    issueTemplates.value = res.data;
  } else {
    issueTemplates.value = [];
  }
}

function applyTemplate(templateId: string) {
  selectedTemplateId.value = templateId;
  const tpl = issueTemplates.value.find((item) => item.id === templateId);
  if (!tpl) return;
  if (tpl.titleTemplate && !form.title.trim()) form.title = tpl.titleTemplate;
  if (tpl.descriptionTemplate) form.description = tpl.descriptionTemplate;
  if (tpl.typeId && allowedTypes.value.some((tp) => tp.id === tpl.typeId)) form.typeId = tpl.typeId;
  if (tpl.priorityId && activePriorities.value.some((p) => p.id === tpl.priorityId)) form.priorityId = tpl.priorityId;
  if (tpl.tags?.length) form.tagsRaw = tpl.tags.join(', ');
}
const projectOptions = computed(() => {
  const workspaceId = getProject(props.projectId)?.workspaceId;
  return (store.state?.projects || []).filter((item) => item.workspaceId === workspaceId && canEditProject(item.id))
    .map((item) => ({ value: item.id, label: `${item.key} · ${item.name}` }));
});

const form = reactive({
  title: '',
  description: '',
  typeId: '',
  priorityId: '',
  assigneeId: '',
  requesterId: '',
  dueDate: '',
  tagsRaw: '',
  cardColor: '' as string,
  customFields: {} as Record<string, unknown>,
});

const allowedTypes = computed(() => {
  const parent = store.state?.issues.find((issue) => issue.id === props.parentId);
  const types = project.value?.issueTypes || [];
  const allowed = types.find((type) => type.id === parent?.typeId)?.allowedChildTypeIds;
  return types.filter((type) => !type.archived && (!allowed || allowed.includes(type.id)));
});
const activePriorities = computed(() => (project.value?.priorities || []).filter((priority) => !priority.archived));

watch(
  () => props.open,
  (isOpen) => {
    if (!isOpen || !project.value) return;
    targetProjectId.value = props.projectId;
    form.title = (props.initialTitle || '').split('\n')[0].slice(0, 90);
    form.description = props.initialDesc || '';
    form.typeId =
      allowedTypes.value.find((type) => type.id === project.value?.defaultTypeId)?.id ||
      allowedTypes.value[0]?.id ||
      '';
    form.priorityId =
      activePriorities.value.find((p) => p.id === project.value?.defaultPriorityId)?.id ||
      activePriorities.value.find((p) => p.id === 'pr-normal')?.id ||
      activePriorities.value.find((p) => p.order === 1)?.id ||
      activePriorities.value[0]?.id ||
      '';
    form.assigneeId = '';
    form.requesterId = store.state?.currentUser.id || '';
    form.dueDate = '';
    form.tagsRaw = '';
    form.cardColor = '';
    form.customFields = {};
    formError.value = '';
    showMoreOptions.value = false;
    selectedTemplateId.value = '';
    void loadIssueTemplates(project.value.id);
    // ULT-6: Immediately focus Title input when opening modal
    nextTick(() => {
      titleInputRef.value?.focus();
    });
  }
);

watch(targetProjectId, () => {
  if (!props.canvasConvert || !props.open) return;
  form.typeId = allowedTypes.value.find((type) => type.id === project.value?.defaultTypeId)?.id || allowedTypes.value[0]?.id || '';
  form.priorityId = activePriorities.value.find((item) => item.id === project.value?.defaultPriorityId)?.id ||
    activePriorities.value.find((item) => item.id === 'pr-normal')?.id || activePriorities.value[0]?.id || '';
  form.assigneeId = '';
  form.requesterId = store.state?.currentUser.id || '';
  form.customFields = {};
  formError.value = '';
  selectedTemplateId.value = '';
  if (project.value) void loadIssueTemplates(project.value.id);
}, { flush: 'sync' });

const typeOptions = computed(() =>
  allowedTypes.value.map((tp) => ({ value: tp.id, label: tp.name }))
);

const prioOptions = computed(() =>
  activePriorities.value.map((p) => ({ value: p.id, label: p.name }))
);

const projectUsers = computed(() => (store.state?.users || [])
  .filter((user) => user.enabled && getProjectRole(user.id, project.value?.id || '') !== null)
  .map((user) => ({ value: user.id, label: user.name })));
const assigneeOptions = computed(() => [{ value: '', label: t('common.unassigned') }, ...projectUsers.value]);

const editableFields = computed(() =>
  (project.value?.customFields || []).filter((cf) => !cf.archived && cf.type !== 'computed' &&
    (!cf.applicableTypeIds.length || cf.applicableTypeIds.includes(form.typeId)))
);
const requiredFields = computed(() => new Set(
  project.value?.issueTypes.find((type) => type.id === form.typeId)?.requiredOnCreate || []
));
const requiredCustomFields = computed(() =>
  editableFields.value.filter((cf) => cf.required || requiredFields.value.has(cf.id))
);
const optionalCustomFields = computed(() =>
  editableFields.value.filter((cf) => !cf.required && !requiredFields.value.has(cf.id))
);
const optionalSetCount = computed(() => {
  let count = 0;
  if (form.dueDate && !requiredFields.value.has('dueDate')) count++;
  if (form.cardColor) count++;
  if (form.tagsRaw.trim()) count++;
  if (form.requesterId && form.requesterId !== store.state?.currentUser.id) count++;
  for (const cf of optionalCustomFields.value) {
    if (Object.hasOwn(form.customFields, cf.id) && form.customFields[cf.id] !== '' && form.customFields[cf.id] != null) {
      count++;
    }
  }
  return count;
});
function fieldValue(fieldId: string, defaultValue: unknown) {
  return Object.hasOwn(form.customFields, fieldId) ? form.customFields[fieldId] : defaultValue;
}

async function submit() {
  if (!form.title.trim()) return;
  formError.value = '';
  const payload = {
    projectId: project.value?.id || props.projectId,
    title: form.title.trim(),
    description: form.description,
    typeId: form.typeId || undefined,
    priorityId: form.priorityId || undefined,
    assigneeId: form.assigneeId || undefined,
    requesterId: form.requesterId || undefined,
    dueDate: form.dueDate || undefined,
    parentId: props.parentId || undefined,
    cardColor: form.cardColor || null,
    tags: form.tagsRaw
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean),
    customFields: Object.fromEntries(editableFields.value.filter((field) => Object.hasOwn(form.customFields, field.id))
      .map((field) => [field.id, form.customFields[field.id]])),
  };

  const url = props.canvasConvert
    ? `/api/ui/canvases/${props.canvasConvert.canvasId}/nodes/${props.canvasConvert.nodeId}/convert-to-issue`
    : '/api/ui/issues';

  const res = await mutate<{ key: string; id: string }>(
    url,
    'POST',
    payload,
    locale.value === 'en' ? 'Issue created' : 'Задача создана'
  );
  if (res.ok) {
    const selectedTpl = issueTemplates.value.find((tpl) => tpl.id === selectedTemplateId.value);
    if (res.data?.id && selectedTpl?.checklists?.length && !res.replayed) {
      await mutate(`/api/ui/issues/${res.data.id}/checklists`, 'PUT', {
        checklists: selectedTpl.checklists.map((cl) => ({
          title: cl.title,
          items: cl.items.map((text) => ({ text, done: false })),
        })),
      });
    }
    emit('created', res.data?.key || '', res.data?.id || '', res.replayed === true);
    emit('close');
  } else if (res.missingFields?.length) {
    showMoreOptions.value = true;
    formError.value = res.error || res.missingFields.map((field) => field.label).join(', ');
  }
}
</script>

<template>
  <div v-if="open && project" class="modal-backdrop" @click.self="emit('close')">
    <div class="modal-box">
      <div class="modal-head">
        <span>
          {{
            canvasConvert
              ? locale === 'en' ? 'Convert sticky to issue' : 'Конвертировать заметку в задачу'
              : parentId
                ? locale === 'en' ? 'New subtask' : 'Новая подзадача'
                : t('modal.newIssue')
          }}
        </span>
        <button type="button" class="btn btn-ghost btn-sm" @click="emit('close')"><X :size="14" /></button>
      </div>
      <form class="modal-body" @submit.prevent="submit">
        <div v-if="canvasConvert" class="field-group">
          <label class="field-label">{{ locale === 'en' ? 'Project' : 'Проект' }}</label>
          <ComboBox v-model="targetProjectId" :options="projectOptions" size="sm" />
        </div>
        <div v-if="issueTemplates.length" class="field-group">
          <label class="field-label">{{ locale === 'en' ? 'Issue template' : 'Шаблон карточки' }}</label>
          <ComboBox :model-value="selectedTemplateId" :options="templateOptions" size="sm" @change="applyTemplate" />
        </div>
        <div class="field-group">
          <label class="field-label">{{ t('modal.issueTitle') }} <span class="field-required">*</span></label>
          <input
            ref="titleInputRef"
            v-model="form.title"
            class="input"
            required
            autofocus
            :placeholder="t('modal.issueTitlePlaceholder')"
          />
        </div>
        <div class="field-group">
          <label class="field-label">
            {{ t('common.description') }}
            <span v-if="requiredFields.has('description')" class="field-required">*</span>
          </label>
          <textarea
            v-model="form.description"
            :required="requiredFields.has('description')"
            class="textarea"
            rows="3"
            :placeholder="t('modal.issueDescPlaceholder')"
          ></textarea>
        </div>

        <div class="create-issue-primary-row">
          <div class="field-group">
            <label class="field-label">{{ t('common.type') }}</label>
            <ComboBox v-model="form.typeId" :options="typeOptions" size="sm" />
          </div>
          <div class="field-group">
            <label class="field-label">{{ t('common.priority') }}</label>
            <ComboBox v-model="form.priorityId" :options="prioOptions" size="sm" />
          </div>
          <div class="field-group">
            <label class="field-label">
              {{ t('common.assignee') }}
              <span v-if="requiredFields.has('assigneeId')" class="field-required">*</span>
            </label>
            <ComboBox v-model="form.assigneeId" :options="assigneeOptions" size="sm" />
          </div>
        </div>

        <div v-if="requiredFields.has('dueDate')" class="field-group">
          <label class="field-label">{{ t('common.dueDate') }} <span class="field-required">*</span></label>
          <input v-model="form.dueDate" required type="date" class="input input-sm" />
        </div>

        <div v-for="cf in requiredCustomFields" :key="cf.id" class="field-group">
          <label class="field-label">{{ cf.name }} <span class="field-required">*</span></label>
          <CustomFieldInput
            :field="cf"
            :model-value="fieldValue(cf.id, cf.defaultValue)"
            :users="assigneeOptions.filter((option) => option.value)"
            @change="(value) => form.customFields[cf.id] = value"
          />
        </div>

        <div class="create-issue-more">
          <button
            type="button"
            class="create-issue-more-toggle"
            :aria-expanded="showMoreOptions"
            @click="showMoreOptions = !showMoreOptions"
          >
            <ChevronDown v-if="showMoreOptions" :size="13" />
            <ChevronRight v-else :size="13" />
            <SlidersHorizontal :size="12" />
            <span>{{ locale === 'en' ? 'More options' : 'Дополнительные параметры' }}</span>
            <span v-if="optionalSetCount > 0" class="badge badge-accent">{{ optionalSetCount }}</span>
            <span v-else class="create-issue-more-hint">
              {{ locale === 'en' ? 'due date, tags, color, requester' : 'срок, теги, цвет, инициатор' }}
            </span>
          </button>

          <div v-if="showMoreOptions" class="create-issue-more-body">
            <div class="form-grid">
              <div v-if="!requiredFields.has('dueDate')" class="field-group">
                <label class="field-label">{{ t('common.dueDate') }}</label>
                <input v-model="form.dueDate" type="date" class="input input-sm" />
              </div>
              <div class="field-group">
                <label class="field-label">{{ locale === 'en' ? 'Requester' : 'Инициатор' }}</label>
                <ComboBox v-model="form.requesterId" :options="projectUsers" size="sm" />
              </div>
            </div>

            <div class="field-group">
              <label class="field-label">{{ t('common.tags') }}</label>
              <input v-model="form.tagsRaw" class="input input-sm" :placeholder="t('modal.tagsPlaceholder')" />
            </div>

            <div class="field-group">
              <label class="field-label">{{ t('modal.cardColor') }}</label>
              <div class="color-swatches">
                <button
                  type="button"
                  class="color-swatch color-swatch-none"
                  :class="{ active: !form.cardColor }"
                  :title="t('modal.cardColorNone')"
                  @click="form.cardColor = ''"
                >
                  ×
                </button>
                <button
                  v-for="preset in CARD_COLOR_PRESETS"
                  :key="preset.value"
                  type="button"
                  class="color-swatch"
                  :class="{ active: form.cardColor === preset.value }"
                  :style="{ background: preset.value }"
                  :title="locale === 'en' ? preset.labelEn : preset.labelRu"
                  @click="form.cardColor = preset.value"
                ></button>
              </div>
            </div>

            <div v-for="cf in optionalCustomFields" :key="cf.id" class="field-group">
              <label class="field-label">{{ cf.name }}</label>
              <CustomFieldInput
                :field="cf"
                :model-value="fieldValue(cf.id, cf.defaultValue)"
                :users="assigneeOptions.filter((option) => option.value)"
                @change="(value) => form.customFields[cf.id] = value"
              />
            </div>
          </div>
        </div>

        <div v-if="formError" class="field-group" style="color:var(--danger);font-size:12px" role="alert">{{ formError }}</div>
        <div class="modal-foot">
          <button type="button" class="btn btn-sm" @click="emit('close')">{{ t('common.cancel') }}</button>
          <button type="submit" class="btn btn-primary btn-sm">{{ t('common.create') }}</button>
        </div>
      </form>
    </div>
  </div>
</template>
