import type { CustomFieldDef, Issue, Project } from '../types';

export interface RegexPreset {
  labelRu: string;
  labelEn: string;
  pattern: string;
  groupIndex: number;
  sourceField: 'title' | 'description' | 'key' | 'tags';
}

export const COMPUTED_REGEX_PRESETS: RegexPreset[] = [
  {
    labelRu: 'Префикс до дефиса (LIC-, MAP-, ETH-)',
    labelEn: 'Prefix before dash (LIC-, MAP-, ETH-)',
    pattern: '^([A-Z0-9]+)-',
    groupIndex: 1,
    sourceField: 'title',
  },
  {
    labelRu: 'Код задачи (LIC-02, BUS-08)',
    labelEn: 'Code prefix (LIC-02, BUS-08)',
    pattern: '^([A-Z0-9]+-[A-Z0-9]+)',
    groupIndex: 1,
    sourceField: 'title',
  },
  {
    labelRu: 'В скобках (...)',
    labelEn: 'Inside parentheses (...)',
    pattern: '\\(([^)]+)\\)',
    groupIndex: 1,
    sourceField: 'title',
  },
  {
    labelRu: 'В квадратных скобках [...]',
    labelEn: 'Inside brackets [...]',
    pattern: '\\[([^\\]]+)\\]',
    groupIndex: 1,
    sourceField: 'title',
  },
];

export function validateRegexPattern(pattern: string): string | null {
  const trimmed = pattern.trim();
  if (!trimmed) return null;
  try {
    new RegExp(trimmed);
    return null;
  } catch (err) {
    return err instanceof Error ? err.message : 'Invalid RegExp';
  }
}

export function escapeRegexLiteral(input: string): string {
  return input.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

export function extractRegexValue(
  issue: Pick<Issue, 'title' | 'description' | 'key' | 'tags'>,
  sourceField?: string | null,
  pattern?: string | null,
  groupIndex = 1,
  fallbackValue?: string | null
): string | null {
  const fallback = (fallbackValue || '').trim() || null;
  const pat = (pattern || '').trim();
  if (!pat) return fallback;

  let text = issue.title || '';
  if (sourceField === 'description') text = issue.description || '';
  else if (sourceField === 'key') text = issue.key || '';
  else if (sourceField === 'tags') text = (issue.tags || []).join(' ');

  try {
    const match = new RegExp(pat).exec(text);
    if (!match) return fallback;
    const idx = Math.max(0, groupIndex ?? 1);
    const extracted = (idx < match.length && match[idx] ? match[idx] : match[0])?.trim();
    return extracted || fallback;
  } catch {
    return fallback;
  }
}

export function evaluateComputedField(
  issue: Pick<Issue, 'title' | 'description' | 'key' | 'tags'>,
  cf: Pick<CustomFieldDef, 'type' | 'sourceField' | 'pattern' | 'groupIndex' | 'fallbackValue'>
): string | null {
  if (cf.type !== 'computed') return null;
  return extractRegexValue(issue, cf.sourceField, cf.pattern, cf.groupIndex ?? 1, cf.fallbackValue);
}

export function getEffectiveFieldValue(issue: Issue, project: Project | undefined, fieldId: string): unknown {
  const cf = project?.customFields.find((f) => f.id === fieldId);
  if (cf?.type === 'computed') {
    return evaluateComputedField(issue, cf);
  }
  return issue.customFields[fieldId];
}
