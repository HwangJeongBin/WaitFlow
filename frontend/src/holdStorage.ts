import type { ReservationHold } from './types'

export const ACTIVE_HOLD_STORAGE_KEY = 'waitflow.activeHold'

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
    localStorage.setItem(ACTIVE_HOLD_STORAGE_KEY, JSON.stringify(stored))
  } catch {
    // Reservation can still proceed when browser storage is unavailable.
  }
}

export function loadActiveHold(now = Date.now()) {
  try {
    const value = localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)
    if (value === null) return null
    const hold = parseActiveHold(value, now)
    if (!hold) {
      localStorage.removeItem(ACTIVE_HOLD_STORAGE_KEY)
      return null
    }
    return hold
  } catch {
    return null
  }
}

export function clearActiveHold(holdId?: string) {
  try {
    if (holdId === undefined) {
      localStorage.removeItem(ACTIVE_HOLD_STORAGE_KEY)
      return
    }
    const value = localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)
    if (value === null) return
    const stored = parseStoredHold(value)
    if (!stored || stored.hold.holdId === holdId) localStorage.removeItem(ACTIVE_HOLD_STORAGE_KEY)
  } catch {
    // Ignore unavailable browser storage during cleanup.
  }
}
