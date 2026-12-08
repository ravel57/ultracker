const CYRILLIC_MAP: Record<string, string> = {
  а: 'a',
  б: 'b',
  в: 'v',
  г: 'g',
  д: 'd',
  е: 'e',
  ё: 'yo',
  ж: 'zh',
  з: 'z',
  и: 'i',
  й: 'y',
  к: 'k',
  л: 'l',
  м: 'm',
  н: 'n',
  о: 'o',
  п: 'p',
  р: 'r',
  с: 's',
  т: 't',
  у: 'u',
  ф: 'f',
  х: 'kh',
  ц: 'ts',
  ч: 'ch',
  ш: 'sh',
  щ: 'shch',
  ъ: '',
  ы: 'y',
  ь: '',
  э: 'e',
  ю: 'yu',
  я: 'ya',
};

export function transliterateSlug(input: string): string {
  const lower = input.trim().toLowerCase();
  let out = '';
  for (const ch of lower) {
    out += ch in CYRILLIC_MAP ? CYRILLIC_MAP[ch] : ch;
  }
  return out
    .replace(/[^a-z0-9~-]+/g, '-')
    .replace(/-{2,}/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64);
}

export interface CardColorPreset {
  value: string;
  labelRu: string;
  labelEn: string;
}

export const CARD_COLOR_PRESETS: CardColorPreset[] = [
  { value: '#3b82f6', labelRu: 'Синий', labelEn: 'Blue' },
  { value: '#10b981', labelRu: 'Изумрудный', labelEn: 'Emerald' },
  { value: '#f59e0b', labelRu: 'Янтарный', labelEn: 'Amber' },
  { value: '#ef4444', labelRu: 'Красный', labelEn: 'Red' },
  { value: '#8b5cf6', labelRu: 'Фиолетовый', labelEn: 'Violet' },
  { value: '#06b6d4', labelRu: 'Бирюзовый', labelEn: 'Cyan' },
  { value: '#ec4899', labelRu: 'Розовый', labelEn: 'Pink' },
  { value: '#64748b', labelRu: 'Сланцевый', labelEn: 'Slate' },
];
