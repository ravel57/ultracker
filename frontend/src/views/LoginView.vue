<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { AlertCircle, CheckCircle2, Globe, LogIn, ShieldCheck, Terminal } from 'lucide-vue-next';
import { locale, setLocale, t } from '../i18n';
import { login, setupInitialAdmin, store } from '../store';

const route = useRoute();
const router = useRouter();

const username = ref('');
const password = ref('');
const loading = ref(false);
const errorMsg = ref('');

const setupForm = reactive({
  name: '',
  handle: '',
  email: '',
  password: '',
  workspaceName: '',
});

const oidcError = computed(() => {
  if (route.query.oidc === 'unlinked') return locale.value === 'en' ? 'Your account is not linked. Contact your workspace administrator.' : 'Учётная запись не привязана. Обратитесь к администратору.';
  if (route.query.oidc === 'failed') return locale.value === 'en' ? 'Could not sign in with Keycloak.' : 'Не удалось войти через Keycloak.';
  return '';
});

const showLogoutBanner = computed(() => route.query.logout === 'true' && !errorMsg.value);

async function submitLogin() {
  if (!username.value.trim() || !password.value) return;
  loading.value = true;
  errorMsg.value = '';
  const res = await login(username.value.trim(), password.value);
  loading.value = false;
  if (!res.ok) {
    errorMsg.value = res.error || (locale.value === 'en' ? 'Invalid credentials.' : 'Неверный логин или пароль.');
    return;
  }
  const target =
    typeof route.query.redirect === 'string' && route.query.redirect.startsWith('/')
      ? route.query.redirect
      : '/';
  router.replace(target);
}

async function submitSetup() {
  loading.value = true;
  errorMsg.value = '';
  const res = await setupInitialAdmin({ ...setupForm });
  loading.value = false;
  if (!res.ok) {
    errorMsg.value = res.error || (locale.value === 'en' ? 'Failed to create admin.' : 'Не удалось создать администратора.');
    return;
  }
  router.replace('/');
}
</script>

<template>
  <div class="login-body">
    <div class="login-shell">
      <div class="login-box panel-surface">
        <div class="login-head">
          <div class="brand-row">
            <Terminal :size="16" class="brand-icon" />
            <span class="brand-name">ULTracker</span>
          </div>
          <div style="display:flex;align-items:center;gap:6px">
            <span class="badge mono">{{ store.needsSetup ? t('auth.titleSetup') : t('auth.titleLogin') }}</span>
            <button
              type="button"
              class="btn btn-ghost btn-sm mono"
              style="padding:0 6px"
              @click="setLocale(locale === 'ru' ? 'en' : 'ru')"
            >
              <Globe :size="12" />
              <span>{{ locale.toUpperCase() }}</span>
            </button>
          </div>
        </div>

        <div v-if="errorMsg || oidcError" class="login-alert login-alert-error">
          <AlertCircle :size="14" style="flex-shrink:0" />
          <span>{{ errorMsg || oidcError }}</span>
        </div>

        <div v-else-if="showLogoutBanner && !store.needsSetup" class="login-alert login-alert-info">
          <CheckCircle2 :size="14" style="flex-shrink:0" />
          <span>{{ t('auth.loggedOut') }}</span>
        </div>

        <form v-if="store.needsSetup" class="login-form" @submit.prevent="submitSetup">
          <div class="field-group">
            <label class="field-label" for="setup-name">{{ t('auth.fullName') }} <span class="field-required">*</span></label>
            <input id="setup-name" v-model="setupForm.name" type="text" class="input" required autofocus />
          </div>

          <div class="field-group">
            <label class="field-label" for="setup-handle">{{ t('common.login') }} <span class="field-required">*</span></label>
            <input id="setup-handle" v-model="setupForm.handle" type="text" class="input mono" required autocomplete="username" placeholder="admin" />
          </div>

          <div class="field-group">
            <label class="field-label" for="setup-email">{{ t('common.email') }} <span class="field-required">*</span></label>
            <input id="setup-email" v-model="setupForm.email" type="email" class="input" required autocomplete="email" placeholder="admin@example.com" />
          </div>

          <div class="field-group">
            <label class="field-label" for="setup-password">{{ t('common.password') }} <span class="field-required">*</span></label>
            <input id="setup-password" v-model="setupForm.password" type="password" class="input" required minlength="4" autocomplete="new-password" placeholder="••••" />
          </div>

          <div class="field-group">
            <label class="field-label" for="setup-ws">{{ t('auth.workspaceName') }}</label>
            <input id="setup-ws" v-model="setupForm.workspaceName" type="text" class="input" :placeholder="t('modal.workspacePlaceholder')" />
          </div>

          <button type="submit" class="btn btn-primary" style="width:100%;margin-top:4px" :disabled="loading">
            <ShieldCheck :size="14" />
            <span>{{ loading ? t('auth.submitting') : t('auth.submitSetup') }}</span>
          </button>
        </form>

        <form v-else class="login-form" @submit.prevent="submitLogin">
          <div class="field-group">
            <label class="field-label" for="login-username">{{ t('auth.loginOrEmail') }}</label>
            <input
              id="login-username"
              v-model="username"
              type="text"
              class="input"
              required
              autofocus
              autocomplete="username"
            />
          </div>

          <div class="field-group">
            <label class="field-label" for="login-password">{{ t('common.password') }}</label>
            <input
              id="login-password"
              v-model="password"
              type="password"
              class="input"
              required
              autocomplete="current-password"
            />
          </div>

          <button type="submit" class="btn btn-primary" style="width:100%;margin-top:4px" :disabled="loading">
            <LogIn :size="14" />
            <span>{{ loading ? t('auth.submitting') : t('auth.submitLogin') }}</span>
          </button>
        </form>
        <a v-if="!store.needsSetup && store.oidcEnabled" href="/oauth2/authorization/ultracker" class="btn" style="width:100%;margin-top:12px">
          <ShieldCheck :size="14" />{{ locale === 'en' ? 'Sign in with Keycloak' : 'Войти через Keycloak' }}
        </a>
      </div>
    </div>
  </div>
</template>
