<script setup lang="ts">
import { computed } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ArrowLeft, Home, RefreshCw, Terminal } from 'lucide-vue-next';
import { locale } from '../i18n';
import { store } from '../store';

const props = withDefaults(
  defineProps<{
    code?: number;
    title?: string;
    description?: string;
    path?: string;
    showHome?: boolean;
    showBack?: boolean;
    showRetry?: boolean;
    standalone?: boolean;
  }>(),
  {
    code: 404,
    showHome: true,
    showBack: true,
    showRetry: undefined,
    standalone: false,
  }
);

const emit = defineEmits<{
  (e: 'retry'): void;
}>();

const route = useRoute();
const router = useRouter();

const normalizedCode = computed(() => {
  const c = Number(props.code);
  if (!Number.isFinite(c) || c < 400 || c > 599) return 404;
  return Math.trunc(c);
});

const isServerError = computed(() => normalizedCode.value >= 500);
const isAuthError = computed(() => normalizedCode.value === 401 || normalizedCode.value === 403);
const shouldShowRetry = computed(() => (props.showRetry !== undefined ? props.showRetry : isServerError.value));

const displayPath = computed(() => props.path || route.fullPath || '/');

const defaultCopy = computed(() => {
  const en = locale.value === 'en';
  const code = normalizedCode.value;
  switch (code) {
    case 400:
      return {
        title: en ? 'Bad request' : 'Некорректный запрос',
        desc: en
          ? 'The server could not process this request due to invalid parameters or payload.'
          : 'Сервер не смог обработать запрос из-за неверных параметров или формата данных.',
      };
    case 401:
      return {
        title: en ? 'Authentication required' : 'Требуется авторизация',
        desc: en
          ? 'Sign in to your account to view this page or resource.'
          : 'Для просмотра этой страницы необходимо войти в учётную запись.',
      };
    case 403:
      return {
        title: en ? 'Access denied' : 'Доступ запрещён',
        desc: en
          ? 'Your account does not have sufficient permissions to access this workspace, project, or section.'
          : 'У вашей учётной записи недостаточно прав для просмотра этого раздела или объекта.',
      };
    case 404:
      return {
        title: en ? 'Page not found' : 'Страница не найдена',
        desc: en
          ? 'The requested page, task, board, or project does not exist or has been moved.'
          : 'Запрошенная страница, задача, доска или проект не найдены либо были перемещены.',
      };
    case 405:
      return {
        title: en ? 'Method not allowed' : 'Метод не поддерживается',
        desc: en
          ? 'This HTTP method is not allowed for the requested endpoint.'
          : 'Используемый HTTP-метод недопустим для данного адреса.',
      };
    case 408:
      return {
        title: en ? 'Request timeout' : 'Истекло время ожидания',
        desc: en
          ? 'The server timed out waiting for the request. Please try again.'
          : 'Сервер не дождался завершения запроса. Повторите попытку.',
      };
    case 429:
      return {
        title: en ? 'Too many requests' : 'Слишком много запросов',
        desc: en
          ? 'Rate limit exceeded. Wait a moment and try again.'
          : 'Вы отправили слишком много запросов подряд. Подождите немного и повторите попытку.',
      };
    case 500:
      return {
        title: en ? 'Internal server error' : 'Внутренняя ошибка сервера',
        desc: en
          ? 'An unexpected error occurred on the server. Try refreshing the page.'
          : 'На стороне сервера произошла непредвиденная ошибка. Попробуйте обновить страницу.',
      };
    case 502:
      return {
        title: en ? 'Bad gateway' : 'Ошибка шлюза',
        desc: en
          ? 'The upstream service returned an invalid response. Please try again shortly.'
          : 'Вышестоящий сервис вернул некорректный ответ. Повторите попытку чуть позже.',
      };
    case 503:
      return {
        title: en ? 'Service unavailable' : 'Сервис временно недоступен',
        desc: en
          ? 'The server is temporarily overloaded or under maintenance. Please retry shortly.'
          : 'Сервер временно перегружен или находится на обслуживании. Повторите попытку чуть позже.',
      };
    case 504:
      return {
        title: en ? 'Gateway timeout' : 'Превышено время ожидания шлюза',
        desc: en
          ? 'The upstream service did not respond in time. Try again in a few moments.'
          : 'Вышестоящий сервис не ответил вовремя. Повторите попытку через несколько секунд.',
      };
    default:
      if (code >= 500) {
        return {
          title: en ? 'Server error' : 'Ошибка сервера',
          desc: en
            ? 'Something went wrong on the server. Please try again later.'
            : 'На стороне сервера произошла ошибка. Повторите попытку позже.',
        };
      }
      return {
        title: en ? 'Request error' : 'Ошибка запроса',
        desc: en
          ? 'Check the URL or request parameters and try again.'
          : 'Проверьте адрес или параметры запроса и повторите попытку.',
      };
  }
});

const resolvedTitle = computed(() => props.title || defaultCopy.value.title);
const resolvedDesc = computed(() => props.description || defaultCopy.value.desc);
const categoryLabel = computed(() => (isServerError.value ? 'SERVER ERROR' : 'CLIENT ERROR'));

function goHome() {
  if (!store.authenticated) {
    router.push('/login');
  } else {
    router.push('/');
  }
}

function goBack() {
  if (window.history.length > 1) {
    router.back();
  } else {
    goHome();
  }
}

function onRetry() {
  emit('retry');
  if (isServerError.value) {
    window.location.reload();
  }
}
</script>

<template>
  <section class="error-page" :class="{ 'error-page--full': standalone }" role="alert">
    <article class="error-card">
      <div class="error-card-top">
        <div class="error-brand">
          <Terminal :size="14" class="brand-icon" />
          <span class="mono">ULTasker</span>
        </div>
        <span class="badge mono" :class="isServerError ? 'badge-danger' : 'badge-warning'">
          HTTP {{ normalizedCode }} · {{ categoryLabel }}
        </span>
      </div>

      <div class="error-illustration" aria-hidden="true">
        <!-- 5xx: Disconnected server rack nodes -->
        <svg v-if="isServerError" viewBox="0 0 240 100" class="error-svg">
          <rect x="20" y="18" width="72" height="64" rx="4" class="err-box" />
          <line x1="32" y1="34" x2="80" y2="34" class="err-line" />
          <line x1="32" y1="48" x2="70" y2="48" class="err-line" />
          <circle cx="35" cy="66" r="3.5" class="err-dot-danger" />
          <circle cx="47" cy="66" r="3.5" class="err-dot-muted" />
          <rect x="148" y="18" width="72" height="64" rx="4" class="err-box" />
          <line x1="160" y1="34" x2="208" y2="34" class="err-line" />
          <line x1="160" y1="48" x2="196" y2="48" class="err-line" />
          <circle cx="163" cy="66" r="3.5" class="err-dot-muted" />
          <circle cx="175" cy="66" r="3.5" class="err-dot-muted" />
          <path d="M 92 50 L 111 50" class="err-dash" />
          <path d="M 129 50 L 148 50" class="err-dash" />
          <circle cx="92" cy="50" r="3.5" class="err-port" />
          <circle cx="148" cy="50" r="3.5" class="err-port" />
          <path d="M 114 43 L 126 57 M 126 43 L 114 57" class="err-cross" />
        </svg>

        <!-- 401 / 403: Locked module node -->
        <svg v-else-if="isAuthError" viewBox="0 0 240 100" class="error-svg">
          <rect x="24" y="20" width="72" height="60" rx="4" class="err-box" />
          <circle cx="37" cy="35" r="3.5" class="err-dot-accent" />
          <line x1="47" y1="35" x2="84" y2="35" class="err-line" />
          <line x1="35" y1="52" x2="78" y2="52" class="err-line" />
          <rect x="144" y="20" width="72" height="60" rx="4" class="err-box-dashed" />
          <!-- Lock icon inside right node -->
          <rect x="169" y="48" width="22" height="17" rx="2.5" class="err-lock-body" />
          <path d="M 174 48 V 42 A 6 6 0 0 1 186 42 V 48" class="err-lock-shackle" />
          <circle cx="180" cy="56.5" r="2" class="err-dot-warning" />
          <path d="M 96 50 L 144 50" class="err-dash" />
          <circle cx="96" cy="50" r="3.5" class="err-port" />
          <circle cx="144" cy="50" r="3.5" class="err-port" />
        </svg>

        <!-- 404 / other 4xx: Broken link to missing target node -->
        <svg v-else viewBox="0 0 240 100" class="error-svg">
          <rect x="24" y="20" width="72" height="60" rx="4" class="err-box" />
          <circle cx="37" cy="35" r="3.5" class="err-dot-accent" />
          <line x1="47" y1="35" x2="84" y2="35" class="err-line" />
          <line x1="35" y1="52" x2="78" y2="52" class="err-line" />
          <line x1="35" y1="64" x2="64" y2="64" class="err-line" />
          <rect x="144" y="20" width="72" height="60" rx="4" class="err-box-dashed" />
          <text x="180" y="59" text-anchor="middle" class="err-q">?</text>
          <path d="M 96 50 C 112 50, 128 50, 144 50" class="err-dash" />
          <circle cx="96" cy="50" r="3.5" class="err-port" />
          <circle cx="144" cy="50" r="3.5" class="err-port" />
        </svg>
      </div>

      <div class="error-code mono">{{ normalizedCode }}</div>
      <h1 class="error-title">{{ resolvedTitle }}</h1>
      <p class="error-desc">{{ resolvedDesc }}</p>

      <div class="error-path mono" :title="displayPath">{{ displayPath }}</div>

      <div class="error-actions">
        <button v-if="showHome" type="button" class="btn btn-primary" @click="goHome">
          <Home :size="14" />
          <span>{{ locale === 'en' ? 'Go home' : 'На главную' }}</span>
        </button>
        <button v-if="showBack" type="button" class="btn" @click="goBack">
          <ArrowLeft :size="14" />
          <span>{{ locale === 'en' ? 'Go back' : 'Назад' }}</span>
        </button>
        <button v-if="shouldShowRetry" type="button" class="btn" @click="onRetry">
          <RefreshCw :size="14" />
          <span>{{ locale === 'en' ? 'Retry' : 'Обновить' }}</span>
        </button>
      </div>
    </article>
  </section>
</template>
