export type User = {
  userId: number
  name: string
}

export type Slot = {
  slotId: number
  serviceName: string
  startAt: string
  endAt: string
  capacity: number
  remainingCapacity: number
  available: boolean
  status: 'OPEN' | 'CLOSED'
}

export type SlotCreateInput = {
  serviceName: string
  startAt: string
  endAt: string
  capacity: number
}

export type AdminSession = {
  username: string
  role: 'ADMIN'
}

export type UserSession = {
  userId: number
  name: string
  username: string
  role: 'USER'
}

export type ReservationStatus = 'RESERVED' | 'CANCELED'

export type Reservation = {
  reservationId: number
  slotId: number
  userId: number
  status: ReservationStatus
  createdAt: string
  canceledAt: string | null
  serviceName: string
  startAt: string
  endAt: string
}

export type AdminReservation = Reservation & {
  userName: string
}

export type ReservationHold = {
  holdId: string
  slotId: number
  userId: number
  status: 'HELD'
  expiresAt: string
}

export type WaitlistStatus = 'WAITING' | 'NOTIFIED' | 'RESERVED' | 'CANCELED'

export type Waitlist = {
  waitlistId: number
  userId: number
  type: 'SLOT' | 'CONDITION'
  slotId: number | null
  serviceName: string | null
  availableFrom: string | null
  availableUntil: string | null
  matchedSlotId: number | null
  status: WaitlistStatus
  createdAt: string
  notifiedAt: string | null
}

export type AdminWaitlist = Waitlist & {
  userName: string
  matchedStartAt: string | null
  matchedEndAt: string | null
}

export type AdminAnalytics = {
  generatedAt: string
  upcomingSlots: number
  openSlots: number
  totalCapacity: number
  reservedSeats: number
  occupancyRate: number
  activeReservations: number
  activeWaitlists: number
  notifiedWaitlists: number
  convertedWaitlists: number
  canceledWaitlists: number
  resolvedWaitlists: number
  waitlistConversionRate: number
}

export type AdminAuditAction =
  | 'SLOT_CREATED'
  | 'SLOT_CAPACITY_UPDATED'
  | 'SLOT_STATUS_UPDATED'
  | 'RESERVATION_CANCELED'
  | 'WAITLIST_CANCELED'

export type AdminAuditLog = {
  auditLogId: number
  actorUsername: string
  action: AdminAuditAction
  targetType: 'SLOT' | 'RESERVATION' | 'WAITLIST'
  targetId: number
  description: string
  createdAt: string
}

export type ApiErrorBody = {
  code: string
  message: string
}
