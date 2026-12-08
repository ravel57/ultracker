<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { AlertTriangle, CheckCircle2, LogOut, Mail, Terminal } from 'lucide-vue-next';
import { apiRequest } from '../api';
import { t } from '../i18n';
import { logout, mutate, roleLabel, store } from '../store';
import type { InvitationDetails } from '../types';

const route = useRoute();
const router = useRouter();

const token = computed(() => String(route.params.token || ''));
const loading = ref(true);
const submitting = ref(false);
const errorText = ref('');
const details = ref<InvitationDetails | null>(null);

const canAccept = computed(() => {
  const d = details.value;
  if (!d) return false;
  return d.status === 'pending' && !d.expired && d.emailMatches;
});

async function loadDetails() {
  loading.value = true;
  errorText.value = '';
  const res = await apiRequest<InvitationDetails>(`/api/ui/invitations/${encodeURIComponent(token.value)}`);
  if (!res.ok || !res.data) {
    errorText.value = res.error || t('common.notFound');
    details.value = null;
  } else {
    details.value = res.data;
  }
  loading.value = false;
}

async function onAccept() {
  if (!canAccept.value) return;
  submitting.value = true;
  const res = await mutate(
    `/api/ui/invitations/${encodeURIComponent(token.value)}/accept`,
    'POST',
    undefined,
    t('invite.acceptBtn')
  );
  submitting.value = false;
  if (res.ok) {
    router.push('/');
  } else if (res.error) {
    errorText.value = res.error;
  }
}

async function onSwitchAccount() {
  await logout();
  router.push({ path: '/login', query: { redirect: route.fullPath } });
}

onMounted(loadDetails);
</script>

<template>
  <section class="settings-page">
    <header class="view-topbar">
      <div class="topbar-left">
        <Mail :size="14" style="color:var(--text-secondary)" />
        <span class="view-title">{{ t('invite.title') }}</span>
      </div>
    </header>

    <div class="settings-scroll" style="display:flex;justify-content:center;padding:32px 16px">
      <div class="flat-section" style="width:100%;max-width:520px;border:1px solid var(--border-subtle);border-radius:var(--radius-md)">
        <div class="sec-head-line">
          <span class="sec-label" style="display:inline-flex;align-items:center;gap:6px">
            <Terminal :size="13" />
            <span>ULTracker</span>
          </span>
          <span v-if="details" class="badge">{{ roleLabel(details.role) }}</span>
        </div>

        <div v-if="loading" class="empty-state">{{ t('common.loading') }}</div>

        <div v-else-if="!details" style="display:flex;flex-direction:column;gap:12px">
          <div class="badge badge-danger" style="padding:8px 10px;white-space:normal;display:flex;align-items:center;gap:8px">
            <AlertTriangle :size="14" style="flex-shrink:0" />
            <span>{{ errorText }}</span>
          </div>
          <div>
            <RouterLink to="/" class="btn btn-sm">{{ t('invite.goHome') }}</RouterLink>
          </div>
        </div>

        <div v-else style="display:flex;flex-direction:column;gap:12px">
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.workspace') }}</div>
            <div class="setting-val" style="font-weight:600">{{ details.workspaceName }}</div>
          </div>
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.invitedBy') }}</div>
            <div class="setting-val">{{ details.invitedByName }}</div>
          </div>
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.role') }}</div>
            <div class="setting-val"><span class="badge badge-accent">{{ roleLabel(details.role) }}</span></div>
          </div>
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.forEmail') }}</div>
            <div class="setting-val mono">{{ details.email }}</div>
          </div>
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.signedInAs') }}</div>
            <div class="setting-val mono">
              {{ store.state?.currentUser.name }} ({{ details.currentUserEmail }})
            </div>
          </div>
          <div class="setting-row">
            <div class="setting-key">{{ t('invite.expiresAt') }}</div>
            <div class="setting-val mono">{{ details.expiresAt.slice(0, 16).replace('T', ' ') }} UTC</div>
          </div>

          <div v-if="details.status === 'accepted'" class="badge badge-success" style="padding:8px 10px;display:flex;align-items:center;gap:6px">
            <CheckCircle2 :size="14" />
            <span>{{ t('invite.acceptedInfo') }}</span>
          </div>
          <div v-else-if="details.status === 'revoked'" class="badge badge-danger" style="padding:8px 10px;display:flex;align-items:center;gap:6px">
            <AlertTriangle :size="14" />
            <span>{{ t('invite.revokedError') }}</span>
          </div>
          <div v-else-if="details.expired" class="badge badge-danger" style="padding:8px 10px;display:flex;align-items:center;gap:6px">
            <AlertTriangle :size="14" />
            <span>{{ t('invite.expiredError') }}</span>
          </div>
          <div v-else-if="!details.emailMatches" class="badge badge-warning" style="padding:8px 10px;white-space:normal;display:flex;align-items:center;gap:6px">
            <AlertTriangle :size="14" style="flex-shrink:0" />
            <span>{{ t('invite.mismatchError') }}</span>
          </div>
          <div v-if="errorText" class="badge badge-danger" style="padding:8px 10px;white-space:normal">
            {{ errorText }}
          </div>

          <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-top:6px">
            <button
              v-if="canAccept"
              type="button"
              class="btn btn-primary btn-sm"
              :disabled="submitting"
              @click="onAccept"
            >
              <CheckCircle2 :size="13" />
              <span>{{ submitting ? t('auth.submitting') : t('invite.acceptBtn') }}</span>
            </button>
            <button
              v-if="!details.emailMatches && details.status === 'pending' && !details.expired"
              type="button"
              class="btn btn-sm"
              @click="onSwitchAccount"
            >
              <LogOut :size="12" />
              <span>{{ t('invite.switchAccount') }}</span>
            </button>
            <RouterLink to="/" class="btn btn-ghost btn-sm">{{ t('invite.goHome') }}</RouterLink>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
