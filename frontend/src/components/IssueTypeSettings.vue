<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { ArrowRight, Check, GitBranch, Plus, Trash2 } from 'lucide-vue-next';
import { sendKeepaliveJson } from '../api';
import ComboBox from './ComboBox.vue';
import type { IssueTypeDef, Project, StatusDef, TransitionDef } from '../types';
import { locale } from '../i18n';
import { mutate } from '../store';
import { registerActiveFieldFlusher } from '../utils/flushEdits';

const props = defineProps<{
  project: Project;
  type: IssueTypeDef;
  canAdmin?: boolean;
}>();

const emit = defineEmits<{ saved: []; close: [] }>();

const en = computed(() => locale.value === 'en');
const editable = computed(() => props.canAdmin !== false);

const TYPE_COLOR_PRESETS = [
  '#3b82f6',
  '#ef4444',
  '#10b981',
  '#f59e0b',
  '#8b5cf6',
  '#06b6d4',
  '#ec4899',
  '#64748b',
];

const name = ref('');
const color = ref('#3b82f6');
const initialStatusId = ref('');
const requiredOnCreate = ref<string[]>([]);
const allowedChildTypeIds = ref<string[]>([]);
const transitions = ref<TransitionDef[]>([]);
const saving = ref(false);
const savedIndicator = ref(false);
let syncing = false;
let autoSaveTimer: number | null = null;
let saveQueued = false;

type GraphPort = 'top' | 'right' | 'bottom' | 'left';
const GRAPH_PORTS: GraphPort[] = ['top', 'right', 'bottom', 'left'];
const GRAPH_SNAP_RADIUS_PX = 14;

const newFromStatusId = ref('');
const newToStatusId = ref('');
const svgRef = ref<SVGSVGElement | null>(null);
const graphDrag = ref<{
  fromId: string;
  fromPort: GraphPort;
  startX: number;
  startY: number;
  curX: number;
  curY: number;
  snappedTarget: { toId: string; toPort: GraphPort; x: number; y: number } | null;
} | null>(null);
const selectedTransitionKey = ref<string | null>(null);

const activeStatuses = computed(() => props.project.statuses.filter((s) => !s.archived));
const sources = computed(() => props.project.statuses.map((s) => ({ value: s.id, label: s.name })));
const targets = computed(() => activeStatuses.value.map((s) => ({ value: s.id, label: s.name })));

const requirements = computed(() => [
  { id: 'title', name: en.value ? 'Title' : 'Заголовок' },
  { id: 'description', name: en.value ? 'Description' : 'Описание' },
  { id: 'assigneeId', name: en.value ? 'Assignee' : 'Исполнитель' },
  { id: 'dueDate', name: en.value ? 'Due date' : 'Срок' },
  ...props.project.customFields.filter(
    (field) =>
      !field.archived &&
      field.type !== 'computed' &&
      (!field.applicableTypeIds.length || field.applicableTypeIds.includes(props.type.id))
  ),
]);

function syncFromProp(preserveSelection = false) {
  syncing = true;
  try {
    const prevSelected = preserveSelection ? selectedTransitionKey.value : null;
    name.value = props.type.name;
    color.value = props.type.color || '#3b82f6';
    initialStatusId.value = props.type.initialStatusId;
    requiredOnCreate.value = [...(props.type.requiredOnCreate || [])];
    allowedChildTypeIds.value = props.type.allowedChildTypeIds.filter((id) =>
      props.project.issueTypes.some((t) => t.id === id)
    );
    transitions.value = props.type.transitions
      .filter(
        (rule) =>
          sources.value.some((status) => status.value === rule.fromStatusId) &&
          targets.value.some((status) => status.value === rule.toStatusId)
      )
      .map((rule) => ({ ...rule, requiredFieldIds: [...(rule.requiredFieldIds || [])] }));
    graphDrag.value = null;
    selectedTransitionKey.value =
      prevSelected && transitions.value.some((r) => trKey(r.fromStatusId, r.toStatusId) === prevSelected)
        ? prevSelected
        : null;
    pickNextNewTransitionPair();
  } finally {
    syncing = false;
  }
}

watch(
  () => props.type.id,
  () => {
    if (autoSaveTimer !== null) {
      window.clearTimeout(autoSaveTimer);
      autoSaveTimer = null;
    }
    savedIndicator.value = false;
    syncFromProp(false);
  },
  { immediate: true }
);

watch(
  () => [props.type.name, props.type.color, props.type.initialStatusId, props.type.transitions.length],
  () => {
    if (!saving.value && !isDirty.value) {
      syncFromProp(true);
    }
  }
);

function trKey(fromId: string, toId: string) {
  return `${fromId}:${toId}`;
}

function pickNextNewTransitionPair() {
  const used = new Set(transitions.value.map((r) => trKey(r.fromStatusId, r.toStatusId)));
  for (const from of activeStatuses.value) {
    const to = activeStatuses.value.find((s) => s.id !== from.id && !used.has(trKey(from.id, s.id)));
    if (to) {
      newFromStatusId.value = from.id;
      newToStatusId.value = to.id;
      return;
    }
  }
  newFromStatusId.value = activeStatuses.value[0]?.id || '';
  newToStatusId.value = activeStatuses.value[1]?.id || '';
}

function statusById(id: string): StatusDef | undefined {
  return props.project.statuses.find((s) => s.id === id);
}

function toggleInList(list: string[], id: string) {
  const idx = list.indexOf(id);
  if (idx >= 0) list.splice(idx, 1);
  else list.push(id);
}

function addTransitionPair(fromId: string, toId: string) {
  if (!fromId || !toId || fromId === toId) return;
  const key = trKey(fromId, toId);
  if (transitions.value.some((r) => trKey(r.fromStatusId, r.toStatusId) === key)) {
    selectedTransitionKey.value = key;
    return;
  }
  transitions.value.push({ fromStatusId: fromId, toStatusId: toId, requiredFieldIds: [] });
  selectedTransitionKey.value = key;
  pickNextNewTransitionPair();
}

function addSelectedTransition() {
  addTransitionPair(newFromStatusId.value, newToStatusId.value);
}

function removeTransitionAt(index: number) {
  const removed = transitions.value[index];
  transitions.value.splice(index, 1);
  if (removed && selectedTransitionKey.value === trKey(removed.fromStatusId, removed.toStatusId)) {
    selectedTransitionKey.value = null;
  }
}

function connectAllActiveStatuses() {
  const used = new Set(transitions.value.map((r) => trKey(r.fromStatusId, r.toStatusId)));
  for (const from of activeStatuses.value) {
    for (const to of activeStatuses.value) {
      if (from.id === to.id) continue;
      const key = trKey(from.id, to.id);
      if (!used.has(key)) {
        transitions.value.push({ fromStatusId: from.id, toStatusId: to.id, requiredFieldIds: [] });
        used.add(key);
      }
    }
  }
}

// --- Visual SVG Transition Graph Layout ---
const SVG_W = 760;
const NODE_W = 148;
const NODE_H = 38;

const graphStatuses = computed(() => {
  const referenced = new Set<string>([initialStatusId.value]);
  for (const r of transitions.value) {
    referenced.add(r.fromStatusId);
    referenced.add(r.toStatusId);
  }
  return props.project.statuses.filter((s) => !s.archived || referenced.has(s.id));
});

interface GraphNode {
  status: StatusDef;
  x: number;
  y: number;
  cx: number;
  cy: number;
  isInitial: boolean;
}

const graphLayout = computed(() => {
  const list = graphStatuses.value;
  const cols: StatusDef[][] = [
    list.filter((s) => s.category === 'todo'),
    list.filter((s) => s.category === 'in_progress'),
    list.filter((s) => s.category === 'done'),
  ].filter((col) => col.length > 0);

  if (cols.length === 0) {
    return { nodes: [] as GraphNode[], height: 180 };
  }

  const maxRows = Math.max(...cols.map((c) => c.length));
  const rowGap = 72;
  const topPad = 36;
  const bottomPad = 36;
  const height = Math.max(190, topPad + bottomPad + (maxRows - 1) * rowGap + NODE_H);
  const colStep = cols.length === 1 ? 0 : (SVG_W - 80 - NODE_W) / (cols.length - 1);

  const nodes: GraphNode[] = [];
  cols.forEach((col, cIdx) => {
    const x = cols.length === 1 ? (SVG_W - NODE_W) / 2 : 40 + cIdx * colStep;
    const colTotalH = (col.length - 1) * rowGap + NODE_H;
    const startY = (height - colTotalH) / 2;
    col.forEach((status, rIdx) => {
      const y = startY + rIdx * rowGap;
      nodes.push({
        status,
        x,
        y,
        cx: x + NODE_W / 2,
        cy: y + NODE_H / 2,
        isInitial: status.id === initialStatusId.value,
      });
    });
  });

  return { nodes, height };
});

interface GraphEdge {
  key: string;
  rule: TransitionDef;
  path: string;
  midX: number;
  midY: number;
  highlighted: boolean;
  selected: boolean;
}

function graphNodePortPos(node: GraphNode, port: GraphPort) {
  if (port === 'top') return { x: node.x + NODE_W / 2, y: node.y };
  if (port === 'right') return { x: node.x + NODE_W, y: node.y + NODE_H / 2 };
  if (port === 'bottom') return { x: node.x + NODE_W / 2, y: node.y + NODE_H };
  return { x: node.x, y: node.y + NODE_H / 2 };
}

function graphNodePortLocal(port: GraphPort) {
  if (port === 'top') return { cx: NODE_W / 2, cy: 0 };
  if (port === 'right') return { cx: NODE_W, cy: NODE_H / 2 };
  if (port === 'bottom') return { cx: NODE_W / 2, cy: NODE_H };
  return { cx: 0, cy: NODE_H / 2 };
}

function graphPortNormal(port: GraphPort) {
  if (port === 'top') return { dx: 0, dy: -1 };
  if (port === 'right') return { dx: 1, dy: 0 };
  if (port === 'bottom') return { dx: 0, dy: 1 };
  return { dx: -1, dy: 0 };
}

function buildGraphPortBezier(
  x1: number,
  y1: number,
  p1: GraphPort,
  x2: number,
  y2: number,
  p2?: GraphPort,
  lateralOffset = 0
) {
  const dx = x2 - x1;
  const dy = y2 - y1;
  const dist = Math.hypot(dx, dy) || 1;
  const handle = Math.min(84, Math.max(24, dist * 0.36));
  const n1 = graphPortNormal(p1);
  const px = -dy / dist;
  const py = dx / dist;
  const c1x = x1 + n1.dx * handle + px * lateralOffset;
  const c1y = y1 + n1.dy * handle + py * lateralOffset;
  let c2x: number;
  let c2y: number;
  if (p2) {
    const n2 = graphPortNormal(p2);
    c2x = x2 + n2.dx * handle + px * lateralOffset;
    c2y = y2 + n2.dy * handle + py * lateralOffset;
  } else {
    c2x = x2 - dx * 0.25;
    c2y = y2 - dy * 0.25;
  }
  const midX = 0.125 * x1 + 0.375 * c1x + 0.375 * c2x + 0.125 * x2;
  const midY = 0.125 * y1 + 0.375 * c1y + 0.375 * c2y + 0.125 * y2;
  return {
    path: `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${c1x.toFixed(1)} ${c1y.toFixed(1)}, ${c2x.toFixed(1)} ${c2y.toFixed(1)}, ${x2.toFixed(1)} ${y2.toFixed(1)}`,
    midX,
    midY,
  };
}

const graphEdges = computed<GraphEdge[]>(() => {
  const byId = new Map(graphLayout.value.nodes.map((n) => [n.status.id, n]));
  const keySet = new Set(transitions.value.map((r) => trKey(r.fromStatusId, r.toStatusId)));
  const edges: GraphEdge[] = [];

  for (const rule of transitions.value) {
    const a = byId.get(rule.fromStatusId);
    const b = byId.get(rule.toStatusId);
    if (!a || !b) continue;

    let bestDist = Infinity;
    let bestA: { port: GraphPort; x: number; y: number } = { port: 'right', ...graphNodePortPos(a, 'right') };
    let bestB: { port: GraphPort; x: number; y: number } = { port: 'left', ...graphNodePortPos(b, 'left') };
    for (const sp of GRAPH_PORTS) {
      const pa = graphNodePortPos(a, sp);
      for (const tp of GRAPH_PORTS) {
        const pb = graphNodePortPos(b, tp);
        const d = Math.hypot(pb.x - pa.x, pb.y - pa.y);
        if (d < bestDist) {
          bestDist = d;
          bestA = { port: sp, x: pa.x, y: pa.y };
          bestB = { port: tp, x: pb.x, y: pb.y };
        }
      }
    }

    const hasReverse = keySet.has(trKey(rule.toStatusId, rule.fromStatusId));
    const curve = buildGraphPortBezier(
      bestA.x,
      bestA.y,
      bestA.port,
      bestB.x,
      bestB.y,
      bestB.port,
      hasReverse ? 18 : 0
    );
    const k = trKey(rule.fromStatusId, rule.toStatusId);

    edges.push({
      key: k,
      rule,
      path: curve.path,
      midX: curve.midX,
      midY: curve.midY,
      highlighted: graphDrag.value?.fromId === rule.fromStatusId,
      selected: selectedTransitionKey.value === k,
    });
  }

  return edges;
});

function clientToSvgPoint(clientX: number, clientY: number) {
  const svg = svgRef.value;
  if (!svg) return { x: 0, y: 0 };
  const rect = svg.getBoundingClientRect();
  if (!rect.width || !rect.height) return { x: 0, y: 0 };
  return {
    x: ((clientX - rect.left) / rect.width) * SVG_W,
    y: ((clientY - rect.top) / rect.height) * graphLayout.value.height,
  };
}

function findSnappedGraphPort(
  svgX: number,
  svgY: number,
  excludeId: string
): { toId: string; toPort: GraphPort; x: number; y: number } | null {
  const svg = svgRef.value;
  const rect = svg?.getBoundingClientRect();
  const scaleX = rect && rect.width ? rect.width / SVG_W : 1;
  const scaleY = rect && rect.height ? rect.height / graphLayout.value.height : 1;
  let best: { toId: string; toPort: GraphPort; x: number; y: number } | null = null;
  let bestScreenDist = GRAPH_SNAP_RADIUS_PX;
  for (const n of graphLayout.value.nodes) {
    if (n.status.id === excludeId || n.status.archived) continue;
    for (const port of GRAPH_PORTS) {
      const pos = graphNodePortPos(n, port);
      const screenDist = Math.hypot((svgX - pos.x) * scaleX, (svgY - pos.y) * scaleY);
      if (screenDist <= bestScreenDist) {
        bestScreenDist = screenDist;
        best = { toId: n.status.id, toPort: port, x: pos.x, y: pos.y };
      }
    }
  }
  return best;
}

function onGraphPortMouseDown(node: GraphNode, port: GraphPort, event: MouseEvent) {
  if (!editable.value) return;
  event.preventDefault();
  event.stopPropagation();
  const start = graphNodePortPos(node, port);
  const pt = clientToSvgPoint(event.clientX, event.clientY);
  graphDrag.value = {
    fromId: node.status.id,
    fromPort: port,
    startX: start.x,
    startY: start.y,
    curX: pt.x,
    curY: pt.y,
    snappedTarget: null,
  };
  window.addEventListener('mousemove', onGraphDragMove);
  window.addEventListener('mouseup', onGraphDragEnd);
}

function onGraphDragMove(event: MouseEvent) {
  const drag = graphDrag.value;
  if (!drag) return;
  const pt = clientToSvgPoint(event.clientX, event.clientY);
  drag.curX = pt.x;
  drag.curY = pt.y;
  drag.snappedTarget = findSnappedGraphPort(pt.x, pt.y, drag.fromId);
}

function onGraphDragEnd(event: MouseEvent) {
  window.removeEventListener('mousemove', onGraphDragMove);
  window.removeEventListener('mouseup', onGraphDragEnd);
  const drag = graphDrag.value;
  graphDrag.value = null;
  if (!drag) return;
  const pt = clientToSvgPoint(event.clientX, event.clientY);
  const snap = drag.snappedTarget || findSnappedGraphPort(pt.x, pt.y, drag.fromId);
  if (!snap || snap.toId === drag.fromId) return;
  addTransitionPair(drag.fromId, snap.toId);
}

const activeGraphDragPath = computed(() => {
  const drag = graphDrag.value;
  if (!drag) return null;
  if (drag.snappedTarget) {
    return buildGraphPortBezier(
      drag.startX,
      drag.startY,
      drag.fromPort,
      drag.snappedTarget.x,
      drag.snappedTarget.y,
      drag.snappedTarget.toPort
    ).path;
  }
  return buildGraphPortBezier(drag.startX, drag.startY, drag.fromPort, drag.curX, drag.curY).path;
});

function isGraphPortSnapped(statusId: string, port: GraphPort) {
  return graphDrag.value?.snappedTarget?.toId === statusId && graphDrag.value?.snappedTarget?.toPort === port;
}

function isGraphPortSource(statusId: string, port: GraphPort) {
  return graphDrag.value?.fromId === statusId && graphDrag.value?.fromPort === port;
}

function onGraphEdgeClick(edge: GraphEdge) {
  selectedTransitionKey.value = selectedTransitionKey.value === edge.key ? null : edge.key;
}

const isDirty = computed(() => {
  if (name.value.trim() !== props.type.name) return true;
  if (color.value !== props.type.color) return true;
  if (initialStatusId.value !== props.type.initialStatusId) return true;
  if (JSON.stringify([...requiredOnCreate.value].sort()) !== JSON.stringify([...(props.type.requiredOnCreate || [])].sort())) return true;
  if (JSON.stringify([...allowedChildTypeIds.value].sort()) !== JSON.stringify([...(props.type.allowedChildTypeIds || [])].sort())) return true;
  const norm = (list: TransitionDef[]) =>
    list.map((r) => `${r.fromStatusId}:${r.toStatusId}:${[...(r.requiredFieldIds || [])].sort().join(',')}`);
  return JSON.stringify(norm(transitions.value)) !== JSON.stringify(norm(props.type.transitions));
});

function buildPayload() {
  return {
    name: name.value.trim(),
    color: color.value,
    initialStatusId: initialStatusId.value,
    requiredOnCreate: requiredOnCreate.value,
    allowedChildTypeIds: allowedChildTypeIds.value,
    transitions: transitions.value,
  };
}

async function save() {
  if (!editable.value || !name.value.trim() || !isDirty.value) return;
  if (saving.value) {
    saveQueued = true;
    return;
  }
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  saving.value = true;
  savedIndicator.value = false;
  try {
    const result = await mutate(
      `/api/ui/projects/${props.project.id}/types/${props.type.id}`,
      'PATCH',
      buildPayload()
    );
    if (result.ok) {
      savedIndicator.value = true;
      emit('saved');
    }
  } finally {
    saving.value = false;
    if (saveQueued) {
      saveQueued = false;
      if (isDirty.value && name.value.trim()) void save();
    }
  }
}

function scheduleAutoSave() {
  if (syncing || !editable.value || !name.value.trim() || !isDirty.value) return;
  savedIndicator.value = false;
  if (autoSaveTimer !== null) window.clearTimeout(autoSaveTimer);
  autoSaveTimer = window.setTimeout(() => {
    autoSaveTimer = null;
    void save();
  }, 400);
}

watch(
  [name, color, initialStatusId, requiredOnCreate, allowedChildTypeIds, transitions],
  scheduleAutoSave,
  { deep: true }
);

const unregisterTypeFlusher = registerActiveFieldFlusher(({ keepalive }) => {
  if (!editable.value || !isDirty.value || !name.value.trim()) return;
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  const url = `/api/ui/projects/${props.project.id}/types/${props.type.id}`;
  if (keepalive) {
    sendKeepaliveJson(url, 'PATCH', buildPayload());
    return;
  }
  return save();
});

onUnmounted(() => {
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  unregisterTypeFlusher();
  window.removeEventListener('mousemove', onGraphDragMove);
  window.removeEventListener('mouseup', onGraphDragEnd);
});
</script>

<template>
  <form class="wf-editor" @submit.prevent="save">
    <!-- Basic Type Properties -->
    <div class="wf-card">
      <div class="wf-card-title">{{ en ? 'General' : 'Основные параметры типа' }}</div>
      <div class="wf-basic-grid">
        <div class="field-group">
          <label class="field-label">{{ en ? 'Type name' : 'Название типа' }} <span class="field-required">*</span></label>
          <input v-model="name" class="input input-sm" required maxlength="120" :disabled="!editable" />
        </div>
        <div class="field-group">
          <label class="field-label">{{ en ? 'Initial status' : 'Начальный статус' }}</label>
          <ComboBox v-model="initialStatusId" :options="targets" size="sm" :disabled="!editable" />
        </div>
        <div class="field-group">
          <label class="field-label">{{ en ? 'Color' : 'Цвет индикатора' }}</label>
          <div class="wf-color-row">
            <button
              v-for="preset in TYPE_COLOR_PRESETS"
              :key="preset"
              type="button"
              class="color-swatch"
              :class="{ active: color.toLowerCase() === preset }"
              :style="{ background: preset }"
              :disabled="!editable"
              @click="color = preset"
            ></button>
            <input
              v-model="color"
              type="color"
              class="wf-color-picker"
              :disabled="!editable"
              :aria-label="en ? 'Custom color' : 'Произвольный цвет'"
            />
          </div>
        </div>
      </div>
    </div>

    <!-- Visual Workflow Transition Graph -->
    <div class="wf-card">
      <div class="wf-card-head">
        <div style="display:flex;align-items:center;gap:6px">
          <GitBranch :size="13" style="color:var(--accent-text)" />
          <span class="wf-card-title" style="margin:0">
            {{ en ? 'Transition graph' : 'Граф переходов статусов' }}
          </span>
          <span class="badge mono">{{ transitions.length }}</span>
        </div>
        <div v-if="editable" style="display:flex;align-items:center;gap:6px">
          <button type="button" class="btn btn-sm" @click="connectAllActiveStatuses">
            {{ en ? 'Allow all transitions' : 'Разрешить все переходы' }}
          </button>
        </div>
      </div>

      <div class="wf-graph-hint">
        <template v-if="graphDrag">
          <strong>{{ statusById(graphDrag.fromId)?.name }}</strong> →
          {{ graphDrag.snappedTarget ? statusById(graphDrag.snappedTarget.toId)?.name : (en ? 'move close to a port circle on another status and release' : 'подведите стрелку к кружку другого статуса и отпустите') }}
        </template>
        <template v-else>
          {{ en ? 'Drag from a status port circle to another status port circle to create a transition. Click any arrow to configure required fields.' : 'Потяните от кружка одного статуса к кружку другого статуса, чтобы создать переход. Клик по стрелке выделяет переход в списке ниже.' }}
        </template>
      </div>

      <div class="wf-graph-box" :class="{ 'is-connecting': graphDrag !== null }">
        <svg
          ref="svgRef"
          :viewBox="`0 0 ${SVG_W} ${graphLayout.height}`"
          class="wf-graph-svg"
          role="img"
          :aria-label="en ? 'Workflow transition graph' : 'Граф переходов статусов'"
        >
          <defs>
            <marker id="wf-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
              <path d="M 0 1.5 L 10 5 L 0 8.5 z" class="wf-arrow-fill" />
            </marker>
            <marker id="wf-arrow-active" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6.5" markerHeight="6.5" orient="auto-start-reverse">
              <path d="M 0 1.5 L 10 5 L 0 8.5 z" class="wf-arrow-fill-active" />
            </marker>
          </defs>

          <!-- Edges -->
          <g v-for="edge in graphEdges" :key="edge.key" class="wf-edge-group" @click="onGraphEdgeClick(edge)">
            <path :d="edge.path" class="wf-edge-hit" />
            <path
              :d="edge.path"
              class="wf-edge-path"
              :class="{ highlighted: edge.highlighted || edge.selected, selected: edge.selected }"
              :marker-end="edge.highlighted || edge.selected ? 'url(#wf-arrow-active)' : 'url(#wf-arrow)'"
            />
            <g v-if="edge.rule.requiredFieldIds.length > 0" :transform="`translate(${edge.midX}, ${edge.midY})`">
              <rect x="-13" y="-9" width="26" height="18" rx="4" class="wf-edge-badge-bg" />
              <text text-anchor="middle" dy="3.5" class="wf-edge-badge-text">*{{ edge.rule.requiredFieldIds.length }}</text>
            </g>
          </g>

          <!-- Status Nodes -->
          <g
            v-for="node in graphLayout.nodes"
            :key="node.status.id"
            class="wf-node-group"
            :class="{
              selected: graphDrag?.fromId === node.status.id,
              'drop-target': graphDrag?.snappedTarget?.toId === node.status.id,
              initial: node.isInitial,
              archived: node.status.archived,
            }"
            :transform="`translate(${node.x}, ${node.y})`"
          >
            <rect :width="NODE_W" :height="NODE_H" rx="4" class="wf-node-rect" />
            <circle cx="14" :cy="NODE_H / 2" r="4.5" :fill="node.status.color" />
            <text x="26" :y="NODE_H / 2 + 4" class="wf-node-label">
              {{ node.status.name.length > 15 ? `${node.status.name.slice(0, 14)}…` : node.status.name }}
            </text>
            <g v-if="node.isInitial" :transform="`translate(${NODE_W - 44}, -9)`">
              <rect width="42" height="15" rx="3" class="wf-start-pill" />
              <text x="21" y="10.5" text-anchor="middle" class="wf-start-pill-text">
                {{ en ? 'Start' : 'Старт' }}
              </text>
            </g>
            <!-- Port Circles -->
            <template v-if="editable">
              <circle
                v-for="port in GRAPH_PORTS"
                :key="port"
                :cx="graphNodePortLocal(port).cx"
                :cy="graphNodePortLocal(port).cy"
                :r="isGraphPortSnapped(node.status.id, port) || isGraphPortSource(node.status.id, port) ? 5.5 : 4.2"
                class="wf-port"
                :class="{
                  'snap-target': isGraphPortSnapped(node.status.id, port),
                  'snap-source': isGraphPortSource(node.status.id, port),
                }"
                @mousedown="onGraphPortMouseDown(node, port, $event)"
              />
            </template>
          </g>

          <!-- Live drag rubber-band arrow -->
          <path
            v-if="graphDrag && activeGraphDragPath"
            :d="activeGraphDragPath"
            fill="none"
            class="wf-drag-line"
            marker-end="url(#wf-arrow-active)"
          />
        </svg>
      </div>

      <!-- Add Transition Row -->
      <div v-if="editable" class="wf-add-transition-row">
        <div style="flex:1;min-width:150px">
          <ComboBox v-model="newFromStatusId" :options="sources" size="sm" :placeholder="en ? 'From status' : 'Из статуса'" />
        </div>
        <ArrowRight :size="14" style="color:var(--text-muted);flex-shrink:0" />
        <div style="flex:1;min-width:150px">
          <ComboBox
            v-model="newToStatusId"
            :options="targets.filter((s) => s.value !== newFromStatusId)"
            size="sm"
            :placeholder="en ? 'To status' : 'В статус'"
          />
        </div>
        <button
          type="button"
          class="btn btn-sm"
          :disabled="!newFromStatusId || !newToStatusId || newFromStatusId === newToStatusId"
          @click="addSelectedTransition"
        >
          <Plus :size="12" />
          <span>{{ en ? 'Add transition' : 'Добавить переход' }}</span>
        </button>
      </div>

      <!-- Transitions List & Per-Transition Required Fields -->
      <div v-if="transitions.length" class="wf-transitions-list">
        <div
          v-for="(rule, index) in transitions"
          :key="`${rule.fromStatusId}:${rule.toStatusId}:${index}`"
          class="wf-transition-item"
          :class="{ selected: selectedTransitionKey === trKey(rule.fromStatusId, rule.toStatusId) }"
          @click="selectedTransitionKey = trKey(rule.fromStatusId, rule.toStatusId)"
        >
          <div class="wf-transition-main">
            <span class="wf-status-pill">
              <span class="status-dot" :style="{ background: statusById(rule.fromStatusId)?.color || '#94a3b8' }"></span>
              <span>{{ statusById(rule.fromStatusId)?.name || rule.fromStatusId }}</span>
            </span>
            <ArrowRight :size="13" style="color:var(--text-muted);flex-shrink:0" />
            <span class="wf-status-pill">
              <span class="status-dot" :style="{ background: statusById(rule.toStatusId)?.color || '#94a3b8' }"></span>
              <span>{{ statusById(rule.toStatusId)?.name || rule.toStatusId }}</span>
            </span>
            <span v-if="rule.requiredFieldIds.length" class="badge badge-accent" style="margin-left:auto">
              {{ en ? `Required: ${rule.requiredFieldIds.length}` : `Обяз. полей: ${rule.requiredFieldIds.length}` }}
            </span>
            <button
              v-if="editable"
              type="button"
              class="btn btn-ghost btn-sm"
              style="padding:0 5px"
              :style="!rule.requiredFieldIds.length ? 'margin-left:auto' : ''"
              :aria-label="en ? 'Remove transition' : 'Удалить переход'"
              @click.stop="removeTransitionAt(index)"
            >
              <Trash2 :size="12" />
            </button>
          </div>
          <div class="wf-transition-reqs">
            <span class="wf-req-caption">{{ en ? 'Required fields:' : 'Обязательные поля:' }}</span>
            <button
              v-for="field in requirements"
              :key="field.id"
              type="button"
              class="wf-chip"
              :class="{ active: rule.requiredFieldIds.includes(field.id) }"
              :disabled="!editable"
              @click.stop="toggleInList(rule.requiredFieldIds, field.id)"
            >
              <Check v-if="rule.requiredFieldIds.includes(field.id)" :size="10" />
              <span>{{ field.name }}</span>
            </button>
          </div>
        </div>
      </div>
      <div v-else class="wf-empty-note">
        {{ en ? 'No transitions configured yet. Click two statuses on the graph or use the form above.' : 'Переходы ещё не настроены. Кликните два статуса на графе или добавьте переход выше.' }}
      </div>
    </div>

    <!-- Required on Creation & Hierarchy -->
    <div class="wf-two-cards">
      <div class="wf-card">
        <div class="wf-card-title">{{ en ? 'Required on creation' : 'Обязательные поля при создании' }}</div>
        <div class="wf-chip-grid">
          <button
            v-for="field in requirements"
            :key="field.id"
            type="button"
            class="wf-chip"
            :class="{ active: requiredOnCreate.includes(field.id) }"
            :disabled="!editable"
            @click="toggleInList(requiredOnCreate, field.id)"
          >
            <Check v-if="requiredOnCreate.includes(field.id)" :size="11" />
            <span>{{ field.name }}</span>
          </button>
        </div>
      </div>

      <div class="wf-card">
        <div class="wf-card-title">{{ en ? 'Allowed subtask types' : 'Допустимые типы подзадач' }}</div>
        <div class="wf-chip-grid">
          <button
            v-for="child in project.issueTypes"
            :key="child.id"
            type="button"
            class="wf-chip"
            :class="{ active: allowedChildTypeIds.includes(child.id) }"
            :disabled="!editable"
            @click="toggleInList(allowedChildTypeIds, child.id)"
          >
            <span class="status-dot" :style="{ background: child.color }"></span>
            <span>{{ child.name }}</span>
          </button>
        </div>
      </div>
    </div>

    <div v-if="editable" class="wf-save-bar">
      <span v-if="saving" class="badge">
        {{ en ? 'Saving...' : 'Сохранение...' }}
      </span>
      <span v-else-if="savedIndicator && !isDirty" class="badge">
        {{ en ? 'Saved automatically' : 'Сохранено автоматически' }}
      </span>
      <span v-else-if="isDirty && !name.trim()" class="badge badge-warning">
        {{ en ? 'Type name is required' : 'Укажите название типа' }}
      </span>
      <span v-else class="muted-line" style="font-size:12px">
        {{ en ? 'Changes are saved automatically' : 'Изменения сохраняются автоматически' }}
      </span>
    </div>
  </form>
</template>
