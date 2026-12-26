import type {
  ApiErrorBody,
  AdminAuditLog,
  AdminSession,
  AdminAnalytics,
  AdminReservation,
  AdminWaitlist,
  Reservation,
  ReservationHold,
  Slot,
  SlotCreateInput,
  UserSession,
  Waitlist,
} from './types'

const ADMIN_AUTHORIZATION_KEY = 'waitflow.admin.authorization'
const CSRF_COOKIE_NAME = 'XSRF-TOKEN'
const CSRF_HEADER_NAME = 'X-XSRF-TOKEN'
const SAFE_METHODS = new Set(['GET', 'HEAD'])
export const USER_SESSION_EXPIRED_EVENT = 'waitflow:user-session-expired'
const HOLD_CONFIRM_TIMEOUT_MS = 10_000

function isAbortError(error: unknown) {
  return typeof error === 'object'
    && error !== null
    && 'name' in error
    && error.name === 'AbortError'
}

export class ApiError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, body: ApiErrorBody) {
    super(body.message)
    this.name = 'ApiError'
    this.status = status
    this.code = body.code
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(path, {
    ...init,
    headers: {
      ...(init?.body ? { 'Content-Type': 'application/json' } : {}),
      ...init?.headers,
    },
  })

  if (!response.ok) {
    let error: ApiErrorBody = {
      code: 'NETWORK_ERROR',
      message: '요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    }
    try {
      error = (await response.json()) as ApiErrorBody
    } catch {
      // Keep the user-facing fallback when the server has no JSON error body.
    }
    throw new ApiError(response.status, error)
  }

  if (response.status === 204) {
    return undefined as T
  }
  return (await response.json()) as T
}

function encodeBasicAuthorization(username: string, password: string) {
  const bytes = new TextEncoder().encode(`${username}:${password}`)
  let binary = ''
  bytes.forEach((byte) => { binary += String.fromCharCode(byte) })
  return `Basic ${btoa(binary)}`
}

function adminRequest<T>(path: string, init?: RequestInit): Promise<T> {
  const authorization = sessionStorage.getItem(ADMIN_AUTHORIZATION_KEY)
  return request<T>(path, {
    ...init,
    headers: {
      ...(authorization ? { Authorization: authorization } : {}),
      ...init?.headers,
    },
  })
}

function readCsrfToken() {
  const prefix = `${CSRF_COOKIE_NAME}=`
  const cookie = document.cookie.split('; ').find((entry) => entry.startsWith(prefix))
  return cookie ? decodeURIComponent(cookie.slice(prefix.length)) : null
}

async function refreshCsrfToken(signal?: AbortSignal | null) {
  await request<void>('/api/v1/auth/csrf', { signal, cache: 'no-store' })
  return readCsrfToken()
}

async function sessionRequest<T>(path: string, init?: RequestInit): Promise<T> {
  if (SAFE_METHODS.has(init?.method ?? 'GET')) return request<T>(path, init)

  const send = (token: string | null) => request<T>(path, {
    ...init,
    headers: {
      ...init?.headers,
      ...(token ? { [CSRF_HEADER_NAME]: token } : {}),
    },
  })
  try {
    return await send(readCsrfToken() ?? await refreshCsrfToken(init?.signal))
  } catch (error) {
    // 서버는 처리 전에 CSRF를 거절하므로 한 번 다시 보내도 중복 처리되지 않는다.
    if (!(error instanceof ApiError) || error.code !== 'CSRF_TOKEN_INVALID') throw error
    return send(await refreshCsrfToken(init?.signal))
  }
}

async function userRequest<T>(path: string, init?: RequestInit): Promise<T> {
  try {
    return await sessionRequest<T>(path, init)
  } catch (error) {
    if (error instanceof ApiError && error.code === 'USER_AUTHENTICATION_REQUIRED') {
      window.dispatchEvent(new Event(USER_SESSION_EXPIRED_EVENT))
    }
    throw error
  }
}

export const api = {
  loginAdmin: async (username: string, password: string) => {
    const authorization = encodeBasicAuthorization(username, password)
    const session = await request<AdminSession>('/api/v1/admin/session', {
      headers: { Authorization: authorization },
    })
    sessionStorage.setItem(ADMIN_AUTHORIZATION_KEY, authorization)
    return session
  },
  restoreAdminSession: async () => {
    if (!sessionStorage.getItem(ADMIN_AUTHORIZATION_KEY)) return null
    try {
      return await adminRequest<AdminSession>('/api/v1/admin/session')
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        sessionStorage.removeItem(ADMIN_AUTHORIZATION_KEY)
        return null
      }
      throw error
    }
  },
  logoutAdmin: () => sessionStorage.removeItem(ADMIN_AUTHORIZATION_KEY),
  signup: (username: string, password: string, name: string) =>
    sessionRequest<void>('/api/v1/auth/signup', {
      method: 'POST',
      body: JSON.stringify({ username, password, name }),
    }),
  loginUser: (username: string, password: string) =>
    sessionRequest<UserSession>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    }),
  restoreUserSession: async () => {
    try {
      return await sessionRequest<UserSession>('/api/v1/user/session', { cache: 'no-store' })
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) return null
      throw error
    }
  },
  logoutUser: () => sessionRequest<void>('/api/v1/auth/logout', { method: 'POST' }),
  getAdminReservations: () =>
    adminRequest<AdminReservation[]>('/api/v1/admin/reservations'),
  getAdminAnalytics: () =>
    adminRequest<AdminAnalytics>('/api/v1/admin/analytics'),
  getAdminAuditLogs: () =>
    adminRequest<AdminAuditLog[]>('/api/v1/admin/audit-logs'),
  cancelAdminReservation: (reservationId: number) =>
    adminRequest<void>(`/api/v1/admin/reservations/${reservationId}`, { method: 'DELETE' }),
  getAdminWaitlists: () =>
    adminRequest<AdminWaitlist[]>('/api/v1/admin/waitlists'),
  cancelAdminWaitlist: (waitlistId: number) =>
    adminRequest<void>(`/api/v1/admin/waitlists/${waitlistId}`, { method: 'DELETE' }),
  getSlots: () => request<Slot[]>('/api/v1/slots'),
  createAdminSlot: (input: SlotCreateInput) =>
    adminRequest<Slot>('/api/v1/admin/slots', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  updateAdminSlotCapacity: (slotId: number, capacity: number) =>
    adminRequest<Slot>(`/api/v1/admin/slots/${slotId}/capacity`, {
      method: 'PATCH',
      body: JSON.stringify({ capacity }),
    }),
  updateAdminSlotStatus: (slotId: number, status: Slot['status']) =>
    adminRequest<Slot>(`/api/v1/admin/slots/${slotId}/status`, {
      method: 'PATCH',
      body: JSON.stringify({ status }),
    }),
  getReservations: () =>
    userRequest<Reservation[]>('/api/v1/me/reservations'),
  getWaitlists: () =>
    userRequest<Waitlist[]>('/api/v1/me/waitlists'),
  createReservation: (slotId: number, waitlistId?: number) =>
    userRequest<Reservation>(`/api/v1/slots/${slotId}/reservations`, {
      method: 'POST',
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ waitlistId }),
    }),
  createReservationHold: (slotId: number) =>
    userRequest<ReservationHold>(`/api/v1/slots/${slotId}/holds`, {
      method: 'POST',
    }),
  getActiveReservationHold: () =>
    userRequest<ReservationHold | undefined>('/api/v1/me/holds/active'),
  confirmReservationHold: async (holdId: string) => {
    const controller = new AbortController()
    const timeout = window.setTimeout(() => controller.abort(), HOLD_CONFIRM_TIMEOUT_MS)
    try {
      return await userRequest<Reservation>(`/api/v1/holds/${holdId}/confirm`, {
        method: 'POST',
        signal: controller.signal,
      })
    } catch (error) {
      if (isAbortError(error)) {
        throw new ApiError(0, {
          code: 'REQUEST_TIMEOUT',
          message: '예약 결과 확인이 지연되고 있습니다.',
        })
      }
      throw error
    } finally {
      window.clearTimeout(timeout)
    }
  },
  cancelReservationHold: (holdId: string) =>
    userRequest<void>(`/api/v1/holds/${holdId}`, { method: 'DELETE' }),
  cancelReservation: (reservationId: number) =>
    userRequest<void>(`/api/v1/reservations/${reservationId}`, { method: 'DELETE' }),
  rescheduleReservation: (reservationId: number, targetSlotId: number) =>
    userRequest<Pick<Reservation, 'reservationId' | 'slotId' | 'userId' | 'status'>>(
      `/api/v1/reservations/${reservationId}/slot`, {
      method: 'PATCH',
      body: JSON.stringify({ targetSlotId }),
      },
    ),
  joinWaitlist: (slotId: number) =>
    userRequest(`/api/v1/slots/${slotId}/waitlists`, {
      method: 'POST',
    }),
  joinConditionalWaitlist: (
    serviceName: string,
    availableFrom: string,
    availableUntil: string,
  ) => userRequest('/api/v1/waitlists/conditions', {
    method: 'POST',
    body: JSON.stringify({ serviceName, availableFrom, availableUntil }),
  }),
  cancelWaitlist: (waitlistId: number) =>
    userRequest<void>(`/api/v1/waitlists/${waitlistId}`, { method: 'DELETE' }),
}
