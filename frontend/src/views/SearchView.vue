<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ChevronLeft, ChevronRight, Search } from 'lucide-vue-next';
import ComboBox from '../components/ComboBox.vue';
import CustomFieldInput from '../components/CustomFieldInput.vue';
import { locale, t } from '../i18n';
import { getProject, getProjectRole, getUser, issuePath, store, workspaceProjects } from '../store';
import type { CustomFieldDef, Issue } from '../types';

const router = useRouter();
const state = computed(() => store.state!);

const filters = reactive({
  q: '',
  projectId: '',
  statusId: '',
  priorityId: '',
  assigneeId: '',
  archive: 'active',
  typeId: '',
  tag: '',
  fieldId: '',
  fieldOperator: 'eq',
});

const wsProjects = computed(() => workspaceProjects());
const en = computed(() => locale.value === 'en');
const scopedProjects = computed(() => wsProjects.value.filter((project) => !filters.projectId || project.id === filters.projectId));
const fieldValue = ref<unknown>(null);
const fields = computed(() => {
  const unique = new Map<string, CustomFieldDef>();
  for (const project of scopedProjects.value) {
    for (const field of project.customFields) {
      if (field.type === 'computed' || (filters.archive === 'active' && field.archived)) continue;
      if (filters.typeId && field.applicableTypeIds.length && !field.applicableTypeIds.includes(filters.typeId)) continue;
      const previous = unique.get(field.id);
      if (!previous) unique.set(field.id, field);
      else if (previous.type === field.type) {
        const options = new Map([...previous.options, ...field.options].map((option) => [option.id, option]));
        unique.set(field.id, { ...previous, options: [...options.values()] });
      }
    }
  }
  return [...unique.values()];
});
const selectedField = computed(() => {
  const field = fields.value.find((item) => item.id === filters.fieldId);
  return field?.type === 'multi_select' ? { ...field, type: 'single_select' } : field;
});
const operatorOptions = computed(() => [
  { value: 'eq', label: en.value ? 'Equals' : 'Равно' },
  ...(['number', 'date'].includes(selectedField.value?.type || '') ? [
    { value: 'gt', label: '>' }, { value: 'gte', label: '≥' }, { value: 'lt', label: '<' }, { value: 'lte', label: '≤' },
  ] : ['string', 'text', 'url'].includes(selectedField.value?.type || '') ? [
    { value: 'contains', label: en.value ? 'Contains' : 'Содержит' },
  ] : []),
]);
const typeOptions = computed(() => [
  { value: '', label: en.value ? 'Any issue type' : 'Любой тип' },
  ...new Map(scopedProjects.value.flatMap((project) => project.issueTypes)
    .filter((type) => filters.archive !== 'active' || !type.archived)
    .map((type) => [type.id, { value: type.id, label: type.name }])).values(),
]);
const tagOptions = computed(() => {
  const projects = new Set(scopedProjects.value.map((project) => project.id));
  const values = new Set(state.value.issues.filter((issue) => projects.has(issue.projectId) &&
    (filters.archive === 'all' || issue.archived === (filters.archive === 'archived')))
    .flatMap((issue) => issue.tags).map((tag) => tag.trim().replace(/^#/, '').trim().toLowerCase()).filter(Boolean));
  return [{ value: '', label: en.value ? 'Any tag' : 'Любой тег' }, ...[...values].sort().map((tag) => ({ value: tag, label: tag }))];
});


const projectOptions = computed(() => [
  { value: '', label: locale.value === 'en' ? 'All projects' : 'Все проекты' },
  ...wsProjects.value.map((p) => ({ value: p.id, label: `${p.key} — ${p.name}` })),
]);

const statusOptions = computed(() => {
  const seen = new Map<string, string>();
  wsProjects.value.forEach((p) => p.statuses.forEach((s) => seen.set(s.id, s.name)));
  return [
    { value: '', label: locale.value === 'en' ? 'Any status' : 'Любой статус' },
    ...Array.from(seen, ([value, label]) => ({ value, label })),
  ];
});

const priorityOptions = computed(() => {
  const seen = new Map<string, string>();
  wsProjects.value.forEach((p) => p.priorities.forEach((pr) => seen.set(pr.id, pr.name)));
  return [
    { value: '', label: locale.value === 'en' ? 'Any priority' : 'Любой приоритет' },
    ...Array.from(seen, ([value, label]) => ({ value, label })),
  ];
});

const assigneeOptions = computed(() => [
  { value: '', label: locale.value === 'en' ? 'Any assignee' : 'Любой исполнитель' },
  { value: '__none', label: t('common.unassigned') },
  ...state.value.users.filter((user) => scopedProjects.value.some((project) => getProjectRole(user.id, project.id) !== null))
    .map((u) => ({ value: u.id, label: u.name })),
]);

const results = ref<Issue[]>([]);
const page = ref(0);
const total = ref(0);
const totalPages = ref(0);
const loading = ref(false);
const failed = ref(false);
const workspaceId = computed(() => store.state?.currentWorkspaceId);
const filterValues = computed(() => {
  const { archive, fieldId, fieldOperator, ...values } = filters;
  return {
    ...values,
    includeArchived: archive === 'all' ? 'true' : '',
    archivedOnly: archive === 'archived' ? 'true' : '',
    fieldId: fieldValue.value == null ? '' : fieldId,
    fieldOperator: fieldValue.value == null ? '' : fieldOperator,
    fieldValue: fieldValue.value == null ? '' : String(fieldValue.value),
  };
});
watch(() => filters.fieldId, () => { fieldValue.value = null; filters.fieldOperator = 'eq'; }, { flush: 'sync' });
watch(fields, (available) => {
  if (filters.fieldId && !available.some((field) => field.id === filters.fieldId)) filters.fieldId = '';
});
watch(() => filters.projectId, () => { filters.typeId = ''; filters.tag = ''; });

watch(workspaceId, () => { filters.projectId = ''; });
watch(filterValues, () => { page.value = 0; });

watch([workspaceId, filterValues, page, () => store.state], ([workspace, values, pageNumber], _, onCleanup) => {
  results.value = [];
  failed.value = false;
  loading.value = Boolean(workspace);
  if (!workspace) return;

  const abort = new AbortController();
  const params = new URLSearchParams({ workspaceId: workspace, page: String(pageNumber) });
  for (const [key, value] of Object.entries(values)) {
    if (key === 'fieldValue' && values.fieldId) params.set(key, value);
    else if (value.trim()) params.set(key, value.trim());
  }

  const timer = window.setTimeout(async () => {
    try {
      const response = await fetch(`/api/ui/issues?${params}`, { credentials: 'include', signal: abort.signal });
      if (!response.ok) throw new Error(String(response.status));
      const data: { items: Issue[]; totalElements: number; totalPages: number } = await response.json();
      if (abort.signal.aborted) return;
      results.value = data.items;
      total.value = data.totalElements;
      totalPages.value = data.totalPages;
      if (page.value >= data.totalPages) page.value = Math.max(0, data.totalPages - 1);
    } catch {
      if (!abort.signal.aborted) failed.value = true;
    } finally {
      if (!abort.signal.aborted) loading.value = false;
    }
  }, 200);
  onCleanup(() => {
    window.clearTimeout(timer);
    abort.abort();
  });
}, { immediate: true });

function statusName(projectId: string, statusId: string) {
  return getProject(projectId)?.statuses.find((s) => s.id === statusId)?.name || statusId;
}

function statusColor(projectId: string, statusId: string) {
  return getProject(projectId)?.statuses.find((s) => s.id === statusId)?.color || '#94a3b8';
}

function priorityName(projectId: string, prioId: string) {
  return getProject(projectId)?.priorities.find((p) => p.id === prioId)?.name || prioId;
}
</script>

<template>
  <section class="search-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Search :size="14" style="color:var(--text-secondary)" />
        <span class="view-title">{{ t('search.title') }}</span>
        <span v-if="!loading && !failed" class="badge mono">{{ total }}</span>
      </div>
    </header>

    <div class="filter-strip">
      <div class="search-row">
        <input
          v-model="filters.q"
          class="input"
          :placeholder="t('search.placeholder')"
          style="flex:1"
        />
      </div>
      <div class="filters-grid">
        <ComboBox v-model="filters.projectId" :options="projectOptions" size="sm" />
        <ComboBox v-model="filters.statusId" :options="statusOptions" size="sm" />
        <ComboBox v-model="filters.priorityId" :options="priorityOptions" size="sm" />
        <ComboBox v-model="filters.assigneeId" :options="assigneeOptions" size="sm" />
        <ComboBox v-model="filters.archive" :options="[
          { value: 'active', label: en ? 'Active' : 'Активные' },
          { value: 'archived', label: en ? 'Archived' : 'Архивные' },
          { value: 'all', label: en ? 'Active and archived' : 'Активные и архивные' },
        ]" size="sm" />
        <ComboBox v-model="filters.typeId" :options="typeOptions" size="sm" />
        <ComboBox v-model="filters.tag" :options="tagOptions" size="sm" />
        <ComboBox v-model="filters.fieldId" :options="[
          { value: '', label: en ? 'Any custom field' : 'Любое пользовательское поле' },
          ...fields.map((field) => ({ value: field.id, label: field.name })),
        ]" size="sm" />
        <template v-if="selectedField">
          <ComboBox v-if="operatorOptions.length > 1" v-model="filters.fieldOperator" :options="operatorOptions" size="sm" />
          <CustomFieldInput :field="selectedField" :model-value="fieldValue" :users="assigneeOptions.filter((option) => option.value && option.value !== '__none')"
            :include-archived="filters.archive !== 'active'" @change="(value) => fieldValue = value" />
        </template>
      </div>
    </div>

    <div class="table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th style="width:92px">{{ t('common.key') }}</th>
            <th>{{ t('modal.issueTitle') }}</th>
            <th style="width:140px">{{ t('common.status') }}</th>
            <th style="width:120px">{{ t('common.priority') }}</th>
            <th style="width:160px">{{ t('common.assignee') }}</th>
            <th style="width:104px">{{ t('board.sortUpdated') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="iss in results"
            :key="iss.id"
            class="data-row"
            :style="iss.cardColor ? { borderLeft: `3px solid ${iss.cardColor}` } : undefined"
            @click="router.push(issuePath(iss.id))"
          >
            <td class="key-cell mono">{{ iss.key }}</td>
            <td style="font-weight:500">{{ iss.title }}</td>
            <td>
              <span class="badge">
                <span class="status-dot" :style="{ background: statusColor(iss.projectId, iss.statusId) }"></span>
                {{ statusName(iss.projectId, iss.statusId) }}
              </span>
            </td>
            <td><span class="badge">{{ priorityName(iss.projectId, iss.priorityId) }}</span></td>
            <td>{{ getUser(iss.assigneeId)?.name || '—' }}</td>
            <td class="mono" style="font-size:11.5px;color:var(--text-muted)">{{ iss.updatedAt.slice(0, 10) }}</td>
          </tr>
        </tbody>
      </table>
      <div v-if="loading" class="empty-state" role="status">{{ t('search.loading') }}</div>
      <div v-else-if="failed" class="empty-state" role="alert">{{ t('search.failed') }}</div>
      <div v-else-if="results.length === 0" class="empty-state">{{ t('search.empty') }}</div>
      <nav v-if="totalPages > 1" class="search-pagination" :aria-label="t('search.title')">
        <button type="button" class="btn btn-ghost" :aria-label="t('search.previous')" :disabled="loading || page === 0" @click="page--">
          <ChevronLeft :size="16" />
        </button>
        <span>{{ page + 1 }} / {{ totalPages }}</span>
        <button type="button" class="btn btn-ghost" :aria-label="t('search.next')" :disabled="loading || page + 1 >= totalPages" @click="page++">
          <ChevronRight :size="16" />
        </button>
      </nav>
    </div>
  </section>
</template>

<style scoped>
.search-pagination {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 12px;
}
</style>
