<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRouter } from 'vue-router';
import { Pencil, Plus, Trash2, X } from 'lucide-vue-next';
import OrderHandle from './OrderHandle.vue';
import { confirmDialog } from '../confirm';
import { locale, t } from '../i18n';
import { canEditProject, mutate, projectPath, pushToast, store } from '../store';
import type { Canvas } from '../types';

const props = defineProps<{ projectId: string }>();

const router = useRouter();
const en = computed(() => locale.value === 'en');
const canvases = computed(() =>
  (store.state?.canvases || [])
    .filter((canvas) => canvas.projectId === props.projectId)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
);
const canEdit = computed(() => canEditProject(props.projectId));
const creating = ref(false);
const newName = ref('');
const edit = ref<{ id: string; name: string } | null>(null);
const saving = ref(false);
const orderBusy = ref(false);
const draggedCanvasId = ref<string | null>(null);
const hoveredCanvas = ref<{ id: string; after: boolean } | null>(null);

async function applyChange(action: () => Promise<void>) {
  if (!canEdit.value || saving.value) return;
  saving.value = true;
  try {
    await action();
  } catch {
    pushToast('error', en.value ? 'Failed to reach server' : 'Не удалось связаться с сервером');
  } finally {
    saving.value = false;
  }
}

function createCanvas() {
  const name = newName.value.trim();
  if (!name) return;
  return applyChange(async () => {
    const { projectId } = props;
    const result = await mutate<{ id: string }>(
      '/api/ui/canvases',
      'POST',
      { projectId, name },
      en.value ? 'Canvas created' : 'Холст создан'
    );
    if (result.ok && result.data?.id) {
      creating.value = false;
      newName.value = '';
      await router.push(projectPath(projectId, `canvases/${result.data.id}`));
    }
  });
}

function startRename(canvas: Canvas) {
  edit.value = { id: canvas.id, name: canvas.name };
}

function cancelRename() {
  if (!saving.value) edit.value = null;
}

function renameCanvas() {
  const draft = edit.value;
  const name = draft?.name.trim();
  if (!draft || !name) return;
  return applyChange(async () => {
    const result = await mutate(
      `/api/ui/canvases/${draft.id}`,
      'PATCH',
      { name },
      en.value ? 'Canvas renamed' : 'Холст переименован'
    );
    if (result.ok) edit.value = null;
  });
}

async function deleteCanvas(canvas: Canvas) {
  if (!canEdit.value || saving.value) return;
  const ok = await confirmDialog({
    title: en.value ? 'Delete canvas' : 'Удаление холста',
    message: en.value ? `Delete canvas "${canvas.name}"?` : `Удалить холст «${canvas.name}»?`,
    confirmLabel: t('common.delete'),
    danger: true,
  });
  if (!ok) return;
  return applyChange(async () => {
    const result = await mutate(
      `/api/ui/canvases/${canvas.id}`,
      'DELETE',
      undefined,
      en.value ? 'Canvas deleted' : 'Холст удалён'
    );
    if (result.ok && edit.value?.id === canvas.id) edit.value = null;
  });
}

async function saveCanvasOrder(ids: string[]) {
  if (!canEdit.value || orderBusy.value) return;
  orderBusy.value = true;
  try {
    await mutate(`/api/ui/projects/${props.projectId}/order`, 'PATCH', { kind: 'CANVASES', itemIds: ids });
  } finally {
    orderBusy.value = false;
  }
}

function moveCanvas(canvasId: string, direction: -1 | 1) {
  const ids = canvases.value.map((c) => c.id);
  const idx = ids.indexOf(canvasId);
  const target = idx + direction;
  if (idx < 0 || target < 0 || target >= ids.length) return;
  ids.splice(idx, 1);
  ids.splice(target, 0, canvasId);
  void saveCanvasOrder(ids);
}

function clearCanvasDrag() {
  draggedCanvasId.value = null;
  hoveredCanvas.value = null;
}

function startCanvasDrag(canvasId: string, event: DragEvent) {
  if (!canEdit.value || orderBusy.value) {
    event.preventDefault();
    return;
  }
  clearCanvasDrag();
  draggedCanvasId.value = canvasId;
  event.dataTransfer?.setData('text/plain', canvasId);
  if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
}

function dropAfter(event: DragEvent) {
  const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
  return event.clientY >= bounds.top + bounds.height / 2;
}

function onCanvasDragOver(targetId: string, event: DragEvent) {
  if (!draggedCanvasId.value) return;
  event.stopPropagation();
  if (draggedCanvasId.value === targetId) {
    hoveredCanvas.value = null;
    return;
  }
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
  hoveredCanvas.value = { id: targetId, after: dropAfter(event) };
}

function onCanvasDragLeave(targetId: string, event: DragEvent) {
  if (
    hoveredCanvas.value?.id !== targetId ||
    (event.relatedTarget instanceof Node && (event.currentTarget as HTMLElement).contains(event.relatedTarget))
  ) {
    return;
  }
  hoveredCanvas.value = null;
}

function onCanvasDrop(targetId: string, event: DragEvent) {
  const fromId = draggedCanvasId.value;
  if (!fromId) return;
  event.stopPropagation();
  event.preventDefault();
  const after = dropAfter(event);
  clearCanvasDrag();
  if (fromId === targetId) return;
  const ids = canvases.value.map((c) => c.id);
  const oldIndex = ids.indexOf(fromId);
  if (oldIndex < 0) return;
  ids.splice(oldIndex, 1);
  const anchor = ids.indexOf(targetId);
  if (anchor < 0) return;
  const insertionIndex = anchor + (after ? 1 : 0);
  if (insertionIndex === oldIndex) return;
  ids.splice(insertionIndex, 0, fromId);
  void saveCanvasOrder(ids);
}
</script>

<template>
  <section class="flat-section">
    <div class="sec-head-line">
      <span class="sec-label">{{ en ? 'Project canvases' : 'Холсты проекта' }} ({{ canvases.length }})</span>
      <button
        v-if="canEdit"
        type="button"
        class="btn btn-sm"
        :class="{ 'btn-primary': !creating }"
        :disabled="saving"
        @click="creating = !creating"
      >
        <Plus v-if="!creating" :size="12" />
        <X v-else :size="12" />
        <span>{{ creating ? t('common.close') : (en ? 'New canvas' : 'Новый холст') }}</span>
      </button>
    </div>

    <form
      v-if="canEdit && creating"
      class="settings-inline-card"
      style="margin-bottom:14px"
      @submit.prevent="createCanvas"
      @keydown.esc.prevent="!saving && (creating = false)"
    >
      <div class="sec-head-line" style="margin-bottom:8px">
        <span class="sec-label">{{ en ? 'New canvas' : 'Новый холст' }}</span>
      </div>
      <div style="display:flex;align-items:flex-end;gap:8px;flex-wrap:wrap;max-width:520px">
        <label class="field-group" style="flex:1;min-width:220px">
          <span class="field-label">{{ en ? 'Canvas name' : 'Название холста' }} <span class="field-required">*</span></span>
          <input v-model="newName" class="input input-sm" required :disabled="saving" :placeholder="en ? 'e.g. Architecture map' : 'Например: Схема архитектуры'" />
        </label>
        <button type="submit" class="btn btn-primary btn-sm" :disabled="saving || !newName.trim()">{{ t('common.create') }}</button>
        <button type="button" class="btn btn-sm" :disabled="saving" @click="creating = false">{{ t('common.cancel') }}</button>
      </div>
    </form>

    <div v-if="canvases.length" class="flat-list">
      <div
        v-for="canvas in canvases"
        :key="canvas.id"
        class="flat-list-row canvas-settings-row"
        :class="{
          'order-dragging': draggedCanvasId === canvas.id,
          'order-before': hoveredCanvas?.id === canvas.id && !hoveredCanvas.after,
          'order-after': hoveredCanvas?.id === canvas.id && hoveredCanvas.after,
        }"
        @dragover="onCanvasDragOver(canvas.id, $event)"
        @dragleave="onCanvasDragLeave(canvas.id, $event)"
        @drop="onCanvasDrop(canvas.id, $event)"
      >
        <OrderHandle
          v-if="canEdit"
          :label="canvas.name"
          :busy="orderBusy"
          @start="(event) => startCanvasDrag(canvas.id, event)"
          @end="clearCanvasDrag"
          @move="(direction) => moveCanvas(canvas.id, direction)"
        />
        <form v-if="canEdit && edit && edit.id === canvas.id" class="canvas-settings-rename" @submit.prevent="renameCanvas" @keydown.esc.prevent="cancelRename">
          <input v-model="edit.name" class="input input-sm" :aria-label="en ? 'Canvas name' : 'Название холста'" required :disabled="saving" />
          <button type="submit" class="btn btn-primary btn-sm" :disabled="saving || !edit.name.trim()">{{ t('common.save') }}</button>
          <button type="button" class="btn btn-sm" :disabled="saving" @click="cancelRename">{{ t('common.cancel') }}</button>
        </form>
        <template v-else>
          <RouterLink :to="projectPath(projectId, `canvases/${canvas.id}`)" class="flat-list-link">
            <span class="flat-list-title">{{ canvas.name }}</span>
          </RouterLink>
          <div v-if="canEdit" style="display:flex;align-items:center;gap:4px">
            <button
              type="button"
              class="btn btn-sm"
              style="padding:0 7px"
              :disabled="saving"
              :title="en ? 'Rename canvas' : 'Переименовать холст'"
              :aria-label="en ? 'Rename canvas' : 'Переименовать холст'"
              @click="startRename(canvas)"
            >
              <Pencil :size="12" />
            </button>
            <button
              type="button"
              class="btn btn-danger btn-sm"
              style="padding:0 6px"
              :disabled="saving"
              :title="en ? 'Delete canvas' : 'Удалить холст'"
              :aria-label="en ? 'Delete canvas' : 'Удалить холст'"
              @click="deleteCanvas(canvas)"
            >
              <Trash2 :size="12" />
            </button>
          </div>
        </template>
      </div>
    </div>
    <div v-else class="empty-state" style="padding:18px 0">
      {{ en ? 'No canvases in this project yet' : 'В проекте пока нет холстов' }}
    </div>
  </section>
</template>
