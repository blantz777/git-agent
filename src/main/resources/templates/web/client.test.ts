import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, query, request, setApiBase } from './client';

describe('client', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('returns the JSON body', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('{"a":1}', { status: 200 }))));
    await expect(request('/x')).resolves.toEqual({ a: 1 });
  });

  it("throws the server's message", async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => Promise.resolve(new Response('{"status":409,"message":"Taken"}', { status: 409 }))),
    );
    await expect(request('/x')).rejects.toEqual(new ApiError(409, 'Taken'));
  });

  it('throws the status when the body is not JSON', async () => {
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response('oops', { status: 500 }))));
    await expect(request('/x')).rejects.toThrow('Request failed (500)');
  });

  it('calls the base set for a phone, then /api again', async () => {
    const fetch = vi.fn((_url: string) => Promise.resolve(new Response('{}', { status: 200 })));
    vi.stubGlobal('fetch', fetch);
    setApiBase('http://localhost:8180/api/');
    await request('/x');
    setApiBase('/api');
    await request('/y');
    expect(fetch.mock.calls.map((c) => c[0])).toEqual(['http://localhost:8180/api/x', '/api/y']);
  });

  it('refuses a path that repeats the base', async () => {
    const fetch = vi.fn(() => Promise.resolve(new Response('{}', { status: 200 })));
    vi.stubGlobal('fetch', fetch);
    await expect(request('/api/x')).rejects.toThrow("give the path without /api");
    await expect(request('/api')).rejects.toThrow('which the client adds');
    setApiBase('http://localhost:8180/api');
    await expect(request('/api/x')).rejects.toThrow('without /api');
    setApiBase('/api');
    await expect(request('/apiary')).resolves.toEqual({});
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('builds a query string from the set values', () => {
    expect(query({ a: 1, b: undefined, c: null, d: '' })).toBe('?a=1');
    expect(query({})).toBe('');
  });
});
