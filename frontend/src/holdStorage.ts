import type { ReservationHold } from './types'

export const LEGACY_ACTIVE_HOLD_STORAGE_KEY = 'waitflow.activeHold'
const ACTIVE_HOLD_STORAGE_PREFIX = `${LEGACY_ACTIVE_HOLD_STORAGE_KEY}.`

export function activeHoldStorageKey(userId: number) {
  return `${ACTIVE_HOLD_STORAGE_PREFIX}${userId}`
}

export function isActiveHoldStorageKey(key: string | null) {
  if (key === LEGACY_ACTIVE_HOLD_STORAGE_KEY) return true
  if (!key?.startsWith(ACTIVE_HOLD_STORAGE_PREFIX)) return false
  const userId = Number(key.slice(ACTIVE_HOLD_STORAGE_PREFIX.length))
  return Number.isSafeInteger(userId) && userId > 0
}

type StoredHold = {
  version: 1
  hold: ReservationHold
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

function parseStoredHold(value: string): StoredHold | null {
  try {
    const stored: unknown = JSON.parse(value)
    if (!isRecord(stored) || stored.version !== 1 || !isRecord(stored.hold)) return null
    const hold = stored.hold
    if (typeof hold.holdId !== 'string' || hold.holdId.length === 0) return null
    if (typeof hold.slotId !== 'number' || !Number.isSafeInteger(hold.slotId)) return null
    if (typeof hold.userId !== 'number' || !Number.isSafeInteger(hold.userId)) return null
    if (hold.status !== 'HELD' || typeof hold.expiresAt !== 'string') return null
    if (!Number.isFinite(new Date(hold.expiresAt).getTime())) return null
    return { version: 1, hold: hold as ReservationHold }
  } catch {
    return null
  }
}

export function parseActiveHold(value: string | null, now = Date.now()) {
  if (value === null) return null
  const stored = parseStoredHold(value)
  if (!stored || new Date(stored.hold.expiresAt).getTime() <= now) return null
  return stored.hold
}

export function saveActiveHold(hold: ReservationHold) {
  try {
    const stored: StoredHold = { version: 1, hold }
    localStorage.setItem(activeHoldStorageKey(hold.userId), JSON.stringify(stored))
    const legacyValue = localStorage.getItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    const legacyHold = parseActiveHold(legacyValue, Number.NEGATIVE_INFINITY)
    if (legacyValue !== null && (!legacyHold || legacyHold.userId === hold.userId)) {
      localStorage.removeItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    }
  } catch {
    // Reservation can still proceed when browser storage is unavailable.
  }
}

export function loadActiveHold(userId: number, now = Date.now()) {
  try {
    const key = activeHoldStorageKey(userId)
    const value = localStorage.getItem(key)
    if (value !== null) {
      const hold = parseActiveHold(value, now)
      if (hold?.userId === userId) return hold
      localStorage.removeItem(key)
    }

    const legacyValue = localStorage.getItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    if (legacyValue === null) return null
    const legacyHold = parseActiveHold(legacyValue, now)
    if (!legacyHold) {
      localStorage.removeItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
      return null
    }
    if (legacyHold.userId !== userId) return null
    localStorage.setItem(key, legacyValue)
    localStorage.removeItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    return legacyHold
  } catch {
    return null
  }
}

export function clearActiveHold(userId: number, holdId?: string) {
  try {
    const key = activeHoldStorageKey(userId)
    const value = localStorage.getItem(key)
    if (value !== null) {
      const hold = parseActiveHold(value, Number.NEGATIVE_INFINITY)
      if (!hold || hold.userId !== userId || holdId === undefined || hold.holdId === holdId) {
        localStorage.removeItem(key)
      }
    }

    const legacyValue = localStorage.getItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    if (legacyValue === null) return
    const legacyHold = parseActiveHold(legacyValue, Number.NEGATIVE_INFINITY)
    if (!legacyHold || (legacyHold.userId === userId && (holdId === undefined || legacyHold.holdId === holdId))) {
      localStorage.removeItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)
    }
  } catch {
    // Ignore unavailable browser storage during cleanup.
  }
}
