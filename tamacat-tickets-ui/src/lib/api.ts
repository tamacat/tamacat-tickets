import { boot, t, url } from './boot';

/** Error answered by the JSON API: {"error": "<message key>", "fields": {"<field>": "<message key>"}}. */
export class ApiError extends Error {
  constructor(
    public readonly status: number,
    public readonly key: string,
    public readonly fields: Record<string, string> = {},
    /** the argument of the message ({value}), when the answer has one */
    public readonly value?: string,
  ) {
    super(key);
  }
}

let csrfToken = boot.csrfToken;

/** The session's CSRF token changes at login. */
export function setCsrfToken(token: string): void {
  csrfToken = token;
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json', 'X-CSRF-Token': csrfToken };
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (method === 'DELETE' && body !== undefined) {
    // the front server drops DELETE bodies: tunnel through POST (ApiServlet dispatches it to doDelete)
    method = 'POST';
    headers['X-HTTP-Method-Override'] = 'DELETE';
  }
  let res: Response;
  try {
    res = await fetch(url(path), {
      method,
      credentials: 'same-origin',
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, 'error.network');
  }
  let data: unknown = null;
  try {
    data = await res.json();
  } catch {
    data = null;
  }
  if (!res.ok) {
    const d = (data ?? {}) as { error?: string; fields?: Record<string, string>; value?: string };
    if (res.status === 401 && boot.page !== 'login') {
      window.location.href = url('/login');
    }
    throw new ApiError(res.status, d.error ?? 'error.internal', d.fields ?? {}, d.value);
  }
  return data as T;
}

export const api = {
  get: <T>(path: string) => request<T>('GET', path),
  post: <T>(path: string, body?: unknown) => request<T>('POST', path, body ?? {}),
  put: <T>(path: string, body?: unknown) => request<T>('PUT', path, body ?? {}),
  del: <T>(path: string, body?: unknown) => request<T>('DELETE', path, body),
};

/** User-facing text of an error. */
export function errorText(e: unknown): string {
  return e instanceof ApiError ? t(e.key, e.value === undefined ? undefined : { value: e.value }) : t('error.internal');
}

/** Field error text for a form field, or undefined. */
export function fieldError(e: unknown, field: string): string | undefined {
  if (e instanceof ApiError && e.fields[field]) return t(e.fields[field]);
  return undefined;
}

/** Uploads a file (Redmine's first step): the token to give in issue[uploads]. */
export async function uploadFile(file: File): Promise<{ id: number; token: string; filename: string }> {
  const q = new URLSearchParams({ filename: file.name });
  if (file.type) q.set('content_type', file.type);
  let res: Response;
  try {
    res = await fetch(url(`/api/uploads?${q.toString()}`), {
      method: 'POST',
      credentials: 'same-origin',
      headers: { Accept: 'application/json', 'Content-Type': 'application/octet-stream', 'X-CSRF-Token': csrfToken },
      body: file,
    });
  } catch {
    throw new ApiError(0, 'error.network');
  }
  const data = (await res.json().catch(() => ({}))) as { error?: string; fields?: Record<string, string> };
  if (!res.ok) {
    const fields = data.fields ?? {};
    throw new ApiError(res.status, data.error ?? Object.values(fields)[0] ?? 'error.internal', fields);
  }
  return data as unknown as { id: number; token: string; filename: string };
}
