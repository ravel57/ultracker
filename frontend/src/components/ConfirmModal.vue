<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue';
import { AlertTriangle, X } from 'lucide-vue-next';
import { confirmState, settleConfirm } from '../confirm';
import { locale, t } from '../i18n';

const confirmBtnRef = ref<HTMLButtonElement | null>(null);

const resolvedTitle = computed(
  () => confirmState.title || (locale.value === 'en' ? 'Confirm action' : 'Подтверждение действия')
);
const resolvedConfirmLabel = computed(
  () => confirmState.confirmLabel || (confirmState.danger ? t('common.delete') : t('common.confirm'))
);
const resolvedCancelLabel = computed(() => confirmState.cancelLabel || t('common.cancel'));

function onKeyDown(e: KeyboardEvent) {
  if (!confirmState.open) return;
  if (e.key === 'Escape') {
    e.preventDefault();
    e.stopPropagation();
    settleConfirm(false);
  }
}

watch(
  () => confirmState.open,
  (isOpen) => {
    if (isOpen) {
      window.addEventListener('keydown', onKeyDown, true);
      nextTick(() => confirmBtnRef.value?.focus());
    } else {
      window.removeEventListener('keydown', onKeyDown, true);
    }
  }
);

onUnmounted(() => {
  window.removeEventListener('keydown', onKeyDown, true);
});
</script>

<template>
  <div
    v-if="confirmState.open"
    class="modal-backdrop confirm-modal-backdrop"
    role="alertdialog"
    aria-modal="true"
    :aria-label="resolvedTitle"
    @click.self="settleConfirm(false)"
  >
    <div class="modal-box" style="max-width:420px">
      <div class="modal-head">
        <span style="display:inline-flex;align-items:center;gap:7px">
          <AlertTriangle v-if="confirmState.danger" :size="14" style="color:var(--danger)" />
          <span>{{ resolvedTitle }}</span>
        </span>
        <button type="button" class="btn btn-ghost btn-sm" :aria-label="t('common.close')" @click="settleConfirm(false)">
          <X :size="14" />
        </button>
      </div>
      <div class="modal-body">
        <p class="confirm-modal-message">{{ confirmState.message }}</p>
        <div class="modal-foot">
          <button type="button" class="btn btn-sm" @click="settleConfirm(false)">
            {{ resolvedCancelLabel }}
          </button>
          <button
            ref="confirmBtnRef"
            type="button"
            class="btn btn-sm"
            :class="confirmState.danger ? 'btn-danger' : 'btn-primary'"
            @click="settleConfirm(true)"
          >
            {{ resolvedConfirmLabel }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
