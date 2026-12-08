<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  ArrowUpRight,
  Check,
  LayoutGrid,
  Minus,
  Pencil,
  Plus,
  StickyNote,
  Trash2,
  Workflow,
  X,
} from 'lucide-vue-next';
import { sendKeepaliveJson } from '../api';
import ComboBox from '../components/ComboBox.vue';
import CreateIssueModal from '../components/CreateIssueModal.vue';
import { t } from '../i18n';
import { canEditProject, getProjectByRoute, issuePath, mutate, projectPath, store } from '../store';
import { registerActiveFieldFlusher } from '../utils/flushEdits';
import type { CanvasNode } from '../types';

const route = useRoute();
const router = useRouter();

const state = computed(() => store.state!);
const project = computed(() => getProjectByRoute(String(route.params.projectSlug || '')));
const projectId = computed(() => project.value?.id || '');
const projectCanvases = computed(() =>
  state.value.canvases
    .filter((c) => c.projectId === projectId.value)
    .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0))
);
const canvas = computed(() => {
  const cid = route.params.canvasId ? String(route.params.canvasId) : '';
  return projectCanvases.value.find((c) => c.id === cid) || projectCanvases.value[0];
});
const canEdit = computed(() => (project.value ? canEditProject(project.value.id) : false));

type PortSide = 'top' | 'right' | 'bottom' | 'left';
const PORT_SIDES: PortSide[] = ['top', 'right', 'bottom', 'left'];
const SNAP_RADIUS_PX = 14;

const zoom = ref(1);
const pan = reactive({ x: 24, y: 24 });
const viewportRef = ref<HTMLElement | null>(null);
const nodeElMap = new Map<string, HTMLElement>();
const nodeSizes = reactive<Record<string, { w: number; h: number }>>({});
const edgePortMap = reactive<Record<string, { sourcePort: PortSide; targetPort: PortSide }>>({});

function setNodeEl(nodeId: string, el: unknown) {
  if (el instanceof HTMLElement) {
    nodeElMap.set(nodeId, el);
    measureNode(nodeId, el);
  } else {
    nodeElMap.delete(nodeId);
  }
}

function measureNode(nodeId: string, el?: HTMLElement) {
  const target = el || nodeElMap.get(nodeId);
  if (!target) return;
  const w = target.offsetWidth;
  const h = target.offsetHeight;
  if (w > 0 && h > 0 && (nodeSizes[nodeId]?.w !== w || nodeSizes[nodeId]?.h !== h)) {
    nodeSizes[nodeId] = { w, h };
  }
}

function measureAllNodes() {
  for (const [id, el] of nodeElMap.entries()) measureNode(id, el);
}

const connectingDrag = ref<{
  sourceId: string;
  sourcePort: PortSide;
  startX: number;
  startY: number;
  curX: number;
  curY: number;
  snappedTarget: { nodeId: string; port: PortSide; x: number; y: number } | null;
} | null>(null);
const selectedEdgeId = ref<string | null>(null);
const edgeLabelDraft = ref('');
const promoteLinkTypeId = ref('');
const conflictMsg = ref('');

const convertTarget = ref<{ canvasId: string; nodeId: string; text: string } | null>(null);
const addTaskIssueId = ref('');
const taskRename = ref<{ nodeId: string; issueId: string; title: string; saving: boolean; error: string } | null>(null);
const pendingNodeEdits = new Map<
  string,
  { canvasId: string; nodeId: string; field: 'text' | 'title'; value: string; expectedVersion: number }
>();

function trackNodeTextInput(node: CanvasNode, field: 'text' | 'title', val: string) {
  if (!canvas.value || !canEdit.value) return;
  const orig = field === 'text' ? node.text || '' : node.title || '';
  const key = `${node.id}:${field}`;
  if (val === orig) {
    pendingNodeEdits.delete(key);
  } else {
    pendingNodeEdits.set(key, {
      canvasId: canvas.value.id,
      nodeId: node.id,
      field,
      value: val,
      expectedVersion: node.version,
    });
  }
}

const vFocusTitle = {
  mounted(input: HTMLInputElement) {
    input.focus();
    input.select();
  },
};

const projectIssueOptions = computed(() => [
  { value: '', label: 'Добавить задачу на холст...' },
  ...state.value.issues
    .filter((i) => i.projectId === projectId.value && !i.archived)
    .map((i) => ({ value: i.id, label: `${i.key}: ${i.title}` })),
]);

const linkTypeOptions = computed(() =>
  (project.value?.linkTypes || [])
    .filter((lt) => !lt.archived)
    .map((lt) => ({ value: lt.id, label: lt.forwardLabel }))
);

const selectedEdge = computed(() =>
  canvas.value?.edges.find((e) => e.id === selectedEdgeId.value) || null
);

function selectEdge(edgeId: string) {
  selectedEdgeId.value = edgeId;
  const edge = canvas.value?.edges.find((e) => e.id === edgeId);
  if (edge) {
    edgeLabelDraft.value = edge.label;
    promoteLinkTypeId.value = project.value?.linkTypes.find((lt) => !lt.archived)?.id || '';
  }
}


watch(
  () => [canvas.value?.id, canvas.value?.nodes.length],
  () => {
    taskRename.value = null;
    nextTick(measureAllNodes);
  },
  { immediate: true }
);

onMounted(() => {
  nextTick(measureAllNodes);
});

// Glued background dot-grid that moves and scales with the canvas stage
const viewportGridStyle = computed(() => {
  const step = 20 * zoom.value;
  return {
    backgroundPosition: `${pan.x}px ${pan.y}px`,
    backgroundSize: `${step}px ${step}px`,
  };
});

// Node dragging & resizing
let draggingNode: { node: CanvasNode; startX: number; startY: number; origX: number; origY: number } | null = null;
let resizingNode: {
  node: CanvasNode;
  startX: number;
  startY: number;
  origW: number;
  origH: number;
  minW: number;
  minH: number;
} | null = null;
let panning: { startX: number; startY: number; origX: number; origY: number } | null = null;

function onViewportMouseDown(e: MouseEvent) {
  if ((e.target as HTMLElement).closest('.cv-node, .canvas-zoom-bar, .edge-inspector')) return;
  panning = { startX: e.clientX, startY: e.clientY, origX: pan.x, origY: pan.y };
  window.addEventListener('mousemove', onMouseMove);
  window.addEventListener('mouseup', onMouseUp);
}

function onViewportWheel(e: WheelEvent) {
  const vp = e.currentTarget as HTMLElement;
  if (e.ctrlKey || e.metaKey) {
    const rect = vp.getBoundingClientRect();
    const cx = e.clientX - rect.left;
    const cy = e.clientY - rect.top;
    const factor = e.deltaY < 0 ? 1.08 : 0.92;
    const nextZoom = Math.min(2.0, Math.max(0.4, +(zoom.value * factor).toFixed(3)));
    const scaleRatio = nextZoom / zoom.value;
    pan.x = Math.round(cx - (cx - pan.x) * scaleRatio);
    pan.y = Math.round(cy - (cy - pan.y) * scaleRatio);
    zoom.value = nextZoom;
  } else {
    pan.x = Math.round(pan.x - e.deltaX);
    pan.y = Math.round(pan.y - e.deltaY);
  }
}

function startNodeDrag(node: CanvasNode, e: MouseEvent) {
  if (!canEdit.value || connectingDrag.value) return;
  e.stopPropagation();
  draggingNode = { node, startX: e.clientX, startY: e.clientY, origX: node.x, origY: node.y };
  window.addEventListener('mousemove', onMouseMove);
  window.addEventListener('mouseup', onMouseUp);
}

function startNodeResize(node: CanvasNode, e: MouseEvent) {
  if (!canEdit.value) return;
  e.stopPropagation();
  e.preventDefault();
  const isSection = node.kind === 'section';
  const origW = node.width || (isSection ? 340 : 214);
  const origH = node.height || (isSection ? 240 : 124);
  resizingNode = {
    node,
    startX: e.clientX,
    startY: e.clientY,
    origW,
    origH,
    minW: isSection ? 180 : 180,
    minH: isSection ? 120 : 114,
  };
  window.addEventListener('mousemove', onMouseMove);
  window.addEventListener('mouseup', onMouseUp);
}

function onMouseMove(e: MouseEvent) {
  if (panning) {
    pan.x = panning.origX + (e.clientX - panning.startX);
    pan.y = panning.origY + (e.clientY - panning.startY);
  } else if (resizingNode) {
    resizingNode.node.width = Math.max(
      resizingNode.minW,
      Math.round(resizingNode.origW + (e.clientX - resizingNode.startX) / zoom.value)
    );
    resizingNode.node.height = Math.max(
      resizingNode.minH,
      Math.round(resizingNode.origH + (e.clientY - resizingNode.startY) / zoom.value)
    );
  } else if (draggingNode) {
    draggingNode.node.x = Math.round(draggingNode.origX + (e.clientX - draggingNode.startX) / zoom.value);
    draggingNode.node.y = Math.round(draggingNode.origY + (e.clientY - draggingNode.startY) / zoom.value);
  }
}

async function onMouseUp() {
  window.removeEventListener('mousemove', onMouseMove);
  window.removeEventListener('mouseup', onMouseUp);
  if (resizingNode && canvas.value) {
    const { node } = resizingNode;
    resizingNode = null;
    const res = await mutate(
      `/api/ui/canvases/${canvas.value.id}/nodes/${node.id}`,
      'PATCH',
      { width: node.width, height: node.height, expectedVersion: node.version }
    );
    if (res.status === 409) conflictMsg.value = res.error || 'Конфликт версий холста.';
  } else if (draggingNode && canvas.value) {
    const { node } = draggingNode;
    draggingNode = null;
    const res = await mutate(
      `/api/ui/canvases/${canvas.value.id}/nodes/${node.id}`,
      'PATCH',
      { x: node.x, y: node.y, expectedVersion: node.version }
    );
    if (res.status === 409) conflictMsg.value = res.error || 'Конфликт версий холста.';
  }
  panning = null;
}

function nodeDimensions(n: CanvasNode) {
  const isSection = n.kind === 'section';
  const measured = nodeSizes[n.id];
  const w = n.width || measured?.w || (isSection ? 340 : n.kind === 'task' ? 236 : 214);
  const h = n.height || measured?.h || (isSection ? 240 : n.kind === 'task' ? 110 : 124);
  return { w, h };
}

function nodePortPosition(node: CanvasNode, port: PortSide) {
  const { w, h } = nodeDimensions(node);
  if (port === 'top') return { x: node.x + w / 2, y: node.y };
  if (port === 'right') return { x: node.x + w, y: node.y + h / 2 };
  if (port === 'bottom') return { x: node.x + w / 2, y: node.y + h };
  return { x: node.x, y: node.y + h / 2 };
}

function portNormal(port: PortSide): { dx: number; dy: number } {
  if (port === 'top') return { dx: 0, dy: -1 };
  if (port === 'right') return { dx: 1, dy: 0 };
  if (port === 'bottom') return { dx: 0, dy: 1 };
  return { dx: -1, dy: 0 };
}

function buildPortBezier(
  x1: number,
  y1: number,
  p1: PortSide,
  x2: number,
  y2: number,
  p2?: PortSide
) {
  const dist = Math.hypot(x2 - x1, y2 - y1);
  const handle = Math.min(110, Math.max(28, dist * 0.38));
  const n1 = portNormal(p1);
  const c1x = x1 + n1.dx * handle;
  const c1y = y1 + n1.dy * handle;
  let c2x: number;
  let c2y: number;
  if (p2) {
    const n2 = portNormal(p2);
    c2x = x2 + n2.dx * handle;
    c2y = y2 + n2.dy * handle;
  } else {
    c2x = x2 - (x2 - x1) * 0.25;
    c2y = y2 - (y2 - y1) * 0.25;
  }
  const midX = 0.125 * x1 + 0.375 * c1x + 0.375 * c2x + 0.125 * x2;
  const midY = 0.125 * y1 + 0.375 * c1y + 0.375 * c2y + 0.125 * y2;
  return {
    path: `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${c1x.toFixed(1)} ${c1y.toFixed(1)}, ${c2x.toFixed(1)} ${c2y.toFixed(1)}, ${x2.toFixed(1)} ${y2.toFixed(1)}`,
    midX,
    midY,
  };
}

function resolveEdgeGeometry(edge: { id: string; source: string; target: string }) {
  const srcNode = canvas.value?.nodes.find((x) => x.id === edge.source);
  const tgtNode = canvas.value?.nodes.find((x) => x.id === edge.target);
  if (!srcNode || !tgtNode) {
    return { path: '', midX: 0, midY: 0 };
  }
  const pref = edgePortMap[edge.id];
  if (pref) {
    const a = nodePortPosition(srcNode, pref.sourcePort);
    const b = nodePortPosition(tgtNode, pref.targetPort);
    return buildPortBezier(a.x, a.y, pref.sourcePort, b.x, b.y, pref.targetPort);
  }
  let bestDist = Infinity;
  let bestA = { port: 'right' as PortSide, x: 0, y: 0 };
  let bestB = { port: 'left' as PortSide, x: 0, y: 0 };
  for (const sp of PORT_SIDES) {
    const pa = nodePortPosition(srcNode, sp);
    for (const tp of PORT_SIDES) {
      const pb = nodePortPosition(tgtNode, tp);
      const d = Math.hypot(pb.x - pa.x, pb.y - pa.y);
      if (d < bestDist) {
        bestDist = d;
        bestA = { port: sp, x: pa.x, y: pa.y };
        bestB = { port: tp, x: pb.x, y: pb.y };
      }
    }
  }
  return buildPortBezier(bestA.x, bestA.y, bestA.port, bestB.x, bestB.y, bestB.port);
}

function clientToStage(clientX: number, clientY: number) {
  const vp = viewportRef.value;
  if (!vp) return { x: 0, y: 0 };
  const rect = vp.getBoundingClientRect();
  return {
    x: (clientX - rect.left - pan.x) / zoom.value,
    y: (clientY - rect.top - pan.y) / zoom.value,
  };
}

function findSnappedPort(
  stageX: number,
  stageY: number,
  excludeNodeId: string
): { nodeId: string; port: PortSide; x: number; y: number } | null {
  const nodes = canvas.value?.nodes || [];
  let best: { nodeId: string; port: PortSide; x: number; y: number } | null = null;
  let bestScreenDist = SNAP_RADIUS_PX;
  for (const node of nodes) {
    if (node.id === excludeNodeId || node.kind === 'restricted') continue;
    for (const port of PORT_SIDES) {
      const pos = nodePortPosition(node, port);
      const screenDist = Math.hypot(stageX - pos.x, stageY - pos.y) * zoom.value;
      if (screenDist <= bestScreenDist) {
        bestScreenDist = screenDist;
        best = { nodeId: node.id, port, x: pos.x, y: pos.y };
      }
    }
  }
  return best;
}

function startConnectDrag(node: CanvasNode, e: MouseEvent, port: PortSide) {
  if (!canEdit.value) return;
  e.stopPropagation();
  e.preventDefault();
  measureAllNodes();
  const start = nodePortPosition(node, port);
  const cur = clientToStage(e.clientX, e.clientY);
  connectingDrag.value = {
    sourceId: node.id,
    sourcePort: port,
    startX: start.x,
    startY: start.y,
    curX: cur.x,
    curY: cur.y,
    snappedTarget: null,
  };
  window.addEventListener('mousemove', onConnectDragMove);
  window.addEventListener('mouseup', onConnectDragEnd);
}

function onConnectDragMove(e: MouseEvent) {
  const drag = connectingDrag.value;
  if (!drag) return;
  const pt = clientToStage(e.clientX, e.clientY);
  drag.curX = pt.x;
  drag.curY = pt.y;
  drag.snappedTarget = findSnappedPort(pt.x, pt.y, drag.sourceId);
}

async function onConnectDragEnd(e: MouseEvent) {
  window.removeEventListener('mousemove', onConnectDragMove);
  window.removeEventListener('mouseup', onConnectDragEnd);
  const drag = connectingDrag.value;
  connectingDrag.value = null;
  if (!drag || !canvas.value) return;
  const pt = clientToStage(e.clientX, e.clientY);
  const snap = drag.snappedTarget || findSnappedPort(pt.x, pt.y, drag.sourceId);
  if (!snap || snap.nodeId === drag.sourceId) return;
  const existingIds = new Set(canvas.value.edges.map((ed) => ed.id));
  const res = await mutate<{ id?: string }>(`/api/ui/canvases/${canvas.value.id}/edges`, 'POST', {
    source: drag.sourceId,
    target: snap.nodeId,
    label: 'связан с',
  });
  if (res.ok) {
    const createdId =
      res.data?.id ||
      canvas.value.edges.find(
        (ed) => !existingIds.has(ed.id) && ed.source === drag.sourceId && ed.target === snap.nodeId
      )?.id;
    if (createdId) {
      edgePortMap[createdId] = { sourcePort: drag.sourcePort, targetPort: snap.port };
    }
  }
}

const activeDragPath = computed(() => {
  const drag = connectingDrag.value;
  if (!drag) return null;
  if (drag.snappedTarget) {
    return buildPortBezier(
      drag.startX,
      drag.startY,
      drag.sourcePort,
      drag.snappedTarget.x,
      drag.snappedTarget.y,
      drag.snappedTarget.port
    ).path;
  }
  return buildPortBezier(drag.startX, drag.startY, drag.sourcePort, drag.curX, drag.curY).path;
});

function isPortSnapped(nodeId: string, port: PortSide) {
  return connectingDrag.value?.snappedTarget?.nodeId === nodeId && connectingDrag.value?.snappedTarget?.port === port;
}

function isPortSource(nodeId: string, port: PortSide) {
  return connectingDrag.value?.sourceId === nodeId && connectingDrag.value?.sourcePort === port;
}

onUnmounted(() => {
  window.removeEventListener('mousemove', onMouseMove);
  window.removeEventListener('mouseup', onMouseUp);
  window.removeEventListener('mousemove', onConnectDragMove);
  window.removeEventListener('mouseup', onConnectDragEnd);
});

async function addNode(kind: 'sticky' | 'section' | 'task', issueId?: string) {
  if (!canvas.value) return;
  await mutate(`/api/ui/canvases/${canvas.value.id}/nodes`, 'POST', {
    kind,
    x: Math.round((-pan.x + 140) / zoom.value),
    y: Math.round((-pan.y + 120) / zoom.value),
    issueId: issueId || null,
  });
}

async function onAddIssueNode(issueId: string) {
  if (!issueId) return;
  await addNode('task', issueId);
  addTaskIssueId.value = '';
}

async function saveNodeText(node: CanvasNode, field: 'text' | 'title', val: string) {
  if (!canvas.value) return;
  const key = `${node.id}:${field}`;
  pendingNodeEdits.delete(key);
  const current = field === 'text' ? node.text || '' : node.title || '';
  if (val === current) return;
  if (field === 'text') node.text = val;
  else node.title = val;
  await mutate(`/api/ui/canvases/${canvas.value.id}/nodes/${node.id}`, 'PATCH', {
    [field]: val,
    expectedVersion: node.version,
  });
}

const unregisterCanvasFlusher = registerActiveFieldFlusher(async ({ keepalive }) => {
  const edits = [...pendingNodeEdits.values()];
  pendingNodeEdits.clear();
  const requests: Promise<unknown>[] = [];

  for (const edit of edits) {
    const node = canvas.value?.nodes.find((n) => n.id === edit.nodeId);
    if (node) {
      if (edit.field === 'text') node.text = edit.value;
      else node.title = edit.value;
    }
    const url = `/api/ui/canvases/${edit.canvasId}/nodes/${edit.nodeId}`;
    const body = { [edit.field]: edit.value, expectedVersion: edit.expectedVersion };
    if (keepalive) {
      sendKeepaliveJson(url, 'PATCH', body);
    } else {
      requests.push(mutate(url, 'PATCH', body));
    }
  }

  const renameDraft = taskRename.value;
  if (renameDraft && !renameDraft.saving) {
    const clean = renameDraft.title.trim();
    const iss = state.value.issues.find((item) => item.id === renameDraft.issueId);
    if (clean && iss && clean !== iss.title && canEditProject(iss.projectId)) {
      iss.title = clean;
      taskRename.value = null;
      const url = `/api/ui/issues/${iss.id}`;
      const body = { patch: { title: clean }, customPatch: {} };
      if (keepalive) {
        sendKeepaliveJson(url, 'PATCH', body);
      } else {
        requests.push(mutate(url, 'PATCH', body));
      }
    }
  }

  if (!keepalive && requests.length > 0) {
    await Promise.all(requests);
  }
});

onUnmounted(unregisterCanvasFlusher);

async function deleteNode(nodeId: string) {
  if (!canvas.value) return;
  await mutate(`/api/ui/canvases/${canvas.value.id}/nodes/${nodeId}`, 'DELETE');
}

async function saveEdge() {
  if (!canvas.value || !selectedEdge.value) return;
  await mutate(
    `/api/ui/canvases/${canvas.value.id}/edges/${selectedEdge.value.id}`,
    'PATCH',
    { label: edgeLabelDraft.value },
    'Связь обновлена'
  );
}

async function promoteEdge() {
  if (!canvas.value || !selectedEdge.value || !promoteLinkTypeId.value) return;
  await mutate(
    `/api/ui/canvases/${canvas.value.id}/edges/${selectedEdge.value.id}`,
    'PATCH',
    { label: edgeLabelDraft.value, promoteLinkTypeId: promoteLinkTypeId.value },
    'Связь перенесена в трекер'
  );
}

async function deleteEdge() {
  if (!canvas.value || !selectedEdge.value) return;
  await mutate(`/api/ui/canvases/${canvas.value.id}/edges/${selectedEdge.value.id}`, 'DELETE');
  selectedEdgeId.value = null;
}

function issueForNode(node: CanvasNode) {
  const id = node.issueId || node.linkedIssueId;
  return id ? state.value.issues.find((i) => i.id === id) : undefined;
}

function startRenameTask(node: CanvasNode) {
  const issue = issueForNode(node);
  if (!issue || !canEditProject(issue.projectId) || taskRename.value?.saving) return;
  taskRename.value = { nodeId: node.id, issueId: issue.id, title: issue.title, saving: false, error: '' };
}

function cancelRenameTask() {
  if (!taskRename.value?.saving) taskRename.value = null;
}

async function saveTaskTitle() {
  const draft = taskRename.value;
  const title = draft?.title.trim();
  if (!draft || !title || draft.saving) return;
  const issue = state.value.issues.find((item) => item.id === draft.issueId);
  if (!issue || !canEditProject(issue.projectId)) {
    draft.error = 'Задача больше недоступна для редактирования.';
    return;
  }
  if (title === issue.title) {
    cancelRenameTask();
    return;
  }
  draft.saving = true;
  draft.error = '';
  try {
    const result = await mutate(`/api/ui/issues/${issue.id}`, 'PATCH', { patch: { title } });
    if (result.ok) {
      if (taskRename.value === draft) taskRename.value = null;
    } else {
      draft.error = result.error || 'Не удалось сохранить название задачи.';
    }
  } catch {
    draft.error = 'Не удалось связаться с сервером.';
  } finally {
    draft.saving = false;
  }
}
</script>

<template>
  <section v-if="project && canvas" class="canvas-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Workflow :size="14" style="color:var(--text-secondary)" />
        <span class="mono" style="color:var(--text-muted);font-weight:600">{{ project.key }}</span>
        <div class="tab-strip">
          <RouterLink
            v-for="c in projectCanvases"
            :key="c.id"
            :to="projectPath(project.id, `canvases/${c.id}`)"
            class="strip-tab"
            :class="{ active: c.id === canvas.id }"
          >
            {{ c.name }}
          </RouterLink>
        </div>
        <span v-if="connectingDrag" class="badge badge-accent">Подведите стрелку к кружку другого элемента и отпустите</span>
      </div>

      <div v-if="canEdit" class="topbar-right">
        <button type="button" class="btn btn-sm" @click="addNode('sticky')">
          <StickyNote :size="12" />
          <span>Заметка</span>
        </button>
        <button type="button" class="btn btn-sm" @click="addNode('section')">
          <LayoutGrid :size="12" />
          <span>Секция</span>
        </button>
        <div style="width:200px">
          <ComboBox
            v-model="addTaskIssueId"
            :options="projectIssueOptions"
            size="sm"
            @change="onAddIssueNode"
          />
        </div>
      </div>
    </header>

    <div v-if="conflictMsg" class="conflict-strip">
      <span>{{ conflictMsg }}</span>
      <button type="button" class="btn btn-ghost btn-sm" @click="conflictMsg = ''">Скрыть</button>
    </div>

    <div
      ref="viewportRef"
      class="canvas-viewport"
      :class="{ 'is-connecting': connectingDrag !== null }"
      :style="viewportGridStyle"
      @mousedown="onViewportMouseDown"
      @wheel.prevent="onViewportWheel"
    >
      <div
        class="canvas-stage"
        :style="{ transform: `translate(${pan.x}px, ${pan.y}px) scale(${zoom})` }"
      >
        <!-- SVG Edges -->
        <svg class="canvas-edges-svg">
          <defs>
            <marker id="cv-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
              <path d="M 0 1.5 L 10 5 L 0 8.5 z" fill="var(--border-strong)" />
            </marker>
            <marker id="cv-arrow-active" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse">
              <path d="M 0 1.5 L 10 5 L 0 8.5 z" fill="var(--accent)" />
            </marker>
          </defs>
          <g v-for="edge in canvas.edges" :key="edge.id">
            <path
              :d="resolveEdgeGeometry(edge).path"
              fill="none"
              :stroke="edge.linkedTrackerLinkId ? 'var(--accent)' : 'var(--border-strong)'"
              stroke-width="2"
              :stroke-dasharray="edge.linkedTrackerLinkId ? '' : '4 3'"
              :marker-end="edge.linkedTrackerLinkId ? 'url(#cv-arrow-active)' : 'url(#cv-arrow)'"
            />
            <path
              class="edge-hit"
              :d="resolveEdgeGeometry(edge).path"
              fill="none"
              stroke="transparent"
              stroke-width="14"
              @click.stop="selectEdge(edge.id)"
            />
            <text
              :x="resolveEdgeGeometry(edge).midX"
              :y="resolveEdgeGeometry(edge).midY - 7"
              fill="var(--text-secondary)"
              font-size="11"
              text-anchor="middle"
            >
              {{ edge.label }}
            </text>
          </g>
        </svg>

        <!-- Live drag rubber-band arrow overlay (above nodes) -->
        <svg v-if="connectingDrag && activeDragPath" class="canvas-edges-svg canvas-drag-svg">
          <defs>
            <marker id="cv-arrow-drag" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse">
              <path d="M 0 1.5 L 10 5 L 0 8.5 z" fill="var(--accent)" />
            </marker>
          </defs>
          <path
            :d="activeDragPath"
            fill="none"
            stroke="var(--accent)"
            stroke-width="2.2"
            stroke-dasharray="5 4"
            marker-end="url(#cv-arrow-drag)"
          />
        </svg>

        <!-- Nodes -->
        <template v-for="node in canvas.nodes" :key="node.id">
          <!-- Section -->
          <div
            v-if="node.kind === 'section'"
            :ref="(el) => setNodeEl(node.id, el)"
            class="cv-node cv-section"
            :class="{
              'connect-source': connectingDrag?.sourceId === node.id,
              'connect-target': connectingDrag?.snappedTarget?.nodeId === node.id,
            }"
            :data-canvas-node-id="node.id"
            data-canvas-node-kind="section"
            :style="{
              left: `${node.x}px`,
              top: `${node.y}px`,
              width: `${node.width || 340}px`,
              height: `${node.height || 240}px`,
            }"
            @mousedown="startNodeDrag(node, $event)"
          >
            <div class="cv-section-head">
              <input
                class="cv-section-title"
                :value="node.title || ''"
                :disabled="!canEdit"
                @mousedown.stop
                @input="(e) => trackNodeTextInput(node, 'title', (e.target as HTMLInputElement).value)"
                @change="(e) => saveNodeText(node, 'title', (e.target as HTMLInputElement).value)"
              />
              <button
                v-if="canEdit"
                type="button"
                class="btn btn-ghost btn-sm"
                @mousedown.stop
                @click="deleteNode(node.id)"
              >
                <Trash2 :size="11" />
              </button>
            </div>
            <template v-if="canEdit">
              <span
                v-for="side in PORT_SIDES"
                :key="side"
                class="cv-port"
                :class="[`cv-port-${side}`, { 'snap-target': isPortSnapped(node.id, side), 'snap-source': isPortSource(node.id, side) }]"
                title="Потяните к кружку другого элемента"
                @mousedown="startConnectDrag(node, $event, side)"
              ></span>
            </template>
            <div
              v-if="canEdit"
              class="cv-resize-handle"
              title="Изменить размер области"
              @mousedown="startNodeResize(node, $event)"
            ></div>
          </div>

          <!-- Task Card -->
          <div
            v-else-if="(node.kind === 'task' || node.displayAsCard) && issueForNode(node)"
            :ref="(el) => setNodeEl(node.id, el)"
            class="cv-node cv-task"
            :class="{
              'connect-source': connectingDrag?.sourceId === node.id,
              'connect-target': connectingDrag?.snappedTarget?.nodeId === node.id,
            }"
            :data-canvas-node-id="node.id"
            data-canvas-node-kind="task"
            :style="{
              left: `${node.x}px`,
              top: `${node.y}px`,
              borderLeft: issueForNode(node)!.cardColor ? `3px solid ${issueForNode(node)!.cardColor}` : undefined,
            }"
            @mousedown="startNodeDrag(node, $event)"
          >
            <template v-if="canEdit">
              <span
                v-for="side in PORT_SIDES"
                :key="side"
                class="cv-port"
                :class="[`cv-port-${side}`, { 'snap-target': isPortSnapped(node.id, side), 'snap-source': isPortSource(node.id, side) }]"
                title="Потяните к кружку другого элемента"
                @mousedown="startConnectDrag(node, $event, side)"
              ></span>
            </template>
            <div class="cv-task-head">
              <RouterLink
                :to="issuePath(issueForNode(node)!.id)"
                class="cv-task-key mono"
                @mousedown.stop
              >
                {{ issueForNode(node)!.key }}
              </RouterLink>
              <div style="display:flex;gap:2px" @mousedown.stop>
                <button
                  v-if="canEditProject(issueForNode(node)!.projectId)"
                  type="button" class="btn btn-ghost btn-sm"
                  title="Переименовать задачу" aria-label="Переименовать задачу"
                  :disabled="taskRename?.saving || taskRename?.nodeId === node.id"
                  @click="startRenameTask(node)"
                >
                  <Pencil :size="11" />
                </button>
                <button v-if="canEdit" type="button" class="btn btn-ghost btn-sm" title="Удалить с холста" @click="deleteNode(node.id)">
                  <Trash2 :size="11" />
                </button>
              </div>
            </div>
            <form
              v-if="taskRename && taskRename.nodeId === node.id"
              class="cv-task-rename"
              @submit.prevent="saveTaskTitle"
              @mousedown.stop
              @keydown.esc.stop.prevent="cancelRenameTask"
            >
              <div class="cv-task-rename-controls">
                <input
                  v-focus-title v-model="taskRename.title"
                  class="input input-sm"
                  aria-label="Название задачи"
                  required
                  :readonly="taskRename.saving"
                />
                <button
                  type="submit" class="btn btn-primary btn-sm"
                  title="Сохранить название" aria-label="Сохранить название"
                  :disabled="taskRename.saving || !taskRename.title.trim()"
                ><Check :size="12" /></button>
                <button
                  type="button" class="btn btn-ghost btn-sm"
                  title="Отмена" aria-label="Отменить переименование"
                  :disabled="taskRename.saving"
                  @click="cancelRenameTask"
                ><X :size="12" /></button>
              </div>
              <div v-if="taskRename.error" class="cv-task-rename-error" role="alert">{{ taskRename.error }}</div>
            </form>
            <RouterLink v-else :to="issuePath(issueForNode(node)!.id)" class="cv-task-title" @mousedown.stop>
              {{ issueForNode(node)!.title }}
            </RouterLink>
            <div class="cv-task-foot">
              <span class="badge">
                {{ project.statuses.find((s) => s.id === issueForNode(node)!.statusId)?.name }}
              </span>
              <span class="badge">
                {{ project.priorities.find((p) => p.id === issueForNode(node)!.priorityId)?.name }}
              </span>
            </div>
          </div>

          <div
            v-else-if="node.kind === 'restricted'"
            class="cv-node cv-task"
            :style="{ left: `${node.x}px`, top: `${node.y}px` }"
          >
            <span class="muted-line">{{ t('nav.restricted') }}</span>
          </div>

          <!-- Sticky Note -->
          <div
            v-else
            :ref="(el) => setNodeEl(node.id, el)"
            class="cv-node cv-sticky"
            :class="{
              'connect-source': connectingDrag?.sourceId === node.id,
              'connect-target': connectingDrag?.snappedTarget?.nodeId === node.id,
            }"
            :data-canvas-node-id="node.id"
            data-canvas-node-kind="sticky"
            :style="{
              left: `${node.x}px`,
              top: `${node.y}px`,
              width: node.width ? `${node.width}px` : undefined,
              height: node.height ? `${node.height}px` : undefined,
            }"
          >
            <template v-if="canEdit">
              <span
                v-for="side in PORT_SIDES"
                :key="side"
                class="cv-port"
                :class="[`cv-port-${side}`, { 'snap-target': isPortSnapped(node.id, side), 'snap-source': isPortSource(node.id, side) }]"
                title="Потяните к кружку другого элемента"
                @mousedown="startConnectDrag(node, $event, side)"
              ></span>
            </template>
            <div class="cv-sticky-head" @mousedown="startNodeDrag(node, $event)">
              <span class="cv-sticky-tag mono">ЗАМЕТКА</span>
              <div style="display:flex;gap:2px" @mousedown.stop>
                <button v-if="canEdit" type="button" class="btn btn-ghost btn-sm" title="Удалить" @click="deleteNode(node.id)">
                  <Trash2 :size="11" />
                </button>
              </div>
            </div>
            <textarea
              class="cv-sticky-text"
              :value="node.text || ''"
              :disabled="!canEdit"
              @input="(e) => trackNodeTextInput(node, 'text', (e.target as HTMLTextAreaElement).value)"
              @change="(e) => saveNodeText(node, 'text', (e.target as HTMLTextAreaElement).value)"
            ></textarea>
            <div v-if="canEdit" class="cv-sticky-foot">
              <button
                type="button"
                class="btn btn-sm"
                style="width:100%"
                @click="convertTarget = { canvasId: canvas.id, nodeId: node.id, text: node.text || '' }"
              >
                <ArrowUpRight :size="11" />
                <span>В задачу</span>
              </button>
            </div>
            <div
              v-if="canEdit"
              class="cv-resize-handle"
              title="Изменить размер"
              @mousedown="startNodeResize(node, $event)"
            ></div>
          </div>
        </template>
      </div>

      <!-- Zoom Controls -->
      <div class="canvas-zoom-bar panel-surface">
        <button type="button" class="btn btn-ghost btn-sm" @click="zoom = Math.max(0.5, +(zoom - 0.1).toFixed(1))">
          <Minus :size="12" />
        </button>
        <span class="mono" style="font-size:11px;padding:0 6px">{{ Math.round(zoom * 100) }}%</span>
        <button type="button" class="btn btn-ghost btn-sm" @click="zoom = Math.min(1.8, +(zoom + 0.1).toFixed(1))">
          <Plus :size="12" />
        </button>
      </div>

      <!-- Edge Inspector -->
      <div v-if="selectedEdge" class="edge-inspector panel-surface">
        <div class="edge-insp-head">
          <span>Связь на холсте</span>
          <button type="button" class="btn btn-ghost btn-sm" @click="selectedEdgeId = null"><X :size="12" /></button>
        </div>
        <div class="field-group">
          <label class="field-label">Подпись</label>
          <input v-model="edgeLabelDraft" class="input input-sm" :disabled="!canEdit" />
        </div>
        <div v-if="canEdit" style="display:flex;gap:6px">
          <button type="button" class="btn btn-primary btn-sm" style="flex:1" @click="saveEdge">Сохранить</button>
          <button type="button" class="btn btn-danger btn-sm" @click="deleteEdge"><Trash2 :size="12" /></button>
        </div>
        <div v-if="canEdit && !selectedEdge.linkedTrackerLinkId" class="edge-tracker-box">
          <label class="field-label">Зафиксировать в трекере</label>
          <ComboBox v-model="promoteLinkTypeId" :options="linkTypeOptions" size="sm" />
          <button type="button" class="btn btn-sm" @click="promoteEdge">Создать связь задач</button>
        </div>
      </div>
    </div>

    <CreateIssueModal
      :open="convertTarget !== null"
      :project-id="project.id"
      :initial-title="convertTarget?.text || ''"
      :initial-desc="convertTarget?.text || ''"
      :canvas-convert="convertTarget ? { canvasId: convertTarget.canvasId, nodeId: convertTarget.nodeId } : null"
      @created="(_key, id, replayed) => { if (id && replayed) router.push(issuePath(id)); }"
      @close="convertTarget = null"
    />

  </section>

  <section v-else-if="project" class="empty-state">
    <div style="font-weight:600;color:var(--text-primary)">В проекте {{ project.key }} пока нет холстов</div>
    <RouterLink v-if="canEdit" :to="projectPath(project.id, 'settings?tab=canvases')" class="btn btn-sm">
      Настройки холстов
    </RouterLink>
  </section>

  <section v-else class="empty-state">Холст недоступен или не найден</section>
</template>
