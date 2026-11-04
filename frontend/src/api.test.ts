import { afterEach, describe, expect, it, vi } from 'vitest'
import { api } from './api'

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('reservation hold confirmation timeout', () => {
  it('aborts a confirmation request after ten seconds and returns a dedicated error', async () => {
    vi.useFakeTimers()
    const fetchMock = vi.fn((_input: string | URL | Request, init?: RequestInit) => new Promise<Response>((_resolve, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
    }))
    vi.stubGlobal('fetch', fetchMock)

    const confirmation = api.confirmReservationHold('hold-101')
    const rejected = expect(confirmation).rejects.toMatchObject({
      status: 0,
      code: 'REQUEST_TIMEOUT',
    })
    await vi.advanceTimersByTimeAsync(10_000)

    await rejected
    expect(fetchMock).toHaveBeenCalledOnce()
  })
})
