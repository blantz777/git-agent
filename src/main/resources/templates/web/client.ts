/** An error the API answered with: its status and message. */
export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
  }
}

let apiBase = '/api';

/** Where the API is: '/api' behind the web dev server's proxy, a full URL on a phone. */
export function setApiBase(base: string): void {
  apiBase = base.replace(/\/+$/, '');
}

/** Calls the API at its base + path; throws ApiError with the server's message on failure. */
export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  // The path is relative to the base: '/api/items' here would call /api/api/items.
  const basePath = apiBase.replace(/^[a-z]+:\/\/[^/]*/i, '');
  if (basePath && (path === basePath || path.startsWith(`${basePath}/`))) {
    throw new Error(`request('${path}'): give the path without ${basePath}, which the client adds`);
  }
  const response = await fetch(`${apiBase}${path}`, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...init.headers },
  });
  if (!response.ok) {
    let text = `Request failed (${response.status})`;
    try {
      const body = (await response.json()) as { message?: string };
      if (body.message) {
        text = body.message;
      }
    } catch {
      // Not JSON: keep the status text.
    }
    throw new ApiError(response.status, text);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}

/** A query string from the set values: { a: 1, b: undefined } → ?a=1. */
export function query(params: Record<string, string | number | null | undefined>): string {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== null && value !== undefined && value !== '') {
      search.set(key, String(value));
    }
  });
  const text = search.toString();
  return text ? `?${text}` : '';
}
