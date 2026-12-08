import { ref } from 'vue';

export type ThemeMode = 'system' | 'light' | 'dark';

const STORAGE_KEY = 'ultracker_theme_mode_v1';

function readStoredMode(): ThemeMode {
  try {
    const v = localStorage.getItem(STORAGE_KEY);
    if (v === 'light' || v === 'dark' || v === 'system') return v;
  } catch {
    // ignore
  }
  return 'system';
}

export const themeMode = ref<ThemeMode>(readStoredMode());

export function applyTheme(mode: ThemeMode) {
  themeMode.value = mode;
  document.documentElement.setAttribute('data-theme', mode);
  document.documentElement.style.colorScheme = mode === 'system' ? 'light dark' : mode;
  try {
    localStorage.setItem(STORAGE_KEY, mode);
  } catch {
    // ignore
  }
}

applyTheme(themeMode.value);
