<script setup lang="ts">
import { computed, nextTick, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Archive, ArrowLeft, Eye, History, ImagePlus, Link2, MessageSquare, Pencil, Plus, Reply, Trash2, X } from 'lucide-vue-next';
import { sendKeepaliveJson, uploadIssueImage } from '../api';
import ComboBox from '../components/ComboBox.vue';
import { confirmDialog } from '../confirm';
import CustomFieldInput from '../components/CustomFieldInput.vue';
import CreateIssueModal from '../components/CreateIssueModal.vue';
import ErrorStateCard from '../components/ErrorStateCard.vue';
import IssueChecklists from '../components/IssueChecklists.vue';
import MarkdownContent from '../components/MarkdownContent.vue';
import RequiredIssueFields from '../components/RequiredIssueFields.vue';
import MentionTextarea from '../components/MentionTextarea.vue';
import type { MissingField } from '../types';
import { locale, t } from '../i18n';
import { CARD_COLOR_PRESETS } from '../utils/slug';
import { evaluateComputedField } from '../utils/computedFields';
import { registerActiveFieldFlusher } from '../utils/flushEdits';
import {
  canAdminProject,
  canEditProject,
  getProject,
  getProjectByRoute,
  getProjectRole,
  getUser,
  issuePath,
  mutate,
  pushToast,
  projectPath,
  store,
} from '../store';

const route = useRoute();
const router = useRouter();

const state = computed(() => store.state!);
const issueRef = computed(() => String(route.params.issueKey || ''));
const directIssue = computed(() => state.value.issues.find((i) => i.id === issueRef.value));
const legacyMatches = computed(() => {
  if (directIssue.value) return [];
  const projectRef = typeof route.query.project === 'string' ? route.query.project : null;
  const scopedProject = projectRef ? getProjectByRoute(projectRef) : null;
  if (projectRef && !scopedProject) return [];
  const key = issueRef.value.toLowerCase();
  return state.value.issues.filter((i) => i.key.toLowerCase() === key && (!scopedProject || i.projectId === scopedProject.id));
});
const issue = computed(() => directIssue.value || (legacyMatches.value.length === 1 ? legacyMatches.value[0] : undefined));
const project = computed(() => (issue.value ? getProject(issue.value.projectId) : undefined));
const canEdit = computed(() => (project.value ? canEditProject(project.value.id) : false));

function issueProjectLabel(projectId: string): string {
  const target = getProject(projectId);
  const workspace = state.value.workspaces.find((item) => item.id === target?.workspaceId);
  return [workspace?.name, target?.name].filter(Boolean).join(' / ');
}

const activeTab = ref<'comments' | 'history'>('comments');
const createSubtaskOpen = ref(false);
const titleDraft = ref('');
const descDraft = ref('');
const editingDesc = ref(false);
const descPreview = ref(false);
const descTextarea = ref<HTMLTextAreaElement>();
const descEditorBox = ref<HTMLElement>();
const descFileInput = ref<HTMLInputElement>();
const descUploading = ref(false);
const commentDraft = ref('');
const commentPreview = ref(false);
const commentFileInput = ref<HTMLInputElement>();
const commentUploading = ref(false);
const editingCommentId = ref<string | null>(null);
const editingCommentDraft = ref('');
const editingCommentPreview = ref(false);
const editingCommentBusy = ref(false);
const editingCommentInput = ref<InstanceType<typeof MentionTextarea>>();
const replyToId = ref<string | null>(null);
const commentInput = ref<InstanceType<typeof MentionTextarea>>();
const commentBusy = ref(false);
const tagDraft = ref('');
const tagBusy = ref(false);
const commentsById = computed(() => new Map(issue.value?.comments.map((comment) => [comment.id, comment])));
const replyTo = computed(() => replyToId.value ? commentsById.value.get(replyToId.value) : undefined);
const linkForm = reactive({ linkTypeId: '', targetIssueId: '' });
const required = ref<{ patch: Record<string, unknown>; fields: MissingField[]; values: Record<string, unknown>; error: string } | null>(null);
watch(() => issue.value?.id, () => {
  required.value = null;
  editingDesc.value = false;
  descPreview.value = false;
  commentDraft.value = '';
  commentPreview.value = false;
  editingCommentId.value = null;
  editingCommentDraft.value = '';
  editingCommentPreview.value = false;
  replyToId.value = null;
  tagDraft.value = '';
});
const parent = computed(() => state.value.issues.find((item) => item.id === issue.value?.parentId));
const parentOptions = computed(() => {
  const current = issue.value;
  const currentProject = project.value;
  const unset = { value: '', label: locale.value === 'en' ? 'No parent' : 'Без родителя' };
  if (!current || !currentProject) return [unset];
  const candidates = state.value.issues.filter((item) => item.projectId === currentProject.id);
  const byId = new Map(candidates.map((item) => [item.id, item]));
  const validTypes = new Set(currentProject.issueTypes.filter((type) => type.allowedChildTypeIds.includes(current.typeId)).map((type) => type.id));
  const options = candidates.filter((candidate) => {
    if (candidate.id === current.parentId) return true;
    if (candidate.archived || !validTypes.has(candidate.typeId)) return false;
    const visited = new Set([current.id]);
    let cursor: typeof candidate | undefined = candidate;
    while (cursor) {
      if (visited.has(cursor.id)) return false;
      visited.add(cursor.id);
      cursor = cursor.parentId ? byId.get(cursor.parentId) : undefined;
    }
    return true;
  });
  return [unset, ...options.map((item) => ({ value: item.id, label: `${item.key}: ${item.title}` }))];
});

const pendingCustomFields = new Map<string, unknown>();
const pendingDueDate = ref<string | null>(null);

watch(
  [() => issue.value?.id, () => issue.value?.title, () => issue.value?.description, () => issue.value?.dueDate],
  ([id, title, description, dueDate], previous) => {
    if (!id) return;
    const changedIssue = id !== previous?.[0];
    if (changedIssue) {
      pendingCustomFields.clear();
      pendingDueDate.value = null;
    } else if (dueDate !== previous?.[3]) {
      pendingDueDate.value = null;
    }
    if (changedIssue || titleDraft.value === previous?.[1]) titleDraft.value = title || '';
    if (changedIssue || descDraft.value === previous?.[2]) descDraft.value = description || '';
    if (changedIssue || !linkForm.linkTypeId || !project.value?.linkTypes.some((lt) => lt.id === linkForm.linkTypeId && !lt.archived)) {
      linkForm.linkTypeId = project.value?.linkTypes.find((lt) => !lt.archived)?.id || '';
    }
  },
  { immediate: true }
);

const subtasks = computed(() =>
  issue.value ? state.value.issues.filter((i) => i.parentId === issue.value!.id) : []
);

const issueLinks = computed(() =>
  issue.value
    ? state.value.links.filter(
        (l) => l.sourceIssueId === issue.value!.id || l.targetIssueId === issue.value!.id
      )
    : []
);

const canCreateSubtask = computed(() => {
  const type = project.value?.issueTypes.find((item) => item.id === issue.value?.typeId);
  return canEdit.value && project.value?.issueTypes.some((item) => !item.archived && type?.allowedChildTypeIds.includes(item.id));
});
const displayedFields = computed(() => {
  const current = issue.value;
  if (!current) return [];
  return (project.value?.customFields || []).filter((field) =>
    (!field.archived && (!field.applicableTypeIds.length || field.applicableTypeIds.includes(current.typeId))) ||
    current.customFields[field.id] != null
  );
});

const statusOptions = computed(() => {
  const current = issue.value;
  const type = project.value?.issueTypes.find((item) => item.id === current?.typeId);
  const targets = new Set(type?.transitions.filter((rule) => rule.fromStatusId === current?.statusId).map((rule) => rule.toStatusId));
  return (project.value?.statuses || [])
    .filter((status) => status.id === current?.statusId || (!status.archived && targets.has(status.id)))
    .map((status) => ({ value: status.id, label: status.name }));
});
const prioOptions = computed(() =>
  (project.value?.priorities || []).filter((p) => !p.archived).map((p) => ({ value: p.id, label: p.name }))
);
const typeOptions = computed(() =>
  (project.value?.issueTypes || []).filter((t) => !t.archived).map((t) => ({ value: t.id, label: t.name }))
);
const projectUsers = computed(() => (state.value.users || [])
  .filter((user) => user.enabled && project.value && getProjectRole(user.id, project.value.id) !== null));
const userOptions = computed(() => projectUsers.value.map((user) => ({ value: user.id, label: user.name })));
const assigneeOptions = computed(() => [{ value: '', label: t('common.unassigned') }, ...userOptions.value]);
const requesterOptions = computed(() => {
  const id = issue.value?.requesterId;
  if (!id || userOptions.value.some((option) => option.value === id)) return userOptions.value;
  return [{ value: id, label: getUser(id)?.name || (locale.value === 'en' ? 'Unavailable user' : 'Недоступный пользователь'), disabled: true }, ...userOptions.value];
});
const linkTypeOptions = computed(() =>
  (project.value?.linkTypes || [])
    .filter((lt) => !lt.archived)
    .map((lt) => ({ value: lt.id, label: lt.forwardLabel }))
);

function resolveLinkLabel(lnk: { linkTypeId: string; sourceIssueId: string }) {
  const sourceIssue = resolveLinkedIssue(lnk.sourceIssueId);
  const sourceProj = sourceIssue ? getProject(sourceIssue.projectId) : project.value;
  const lt =
    sourceProj?.linkTypes.find((item) => item.id === lnk.linkTypeId) ||
    project.value?.linkTypes.find((item) => item.id === lnk.linkTypeId);
  if (!lt) return lnk.linkTypeId;
  if (lnk.sourceIssueId === issue.value?.id) return lt.forwardLabel;
  return lt.symmetric ? lt.forwardLabel : lt.inverseLabel || lt.forwardLabel;
}
const linkTargetOptions = computed(() =>
  state.value.issues
    .filter((i) => issue.value && i.id !== issue.value.id && i.workspaceId === issue.value.workspaceId)
    .map((i) => ({ value: i.id, label: `${i.key}: ${i.title}` }))
);

async function patchIssue(patch: Record<string, unknown>, customPatch: Record<string, unknown> = {}) {
  if (!issue.value) return;
  return mutate(`/api/ui/issues/${issue.value.id}`, 'PATCH', { patch, customPatch });
}

async function applyWithRequirements(patch: Record<string, unknown>, values: Record<string, unknown> = {}) {
  const currentId = issue.value?.id;
  const customIds = new Set(project.value?.customFields.map((field) => field.id));
  const system = Object.fromEntries(Object.entries(values).filter(([id]) => !customIds.has(id)));
  const custom = Object.fromEntries(Object.entries(values).filter(([id]) => customIds.has(id)));
  const response = await patchIssue({ ...patch, ...system }, custom);
  if (currentId !== issue.value?.id) return;
  if (response?.ok) required.value = null;
  else if (response?.missingFields?.length) {
    required.value = { patch, fields: response.missingFields, error: response.error || '', values: { ...values } };
  }
}

function startEditDesc() {
  if (!canEdit.value) return;
  editingDesc.value = true;
  descPreview.value = false;
  nextTick(() => descTextarea.value?.focus());
}

async function finishEditDesc() {
  await saveTitleAndDesc();
  editingDesc.value = false;
  descPreview.value = false;
}

function onDescFocusOut(event: FocusEvent) {
  if (descUploading.value) return;
  const next = event.relatedTarget as Node | null;
  if (next && descEditorBox.value?.contains(next)) return;
  void finishEditDesc();
}

function insertIntoDesc(snippet: string) {
  const el = descTextarea.value;
  if (!el) {
    descDraft.value = descDraft.value ? `${descDraft.value}\n${snippet}` : snippet;
    return;
  }
  const start = el.selectionStart ?? descDraft.value.length;
  const end = el.selectionEnd ?? start;
  descDraft.value = descDraft.value.slice(0, start) + snippet + descDraft.value.slice(end);
  const pos = start + snippet.length;
  nextTick(() => {
    el.focus();
    el.setSelectionRange(pos, pos);
  });
}

async function uploadImagesToTarget(files: File[], target: 'desc' | 'comment' | 'editComment') {
  if (!issue.value || !canEdit.value || !files.length) return;
  const flag = target === 'desc' ? descUploading : commentUploading;
  flag.value = true;
  try {
    const snippets: string[] = [];
    for (const file of files) {
      if (!file.type.startsWith('image/')) {
        pushToast('error', locale.value === 'en' ? 'Only images are supported' : 'Поддерживаются только изображения');
        continue;
      }
      const res = await uploadIssueImage(issue.value.id, file);
      if (res.ok && res.data?.url) {
        const alt = res.data.filename.replace(/[\[\]]/g, '') || 'image';
        snippets.push(`![${alt}](${res.data.url})`);
      } else {
        pushToast('error', res.error || (locale.value === 'en' ? 'Image upload failed' : 'Не удалось загрузить изображение'));
      }
    }
    if (snippets.length) {
      const joined = snippets.join('\n');
      if (target === 'desc') {
        insertIntoDesc(joined);
        await saveTitleAndDesc();
      } else if (target === 'editComment') {
        editingCommentPreview.value = false;
        nextTick(() => editingCommentInput.value?.insertAtCursor(joined));
      } else {
        commentPreview.value = false;
        nextTick(() => commentInput.value?.insertAtCursor(joined));
      }
    }
  } finally {
    flag.value = false;
  }
}

function beginEditComment(cm: { id: string; text: string }) {
  editingCommentId.value = cm.id;
  editingCommentDraft.value = cm.text;
  editingCommentPreview.value = false;
  nextTick(() => editingCommentInput.value?.focus());
}

function cancelEditComment() {
  editingCommentId.value = null;
  editingCommentDraft.value = '';
  editingCommentPreview.value = false;
}

async function saveEditComment() {
  if (!issue.value || !editingCommentId.value || !editingCommentDraft.value.trim() || editingCommentBusy.value) return;
  editingCommentBusy.value = true;
  try {
    const res = await mutate(
      `/api/ui/issues/${issue.value.id}/comments/${editingCommentId.value}`,
      'PATCH',
      { text: editingCommentDraft.value.trim() },
      locale.value === 'en' ? 'Comment updated' : 'Комментарий обновлён'
    );
    if (res.ok) cancelEditComment();
  } finally {
    editingCommentBusy.value = false;
  }
}

function onDescPaste(event: ClipboardEvent) {
  const items = event.clipboardData?.items;
  if (!items) return;
  const images: File[] = [];
  for (const item of Array.from(items)) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const file = item.getAsFile();
      if (file) images.push(file);
    }
  }
  if (images.length) {
    event.preventDefault();
    void uploadImagesToTarget(images, 'desc');
  }
}

function onDescDrop(event: DragEvent) {
  const files = event.dataTransfer?.files;
  if (!files?.length) return;
  const images = Array.from(files).filter((f) => f.type.startsWith('image/'));
  if (images.length) {
    event.preventDefault();
    void uploadImagesToTarget(images, 'desc');
  }
}

function onDescFilePicked(event: Event) {
  const inputEl = event.target as HTMLInputElement;
  const files = Array.from(inputEl.files || []);
  inputEl.value = '';
  if (files.length) void uploadImagesToTarget(files, 'desc');
}

function onCommentFilePicked(event: Event) {
  const inputEl = event.target as HTMLInputElement;
  const files = Array.from(inputEl.files || []);
  inputEl.value = '';
  if (files.length) void uploadImagesToTarget(files, 'comment');
}

async function saveTitleAndDesc() {
  if (!issue.value || !canEdit.value) return;
  const cleanTitle = titleDraft.value.trim();
  const patch: Record<string, unknown> = {};
  if (cleanTitle && cleanTitle !== issue.value.title) patch.title = cleanTitle;
  if (descDraft.value !== issue.value.description) patch.description = descDraft.value;
  if (!Object.keys(patch).length) return;
  if (patch.title !== undefined) issue.value.title = cleanTitle;
  if (patch.description !== undefined) issue.value.description = descDraft.value;
  const result = await patchIssue(patch);
  if (result?.ok) pushToast('success', locale.value === 'en' ? 'Changes saved' : 'Изменения сохранены');
}

function onDueDateInput(val: string) {
  if (!issue.value || !canEdit.value) return;
  pendingDueDate.value = val === (issue.value.dueDate || '') ? null : val;
}

async function onDueDateChange(val: string) {
  pendingDueDate.value = null;
  if (!issue.value || !canEdit.value || val === (issue.value.dueDate || '')) return;
  await patchIssue({ dueDate: val });
}

function onCustomFieldDraft(fieldId: string, value: unknown) {
  if (!issue.value || !canEdit.value) return;
  const current = issue.value.customFields[fieldId] ?? null;
  if (value === current) pendingCustomFields.delete(fieldId);
  else pendingCustomFields.set(fieldId, value);
}

async function onCustomFieldChange(fieldId: string, value: unknown) {
  pendingCustomFields.delete(fieldId);
  if (!issue.value || !canEdit.value) return;
  const current = issue.value.customFields[fieldId] ?? null;
  if (value === current) return;
  issue.value.customFields[fieldId] = value;
  await patchIssue({}, { [fieldId]: value });
}

const unregisterIssueFlusher = registerActiveFieldFlusher(async ({ keepalive }) => {
  const current = issue.value;
  if (!current || !canEdit.value) return;
  const patch: Record<string, unknown> = {};
  const customPatch: Record<string, unknown> = {};

  const cleanTitle = titleDraft.value.trim();
  if (cleanTitle && cleanTitle !== current.title) {
    patch.title = cleanTitle;
    current.title = cleanTitle;
  }
  if (descDraft.value !== current.description) {
    patch.description = descDraft.value;
    current.description = descDraft.value;
  }
  if (pendingDueDate.value !== null && pendingDueDate.value !== (current.dueDate || '')) {
    patch.dueDate = pendingDueDate.value;
    current.dueDate = pendingDueDate.value || null;
  }
  pendingDueDate.value = null;

  for (const [fieldId, value] of pendingCustomFields.entries()) {
    const prev = current.customFields[fieldId] ?? null;
    if (value !== prev) {
      customPatch[fieldId] = value;
      current.customFields[fieldId] = value;
    }
  }
  pendingCustomFields.clear();

  if (!Object.keys(patch).length && !Object.keys(customPatch).length) return;
  const url = `/api/ui/issues/${current.id}`;
  const body = { patch, customPatch };
  if (keepalive) {
    sendKeepaliveJson(url, 'PATCH', body);
  } else {
    await mutate(url, 'PATCH', body);
  }
});

onUnmounted(unregisterIssueFlusher);

function saveTitleOnEnter(event: KeyboardEvent) {
  if (event.isComposing) return;
  event.preventDefault();
  (event.currentTarget as HTMLInputElement).blur();
}

function beginReply(commentId: string) {
  replyToId.value = commentId;
  nextTick(() => commentInput.value?.focus());
}

function jumpToComment(commentId: string) {
  document.getElementById(`comment-${commentId}`)?.focus();
}

function commentExcerpt(text: string) {
  const clean = text.replace(/\s+/g, ' ').trim();
  return clean.length > 150 ? clean.slice(0, 149) + '…' : clean;
}

async function addComment() {
  const currentId = issue.value?.id;
  const text = commentDraft.value.trim();
  if (!currentId || !text || commentBusy.value) return;
  commentBusy.value = true;
  try {
    const res = await mutate(`/api/ui/issues/${currentId}/comments`, 'POST', { text, replyToId: replyToId.value });
    if (res.ok && issue.value?.id === currentId) {
      commentDraft.value = '';
      replyToId.value = null;
    }
  } finally {
    commentBusy.value = false;
  }
}

async function editTags(next: string[]) {
  if (tagBusy.value) return false;
  tagBusy.value = true;
  try {
    return (await patchIssue({ tags: next }))?.ok === true;
  } finally {
    tagBusy.value = false;
  }
}

async function addTags() {
  const current = issue.value;
  if (!current) return;
  const values = tagDraft.value.split(',').map((tag) => tag.trim().replace(/^#/, '').trim().toLowerCase()).filter(Boolean);
  if (!values.length) return;
  const next = [...new Set([...current.tags, ...values])];
  if ((next.length === current.tags.length || await editTags(next)) && issue.value?.id === current.id) tagDraft.value = '';
}

function removeTag(tag: string) {
  if (issue.value) void editTags(issue.value.tags.filter((value) => value !== tag));
}

async function addLink() {
  if (!issue.value || !linkForm.targetIssueId || !linkForm.linkTypeId) return;
  const res = await mutate(
    `/api/ui/issues/${issue.value.id}/links`,
    'POST',
    { targetIssueId: linkForm.targetIssueId, linkTypeId: linkForm.linkTypeId },
    'Связь добавлена'
  );
  if (res.ok) linkForm.targetIssueId = '';
}

async function removeLink(linkId: string) {
  await mutate(`/api/ui/links/${linkId}`, 'DELETE', undefined, 'Связь удалена');
}

async function deleteIssue() {
  if (!issue.value || !project.value) return;
  if (!(await confirmDialog(`Удалить задачу ${issue.value.key} «${issue.value.title}»?`))) return;
  const projId = project.value.id;
  const res = await mutate(`/api/ui/issues/${issue.value.id}`, 'DELETE', undefined, 'Задача удалена');
  if (res.ok) {
    const brd = state.value.boards.find((b) => b.projectId === projId);
    router.push(projectPath(projId, brd ? `boards/${brd.id}` : 'boards'));
  }
}

async function deleteComment(commentId: string) {
  if (!issue.value) return;
  if (!(await confirmDialog('Удалить комментарий?'))) return;
  await mutate(`/api/ui/issues/${issue.value.id}/comments/${commentId}`, 'DELETE', undefined, 'Комментарий удалён');
}

async function copyUrl() {
  if (!issue.value) return;
  const url = new URL(issuePath(issue.value.id), window.location.origin).href;
  try {
    await navigator.clipboard.writeText(url);
    pushToast('success', 'Ссылка скопирована', url);
  } catch {
    pushToast('info', 'Постоянная ссылка', url);
  }
}

function resolveLinkedIssue(otherId: string) {
  return state.value.issues.find((i) => i.id === otherId);
}
</script>

<template>
  <section v-if="issue && project" class="issue-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <button type="button" class="btn btn-ghost btn-sm" @click="router.back()">
          <ArrowLeft :size="13" />
        </button>
        <span class="mono" style="font-weight:600;color:var(--text-secondary)">{{ issue.key }}</span>
        <span v-if="issue.archived" class="badge badge-warning">В архиве</span>
      </div>
      <div class="topbar-right">
        <button type="button" class="btn btn-sm" @click="copyUrl">
          <Link2 :size="12" />
          <span>Ссылка</span>
        </button>
        <button
          v-if="canEdit"
          type="button"
          class="btn btn-sm"
          @click="patchIssue({ archived: !issue.archived })"
        >
          <Archive :size="12" />
          <span>{{ issue.archived ? 'Восстановить' : 'В архив' }}</span>
        </button>
        <button
          v-if="canEdit"
          type="button"
          class="btn btn-danger btn-sm"
          @click="deleteIssue"
        >
          <Trash2 :size="12" />
          <span>Удалить</span>
        </button>
      </div>
    </header>

    <div class="issue-split">
      <!-- Left Main Content -->
      <div class="issue-main">
        <div class="issue-block">
          <input
            v-model="titleDraft"
            class="issue-title-input"
            :disabled="!canEdit"
            @blur="saveTitleAndDesc"
            @keydown.enter="saveTitleOnEnter"
          />
          <div v-if="!editingDesc" class="issue-desc-view" :class="{ 'is-editable': canEdit }" @click="startEditDesc">
            <MarkdownContent
              :source="descDraft"
              :placeholder="canEdit ? (locale === 'en' ? 'Click to add description (Markdown and images supported)...' : 'Нажмите, чтобы добавить описание (поддерживается Markdown и картинки)...') : (locale === 'en' ? 'No description' : 'Нет описания')"
            />
            <button
              v-if="canEdit"
              type="button"
              class="btn btn-ghost btn-sm issue-desc-edit-btn"
              :title="locale === 'en' ? 'Edit description' : 'Редактировать описание'"
              @click.stop="startEditDesc"
            >
              <Pencil :size="12" />
            </button>
          </div>
          <div v-else ref="descEditorBox" class="md-editor-box" style="margin-top:8px" @focusout="onDescFocusOut">
            <div class="md-editor-bar">
              <div class="md-editor-tabs">
                <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': !descPreview }" @click="descPreview = false; nextTick(() => descTextarea?.focus())">
                  <Pencil :size="12" />
                  <span>{{ locale === 'en' ? 'Write' : 'Редактор' }}</span>
                </button>
                <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': descPreview }" @click="descPreview = true">
                  <Eye :size="12" />
                  <span>{{ locale === 'en' ? 'Preview' : 'Просмотр' }}</span>
                </button>
              </div>
              <div class="md-editor-actions">
                <input
                  ref="descFileInput"
                  type="file"
                  accept="image/png,image/jpeg,image/gif,image/webp"
                  multiple
                  style="display:none"
                  @change="onDescFilePicked"
                />
                <button
                  type="button"
                  class="btn btn-ghost btn-sm"
                  :disabled="descUploading"
                  :title="locale === 'en' ? 'Attach image (or paste/drop)' : 'Прикрепить изображение (или вставьте Ctrl+V)'"
                  @click="descFileInput?.click()"
                >
                  <ImagePlus :size="12" />
                  <span>{{ descUploading ? (locale === 'en' ? 'Uploading...' : 'Загрузка...') : (locale === 'en' ? 'Image' : 'Картинка') }}</span>
                </button>
                <button type="button" class="btn btn-sm" @click="finishEditDesc">
                  {{ locale === 'en' ? 'Done' : 'Готово' }}
                </button>
              </div>
            </div>
            <textarea
              v-if="!descPreview"
              ref="descTextarea"
              v-model="descDraft"
              class="textarea md-editor-textarea"
              rows="6"
              :placeholder="locale === 'en' ? 'Issue description (Markdown, paste or drop images)...' : 'Описание задачи (поддерживается Markdown, вставка и перетаскивание картинок)...'"
              @paste="onDescPaste"
              @dragover.prevent
              @drop="onDescDrop"
            ></textarea>
            <div v-else class="md-preview-box">
              <MarkdownContent :source="descDraft" :placeholder="locale === 'en' ? 'Nothing to preview' : 'Нечего предпросматривать'" />
            </div>
          </div>
        </div>

        <div v-if="canEdit || issue.checklists?.length" class="issue-block">
          <IssueChecklists :issue="issue" :editable="canEdit" />
        </div>

        <div class="issue-block">
          <div class="sec-head-line"><span class="sec-label">{{ locale === 'en' ? 'Parent' : 'Родитель' }}</span></div>
          <RouterLink v-if="parent" :to="issuePath(parent.id)">{{ parent.key }} · {{ parent.title }}</RouterLink>
          <span v-else-if="!canEdit">{{ locale === 'en' ? 'No parent' : 'Без родителя' }}</span>
          <ComboBox v-if="canEdit" :model-value="issue.parentId || ''" :options="parentOptions" size="sm"
            @change="(id) => applyWithRequirements({ parentId: id || null })" />
        </div>

        <!-- Subtasks -->
        <div class="issue-block">
          <div class="sec-head-line">
            <span class="sec-label">Подзадачи ({{ subtasks.length }})</span>
            <button v-if="canCreateSubtask" type="button" class="btn btn-sm" @click="createSubtaskOpen = true">
              <Plus :size="12" />
              <span>Подзадача</span>
            </button>
          </div>
          <div v-for="sub in subtasks" :key="sub.id" class="sub-item-row" @click="router.push(issuePath(sub.id))">
            <span class="mono" style="color:var(--text-secondary);font-weight:600">{{ sub.key }}</span>
            <span style="flex:1">{{ sub.title }}</span>
            <span class="badge">{{ project.statuses.find((s) => s.id === sub.statusId)?.name }}</span>
          </div>
        </div>

        <!-- Links -->
        <div class="issue-block">
          <div class="sec-head-line"><span class="sec-label">Связи ({{ issueLinks.length }})</span></div>
          <div v-for="lnk in issueLinks" :key="lnk.id" class="sub-item-row">
            <span class="badge">
              {{ resolveLinkLabel(lnk) }}
            </span>
            <RouterLink
              v-if="resolveLinkedIssue(lnk.sourceIssueId === issue.id ? lnk.targetIssueId : lnk.sourceIssueId)"
              :to="issuePath(lnk.sourceIssueId === issue.id ? lnk.targetIssueId : lnk.sourceIssueId)"
              style="flex:1;font-weight:500"
            >
              <span class="mono" style="margin-right:6px;color:var(--text-secondary)">
                {{ resolveLinkedIssue(lnk.sourceIssueId === issue.id ? lnk.targetIssueId : lnk.sourceIssueId)!.key }}
              </span>
              {{ resolveLinkedIssue(lnk.sourceIssueId === issue.id ? lnk.targetIssueId : lnk.sourceIssueId)!.title }}
            </RouterLink>
            <button v-if="canEditProject(resolveLinkedIssue(lnk.sourceIssueId)?.projectId || '')" type="button" class="btn btn-ghost btn-sm" @click="removeLink(lnk.id)">
              <Trash2 :size="12" />
            </button>
          </div>
          <form v-if="canEdit" style="display:flex;gap:6px;margin-top:8px" @submit.prevent="addLink">
            <div style="width:150px">
              <ComboBox v-model="linkForm.linkTypeId" :options="linkTypeOptions" size="sm" />
            </div>
            <div style="flex:1">
              <ComboBox v-model="linkForm.targetIssueId" :options="linkTargetOptions" placeholder="Выбрать задачу..." size="sm" />
            </div>
            <button type="submit" class="btn btn-sm">Связать</button>
          </form>
        </div>

        <!-- Comments & History -->
        <div class="issue-block">
          <div class="sub-tabs" role="group" aria-label="Обсуждение и история задачи">
            <button
              type="button"
              class="sub-tab"
              :class="{ active: activeTab === 'comments' }"
              :aria-pressed="activeTab === 'comments'"
              @click="activeTab = 'comments'"
            >
              <MessageSquare :size="12" />
              <span>Комментарии</span>
              <span class="sub-tab-count">{{ issue.comments.length }}</span>
            </button>
            <button
              type="button"
              class="sub-tab"
              :class="{ active: activeTab === 'history' }"
              :aria-pressed="activeTab === 'history'"
              @click="activeTab = 'history'"
            >
              <History :size="12" />
              <span>История</span>
              <span class="sub-tab-count">{{ issue.history.length }}</span>
            </button>
          </div>

          <template v-if="activeTab === 'comments'">
            <div v-for="cm in issue.comments" :id="`comment-${cm.id}`" :key="cm.id" class="comment-row" tabindex="-1">
              <div style="display:flex;align-items:center;justify-content:space-between;font-size:12px">
                <span style="font-weight:600">{{ getUser(cm.authorId)?.name || cm.authorId }}</span>
                <div style="display:flex;align-items:center;gap:6px">
                  <span class="mono" style="color:var(--text-muted);font-size:11px">{{ cm.createdAt.slice(0, 16).replace('T', ' ') }}</span>
                  <button v-if="canEdit" type="button" class="btn btn-ghost btn-sm" @click="beginReply(cm.id)">
                    <Reply :size="12" />{{ locale === 'en' ? 'Reply' : 'Ответить' }}
                  </button>
                  <button
                    v-if="canEdit && (cm.authorId === state.currentUser.id || canAdminProject(project.id))"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    style="height:20px;padding:0 4px"
                    :title="locale === 'en' ? 'Edit comment' : 'Редактировать комментарий'"
                    @click="beginEditComment(cm)"
                  >
                    <Pencil :size="11" />
                  </button>
                  <button
                    v-if="canEdit && (cm.authorId === state.currentUser.id || canAdminProject(project.id))"
                    type="button"
                    class="btn btn-ghost btn-sm"
                    style="height:20px;padding:0 4px"
                    title="Удалить комментарий"
                    @click="deleteComment(cm.id)"
                  >
                    <Trash2 :size="11" />
                  </button>
                </div>
              </div>
              <template v-if="cm.replyToId">
                <button v-if="commentsById.has(cm.replyToId)" type="button" class="comment-quote"
                  @click="jumpToComment(cm.replyToId)">
                  <strong>{{ getUser(commentsById.get(cm.replyToId)?.authorId)?.name || (locale === 'en' ? 'Original comment' : 'Исходный комментарий') }}</strong>
                  <span>{{ commentExcerpt(commentsById.get(cm.replyToId)!.text) }}</span>
                </button>
                <span v-else class="comment-quote">{{ locale === 'en' ? 'Original comment is unavailable' : 'Исходный комментарий недоступен' }}</span>
              </template>
              <form
                v-if="editingCommentId === cm.id"
                style="margin-top:6px;display:flex;flex-direction:column;gap:6px"
                @submit.prevent="saveEditComment"
                @keydown.esc.prevent="cancelEditComment"
              >
                <div class="md-editor-bar">
                  <div class="md-editor-tabs">
                    <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': !editingCommentPreview }" @click="editingCommentPreview = false">
                      <Pencil :size="12" />
                      <span>{{ locale === 'en' ? 'Write' : 'Редактор' }}</span>
                    </button>
                    <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': editingCommentPreview }" @click="editingCommentPreview = true">
                      <Eye :size="12" />
                      <span>{{ locale === 'en' ? 'Preview' : 'Просмотр' }}</span>
                    </button>
                  </div>
                </div>
                <MentionTextarea
                  v-if="!editingCommentPreview"
                  ref="editingCommentInput"
                  v-model="editingCommentDraft"
                  :users="projectUsers"
                  :placeholder="locale === 'en' ? 'Edit comment...' : 'Редактировать комментарий...'"
                  @files="(files) => uploadImagesToTarget(files, 'editComment')"
                />
                <div v-else class="md-preview-box">
                  <MarkdownContent :source="editingCommentDraft" :placeholder="locale === 'en' ? 'Nothing to preview' : 'Нечего предпросматривать'" />
                </div>
                <div class="form-actions">
                  <button type="button" class="btn btn-sm" :disabled="editingCommentBusy" @click="cancelEditComment">{{ t('common.cancel') }}</button>
                  <button type="submit" class="btn btn-primary btn-sm" :disabled="editingCommentBusy || !editingCommentDraft.trim()">{{ t('common.save') }}</button>
                </div>
              </form>
              <div v-else class="comment-body">
                <MarkdownContent :source="cm.text" />
              </div>
            </div>

            <form v-if="canEdit" style="margin-top:10px;display:flex;flex-direction:column;gap:6px" @submit.prevent="addComment">
              <div v-if="replyToId" class="comment-reply-draft">
                <div class="comment-quote">
                  <strong>{{ locale === 'en' ? 'Replying to' : 'Ответ на комментарий' }}<template v-if="replyTo"> · {{ getUser(replyTo.authorId)?.name }}</template></strong>
                  <span>{{ replyTo ? commentExcerpt(replyTo.text) : (locale === 'en' ? 'Original comment is unavailable' : 'Исходный комментарий недоступен') }}</span>
                </div>
                <button type="button" class="btn btn-ghost btn-sm" :aria-label="locale === 'en' ? 'Cancel reply' : 'Отменить ответ'" @click="replyToId = null">
                  <X :size="12" />
                </button>
              </div>
              <div class="md-editor-bar">
                <div class="md-editor-tabs">
                  <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': !commentPreview }" @click="commentPreview = false">
                    <Pencil :size="12" />
                    <span>{{ locale === 'en' ? 'Write' : 'Редактор' }}</span>
                  </button>
                  <button type="button" class="btn btn-ghost btn-sm" :class="{ 'is-active': commentPreview }" @click="commentPreview = true">
                    <Eye :size="12" />
                    <span>{{ locale === 'en' ? 'Preview' : 'Просмотр' }}</span>
                  </button>
                </div>
                <div class="md-editor-actions">
                  <input
                    ref="commentFileInput"
                    type="file"
                    accept="image/png,image/jpeg,image/gif,image/webp"
                    multiple
                    style="display:none"
                    @change="onCommentFilePicked"
                  />
                  <button
                    type="button"
                    class="btn btn-ghost btn-sm"
                    :disabled="commentUploading"
                    :title="locale === 'en' ? 'Attach image (or paste/drop)' : 'Прикрепить изображение (или вставьте Ctrl+V)'"
                    @click="commentFileInput?.click()"
                  >
                    <ImagePlus :size="12" />
                    <span>{{ commentUploading ? (locale === 'en' ? 'Uploading...' : 'Загрузка...') : (locale === 'en' ? 'Image' : 'Картинка') }}</span>
                  </button>
                </div>
              </div>
              <MentionTextarea
                v-if="!commentPreview"
                ref="commentInput"
                v-model="commentDraft"
                :users="projectUsers"
                :placeholder="locale === 'en' ? 'Write a comment… Markdown, @mentions, paste/drop images' : 'Написать комментарий… Markdown, @упоминания, вставка/перетаскивание картинок'"
                @files="(files) => uploadImagesToTarget(files, 'comment')"
              />
              <div v-else class="md-preview-box">
                <MarkdownContent :source="commentDraft" :placeholder="locale === 'en' ? 'Nothing to preview' : 'Нечего предпросматривать'" />
              </div>
              <div>
                <button type="submit" class="btn btn-primary btn-sm" :disabled="commentBusy || !commentDraft.trim() || (!!replyToId && !replyTo)">{{ locale === 'en' ? 'Send' : 'Отправить' }}</button>
              </div>
            </form>
          </template>

          <template v-else>
            <div v-for="h in issue.history" :key="h.id" class="history-item">
              <span class="badge mono">{{ h.source }}</span>
              <span style="font-weight:500">{{ getUser(h.actorId)?.name || h.actorId }}</span>
              <span style="color:var(--text-secondary)">{{ h.fieldLabel }}:</span>
              <span v-if="h.oldValue" style="text-decoration:line-through;color:var(--text-muted)">{{ h.oldValue }}</span>
              <span v-if="h.oldValue">→</span>
              <span>{{ h.newValue }}</span>
              <span class="mono" style="margin-left:auto;color:var(--text-muted);font-size:11px">
                {{ h.timestamp.slice(0, 16).replace('T', ' ') }}
              </span>
            </div>
          </template>
        </div>
      </div>

      <!-- Right Inspector Pane -->
      <aside class="inspector-pane">
        <div class="inspector-group">
          <div class="inspector-head">Параметры</div>
          <div class="prop-row">
            <span class="prop-label">Статус</span>
            <ComboBox
              :model-value="issue.statusId"
              :options="statusOptions"
              size="sm"
              :disabled="!canEdit"
              @change="(v) => applyWithRequirements({ statusId: v })"
            />
          </div>
          <div class="prop-row">
            <span class="prop-label">Приоритет</span>
            <ComboBox
              :model-value="issue.priorityId"
              :options="prioOptions"
              size="sm"
              :disabled="!canEdit"
              @change="(v) => patchIssue({ priorityId: v })"
            />
          </div>
          <div class="prop-row">
            <span class="prop-label">Тип</span>
            <ComboBox
              :model-value="issue.typeId"
              :options="typeOptions"
              size="sm"
              :disabled="!canEdit"
              @change="(v) => applyWithRequirements({ typeId: v })"
            />
          </div>
          <div class="prop-row">
            <span class="prop-label">Исполнитель</span>
            <ComboBox
              :model-value="issue.assigneeId || ''"
              :options="assigneeOptions"
              size="sm"
              :disabled="!canEdit"
              @change="(v) => patchIssue({ assigneeId: v })"
            />
          </div>
          <div class="prop-row">
            <span class="prop-label">{{ locale === 'en' ? 'Requester' : 'Инициатор' }}</span>
            <ComboBox :model-value="issue.requesterId" :options="requesterOptions" size="sm" :disabled="!canEdit"
              @change="(id) => patchIssue({ requesterId: id })" />
          </div>
          <div class="prop-row">
            <span class="prop-label">{{ t('common.dueDate') }}</span>
            <input
              type="date"
              class="input input-sm"
              :value="pendingDueDate ?? (issue.dueDate || '')"
              :disabled="!canEdit"
              @input="(e) => onDueDateInput((e.target as HTMLInputElement).value)"
              @change="(e) => onDueDateChange((e.target as HTMLInputElement).value)"
            />
          </div>
          <div class="prop-row">
            <span class="prop-label">{{ t('issue.cardColor') }}</span>
            <div class="color-swatches">
              <button
                type="button"
                class="color-swatch color-swatch-none"
                :class="{ active: !issue.cardColor }"
                :disabled="!canEdit"
                :title="t('modal.cardColorNone')"
                @click="patchIssue({ cardColor: null })"
              >
                ×
              </button>
              <button
                v-for="preset in CARD_COLOR_PRESETS"
                :key="preset.value"
                type="button"
                class="color-swatch"
                :class="{ active: issue.cardColor === preset.value }"
                :style="{ background: preset.value }"
                :disabled="!canEdit"
                :title="locale === 'en' ? preset.labelEn : preset.labelRu"
                @click="patchIssue({ cardColor: preset.value })"
              ></button>
            </div>
          </div>
        </div>

        <div class="inspector-group">
          <div class="inspector-head">{{ t('common.tags') }}</div>
          <div class="issue-tags">
            <span v-for="tag in issue.tags" :key="tag" class="badge mono issue-tag">
              #{{ tag }}
              <button v-if="canEdit" type="button" :disabled="tagBusy" :aria-label="locale === 'en' ? `Remove tag ${tag}` : `Удалить тег ${tag}`" @click="removeTag(tag)">
                <X :size="11" />
              </button>
            </span>
            <span v-if="!canEdit && !issue.tags.length" class="prop-label">—</span>
          </div>
          <form v-if="canEdit" class="issue-tag-form" @submit.prevent="addTags">
            <input v-model="tagDraft" class="input input-sm" :placeholder="locale === 'en' ? 'Add tags' : 'Добавить теги'" :aria-label="t('common.tags')" />
            <button type="submit" class="btn btn-sm" :disabled="tagBusy || !tagDraft.trim()" :aria-label="locale === 'en' ? 'Add tag' : 'Добавить тег'"><Plus :size="12" /></button>
          </form>
        </div>

        <div class="inspector-group">
          <div class="inspector-head">Пользовательские поля</div>
          <div v-for="cf in displayedFields" :key="cf.id" class="prop-row">
            <span class="prop-label" :title="cf.name">{{ cf.name }}</span>
            <div v-if="cf.type === 'computed'" style="display:flex;align-items:center;gap:6px;min-height:24px">
              <span v-if="evaluateComputedField(issue, cf)" class="badge badge-accent mono">
                {{ evaluateComputedField(issue, cf) }}
              </span>
              <span v-else style="font-size:12px;color:var(--text-muted)">—</span>
              <span class="mono" style="font-size:10px;color:var(--text-muted)" :title="cf.pattern || ''">RegExp</span>
            </div>
            <CustomFieldInput
              v-else
              commit-on-change
              :field="cf"
              :model-value="issue.customFields[cf.id]"
              :disabled="!canEdit || cf.archived || (cf.applicableTypeIds.length > 0 && !cf.applicableTypeIds.includes(issue.typeId))"
              :users="assigneeOptions.filter((option) => option.value)"
              @draft="(value) => onCustomFieldDraft(cf.id, value)"
              @change="(value) => onCustomFieldChange(cf.id, value)"
            />
          </div>
        </div>

        <div class="inspector-group">
          <div class="inspector-head">Аудит</div>
          <div class="audit-row">
            <span>Автор</span>
            <span>{{ getUser(issue.authorId)?.name || issue.authorId }}</span>
          </div>
          <div class="audit-row">
            <span>Создана</span>
            <span class="mono">{{ issue.createdAt.slice(0, 10) }}</span>
          </div>
          <div class="audit-row">
            <span>Обновлена</span>
            <span class="mono">{{ issue.updatedAt.slice(0, 10) }}</span>
          </div>
        </div>
      </aside>
    </div>

    <RequiredIssueFields v-if="required" :project="project" :fields="required.fields" :error="required.error" :values="required.values"
      @change="(id, value) => { if (required) required.values[id] = value; }" @close="required = null"
      @submit="required && applyWithRequirements(required.patch, required.values)" />

    <CreateIssueModal
      :open="createSubtaskOpen"
      :project-id="project.id"
      :parent-id="issue.id"
      @close="createSubtaskOpen = false"
    />
  </section>

  <section v-else-if="legacyMatches.length > 1" class="empty-state">
    <p>{{ locale === 'en' ? 'This key matches multiple tasks. Select the project.' : 'Ключ совпадает у нескольких задач. Выберите проект.' }}</p>
    <div class="flat-list">
      <RouterLink v-for="match in legacyMatches" :key="match.id" :to="issuePath(match.id)" class="flat-list-row">
        <span>{{ issueProjectLabel(match.projectId) }}</span>
        <span class="mono">{{ match.key }}</span>
        <span>{{ match.title }}</span>
      </RouterLink>
    </div>
  </section>
  <ErrorStateCard
    v-else
    :code="404"
    :title="locale === 'en' ? 'Task not found' : 'Задача не найдена'"
    :description="locale === 'en' ? 'The task does not exist, was deleted, or you do not have access to its project.' : 'Задача не существует, была удалена или у вас нет доступа к её проекту.'"
  />
</template>

<style scoped>
.comment-quote { display: grid; gap: 2px; padding: 5px 8px; margin-top: 4px; background: var(--bg-workbench);
  border: 0; border-left: 2px solid var(--accent); border-radius: var(--radius-sm); text-align: left;
  color: var(--text-secondary); font-size: var(--text-label); overflow-wrap: anywhere; }
button.comment-quote { cursor: pointer; }
.comment-row:focus { outline: 1px solid var(--accent); outline-offset: 3px; }
.comment-reply-draft { display: flex; align-items: flex-start; gap: 6px; }
.comment-reply-draft .comment-quote { flex: 1; }
.issue-tags { display: flex; flex-wrap: wrap; gap: 5px; }
.issue-tag { white-space: normal; overflow-wrap: anywhere; }
.issue-tag button { display: inline-flex; padding: 2px; border: 0; background: transparent; color: inherit; cursor: pointer; }
.issue-tag-form { display: flex; gap: 5px; margin-top: 6px; }
.issue-tag-form .input { flex: 1; min-width: 0; }
</style>
