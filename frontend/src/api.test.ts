import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { USER_SESSION_EXPIRED_EVENT, api } from './api'

function setCsrfCookie(token: string) {
  document.cookie = `XSRF-TOKEN=${token}; path=/`
}

function clearCsrfCookie() {
  document.cookie = 'XSRF-TOKEN=; path=/; max-age=0'
}

function errorResponse(status: number, code: string) {
  return new Response(JSON.stringify({ code, message: code }), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function headerOf(call: unknown[] | undefined, name: string) {
  return new Headers((call?.[1] as RequestInit | undefined)?.headers).get(name)
}

beforeEach(clearCsrfCookie)

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  sessionStorage.clear()
  clearCsrfCookie()
})

describe('customer session requests', () => {
  it('returns no active hold when the server responds with no content', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))
    vi.stubGlobal('fetch', fetchMock)

    await expect(api.getActiveReservationHold()).resolves.toBeUndefined()
    expect(fetchMock).toHaveBeenCalledOnce()
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/me/holds/active')
    expect(headerOf(fetchMock.mock.calls[0], 'Authorization')).toBeNull()
  })

  it('sends the CSRF cookie value and no user id when creating a hold', async () => {
    setCsrfCookie('token-1')
    const fetchMock = vi.fn().mockResolvedValue(new Response('{}', { status: 201, headers: { 'Content-Type': 'application/json' } }))
    vi.stubGlobal('fetch', fetchMock)

    await api.createReservationHold(101)

    expect(fetchMock).toHaveBeenCalledOnce()
    expect(headerOf(fetchMock.mock.calls[0], 'X-XSRF-TOKEN')).toBe('token-1')
    expect(fetchMock.mock.calls[0]?.[1].body).toBeUndefined()
  })

  it('requests a CSRF token before login and keeps no credentials in the browser storage', async () => {
    const session = { userId: 1, name: 'User 1', username: 'user1', role: 'USER' }
    const fetchMock = vi.fn(async (input: string | URL | Request, _init?: RequestInit) => {
      if (input === '/api/v1/auth/csrf') {
        setCsrfCookie('login-token')
        return new Response(null, { status: 204 })
      }
      return new Response(JSON.stringify(session), { headers: { 'Content-Type': 'application/json' } })
    })
    vi.stubGlobal('fetch', fetchMock)

    await expect(api.loginUser('user1', 'test-password')).resolves.toEqual(session)

    expect(fetchMock.mock.calls.map(([input]) => input)).toEqual(['/api/v1/auth/csrf', '/api/v1/auth/login'])
    expect(headerOf(fetchMock.mock.calls[1], 'X-XSRF-TOKEN')).toBe('login-token')
    expect(sessionStorage).toHaveLength(0)
    expect(localStorage).toHaveLength(0)
  })

  it('refreshes a rejected CSRF token and retries only once', async () => {
    setCsrfCookie('stale')
    const fetchMock = vi.fn(async (input: string | URL | Request, _init?: RequestInit) => {
      if (input === '/api/v1/auth/csrf') {
        setCsrfCookie('fresh')
        return new Response(null, { status: 204 })
      }
      return errorResponse(403, 'CSRF_TOKEN_INVALID')
    })
    vi.stubGlobal('fetch', fetchMock)

    await expect(api.logoutUser()).rejects.toMatchObject({ code: 'CSRF_TOKEN_INVALID' })

    expect(fetchMock).toHaveBeenCalledTimes(3)
    expect(headerOf(fetchMock.mock.calls[2], 'X-XSRF-TOKEN')).toBe('fresh')
  })

  it('announces an expired session but not a rejected login', async () => {
    setCsrfCookie('token-1')
    const expired = vi.fn()
    window.addEventListener(USER_SESSION_EXPIRED_EVENT, expired)
    try {
      vi.stubGlobal('fetch', vi.fn(async () => errorResponse(401, 'LOGIN_FAILED')))
      await expect(api.loginUser('user1', 'wrong')).rejects.toMatchObject({ status: 401 })
      expect(expired).not.toHaveBeenCalled()

      vi.stubGlobal('fetch', vi.fn(async () => errorResponse(401, 'USER_AUTHENTICATION_REQUIRED')))
      await expect(api.restoreUserSession()).resolves.toBeNull()
      expect(expired).not.toHaveBeenCalled()
      await expect(api.getReservations()).rejects.toMatchObject({ status: 401 })
      expect(expired).toHaveBeenCalledOnce()
    } finally {
      window.removeEventListener(USER_SESSION_EXPIRED_EVENT, expired)
    }
  })
})

describe('reservation hold confirmation timeout', () => {
  it('aborts a confirmation request after ten seconds and returns a dedicated error', async () => {
    setCsrfCookie('token-1')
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
