import type { ApiActionResult } from './types';

export async function apiRequest<T = unknown>(
  url: string,
  options: { method?: string; body?: unknown } = {}
): Promise<ApiActionResult<T>> {
  const res = await fetch(url, {
    method: options.method || 'GET',
    credentials: 'include',
    headers: options.body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
  });

  let payload: Record<string, unknown> = {};
  try {
    payload = await res.json();
  } catch {
    // Non-JSON response
  }

  return {
    ok: res.ok && payload.ok !== false,
    status: res.status,
    replayed: payload.replayed === true,
    data: (payload.data as T) ?? (payload as unknown as T),
    error: typeof payload.error === 'string' ? payload.error : !res.ok && typeof payload.message === 'string' ? payload.message : !res.ok ? `Ошибка ${res.status}` : undefined,
    missingFields: Array.isArray(payload.missingFields) ? (payload.missingFields as ApiActionResult['missingFields']) : undefined,
    state: payload.state as ApiActionResult['state'],
  };
}

export interface UploadedAttachment {
  id: string;
  url: string;
  filename: string;
  contentType: string;
  sizeBytes: number;
}

export async function uploadIssueImage(issueId: string, file: File): Promise<ApiActionResult<UploadedAttachment>> {
  const form = new FormData();
  form.append('file', file);
  const res = await fetch(`/api/ui/issues/${encodeURIComponent(issueId)}/attachments`, {
    method: 'POST',
    credentials: 'include',
    body: form,
  });

  let payload: Record<string, unknown> = {};
  try {
    payload = await res.json();
  } catch {
    // Non-JSON response
  }

  return {
    ok: res.ok && payload.ok !== false,
    status: res.status,
    data: payload.data as UploadedAttachment | undefined,
    error: typeof payload.error === 'string' ? payload.error : !res.ok ? `Ошибка ${res.status}` : undefined,
  };
}

export function sendKeepaliveJson(url: string, method: 'PATCH' | 'PUT' | 'POST', body: unknown) {
  try {
    void fetch(url, {
      method,
      credentials: 'include',
      keepalive: true,
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    });
  } catch {
    // Ignore unload transport errors
  }
}
