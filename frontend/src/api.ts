import type {
  ApiErrorBody,
  Reservation,
  ReservationHold,
  Slot,
  SlotCreateInput,
  User,
  Waitlist,
} from './types'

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

export const api = {
  getUsers: () => request<User[]>('/api/v1/users'),
  getSlots: () => request<Slot[]>('/api/v1/slots'),
  createAdminSlot: (input: SlotCreateInput) =>
    request<Slot>('/api/v1/admin/slots', {
      method: 'POST',
      body: JSON.stringify(input),
    }),
  updateAdminSlotCapacity: (slotId: number, capacity: number) =>
    request<Slot>(`/api/v1/admin/slots/${slotId}/capacity`, {
      method: 'PATCH',
      body: JSON.stringify({ capacity }),
    }),
  updateAdminSlotStatus: (slotId: number, status: Slot['status']) =>
    request<Slot>(`/api/v1/admin/slots/${slotId}/status`, {
      method: 'PATCH',
      body: JSON.stringify({ status }),
    }),
  getReservations: (userId: number) =>
    request<Reservation[]>(`/api/v1/users/${userId}/reservations`),
  getWaitlists: (userId: number) =>
    request<Waitlist[]>(`/api/v1/users/${userId}/waitlists`),
  createReservation: (slotId: number, userId: number, waitlistId?: number) =>
    request<Reservation>(`/api/v1/slots/${slotId}/reservations`, {
      method: 'POST',
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ userId, waitlistId }),
    }),
  createReservationHold: (slotId: number, userId: number) =>
    request<ReservationHold>(`/api/v1/slots/${slotId}/holds`, {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),
  confirmReservationHold: (holdId: string) =>
    request<Reservation>(`/api/v1/holds/${holdId}/confirm`, { method: 'POST' }),
  cancelReservationHold: (holdId: string) =>
    request<void>(`/api/v1/holds/${holdId}`, { method: 'DELETE' }),
  cancelReservation: (reservationId: number) =>
    request<void>(`/api/v1/reservations/${reservationId}`, { method: 'DELETE' }),
  joinWaitlist: (slotId: number, userId: number) =>
    request(`/api/v1/slots/${slotId}/waitlists`, {
      method: 'POST',
      body: JSON.stringify({ userId }),
    }),
  joinConditionalWaitlist: (
    userId: number,
    serviceName: string,
    availableFrom: string,
    availableUntil: string,
  ) => request('/api/v1/waitlists/conditions', {
    method: 'POST',
    body: JSON.stringify({ userId, serviceName, availableFrom, availableUntil }),
  }),
  cancelWaitlist: (waitlistId: number) =>
    request<void>(`/api/v1/waitlists/${waitlistId}`, { method: 'DELETE' }),
}
