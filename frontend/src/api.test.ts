import { afterEach, describe, expect, it, vi } from 'vitest'
import { api } from './api'

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  sessionStorage.clear()
})

describe('reservation hold confirmation timeout', () => {
  it('returns no active hold when the server responds with no content', async () => {
    sessionStorage.setItem('waitflow.user.authorization', 'Basic dXNlcjE6d2FpdGZsb3ctdXNlcg==')
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))
    vi.stubGlobal('fetch', fetchMock)

    await expect(api.getActiveReservationHold(1)).resolves.toBeUndefined()
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/users/1/holds/active', expect.objectContaining({
      headers: expect.objectContaining({
        Authorization: 'Basic dXNlcjE6d2FpdGZsb3ctdXNlcg==',
      }),
    }))
  })

  it('aborts a confirmation request after ten seconds and returns a dedicated error', async () => {
    vi.useFakeTimers()
    const fetchMock = vi.fn((_input: string | URL | Request, init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
    }))
    vi.stubGlobal('fetch', fetchMock)

    const confirmation = api.confirmReservationHold('hold-101', 1)
    const rejected = expect(confirmation).rejects.toMatchObject({
      status: 0,
      code: 'REQUEST_TIMEOUT',
    })
    await vi.advanceTimersByTimeAsync(10_000)

    await rejected
    expect(fetchMock).toHaveBeenCalledOnce()
  })
})
