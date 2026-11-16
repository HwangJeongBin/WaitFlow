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
  User,
  UserSession,
  Waitlist,
} from './types'

const ADMIN_AUTHORIZATION_KEY = 'waitflow.admin.authorization'
const USER_AUTHORIZATION_KEY = 'waitflow.user.authorization'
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

function userRequest<T>(path: string, init?: RequestInit): Promise<T> {
  const authorization = sessionStorage.getItem(USER_AUTHORIZATION_KEY)
  return request<T>(path, {
    ...init,
    headers: {
      ...(authorization ? { Authorization: authorization } : {}),
      ...init?.headers,
    },
  })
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
  loginUser: async (username: string, password: string) => {
    const authorization = encodeBasicAuthorization(username, password)
    const session = await request<UserSession>('/api/v1/user/session', {
      headers: { Authorization: authorization },
    })
    sessionStorage.setItem(USER_AUTHORIZATION_KEY, authorization)
    return session
  },
  restoreUserSession: async () => {
    if (!sessionStorage.getItem(USER_AUTHORIZATION_KEY)) return null
    try {
      return await userRequest<UserSession>('/api/v1/user/session')
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        sessionStorage.removeItem(USER_AUTHORIZATION_KEY)
        return null
      }
      throw error
    }
  },
  logoutUser: () => sessionStorage.removeItem(USER_AUTHORIZATION_KEY),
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
  getUsers: () => request<User[]>('/api/v1/users'),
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
  getReservations: (userId: number) =>
    userRequest<Reservation[]>(`/api/v1/users/${userId}/reservations`),
  getWaitlists: (userId: number) =>
    userRequest<Waitlist[]>(`/api/v1/users/${userId}/waitlists`),
  createReservation: (slotId: number, userId: number, waitlistId?: number) =>
    userRequest<Reservation>(`/api/v1/slots/${slotId}/reservations`, {
      method: 'POST',
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ userId, waitlistId }),
    }),
  createReservationHold: (slotId: number, userId: number) =>
    userRequest<ReservationHold>(`/api/v1/slots/${slotId}/holds`, {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),
  getActiveReservationHold: (userId: number) =>
    userRequest<ReservationHold | undefined>(`/api/v1/users/${userId}/holds/active`),
  confirmReservationHold: async (holdId: string, userId: number) => {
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
  cancelReservationHold: (holdId: string, userId: number) =>
    userRequest<void>(`/api/v1/holds/${holdId}`, { method: 'DELETE' }),
  cancelReservation: (reservationId: number, userId: number) =>
    userRequest<void>(`/api/v1/reservations/${reservationId}`, { method: 'DELETE' }),
  rescheduleReservation: (reservationId: number, targetSlotId: number, userId: number) =>
    userRequest<Pick<Reservation, 'reservationId' | 'slotId' | 'userId' | 'status'>>(
      `/api/v1/reservations/${reservationId}/slot`, {
      method: 'PATCH',
      body: JSON.stringify({ targetSlotId }),
      },
    ),
  joinWaitlist: (slotId: number, userId: number) =>
    userRequest(`/api/v1/slots/${slotId}/waitlists`, {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),
  joinConditionalWaitlist: (
    userId: number,
    serviceName: string,
    availableFrom: string,
    availableUntil: string,
  ) => userRequest('/api/v1/waitlists/conditions', {
    method: 'POST',
    body: JSON.stringify({ userId, serviceName, availableFrom, availableUntil }),
  }),
  cancelWaitlist: (waitlistId: number, userId: number) =>
    userRequest<void>(`/api/v1/waitlists/${waitlistId}`, { method: 'DELETE' }),
}
