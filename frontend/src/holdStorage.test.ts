import { afterEach, describe, expect, it } from 'vitest'
import {
  LEGACY_ACTIVE_HOLD_STORAGE_KEY,
  activeHoldStorageKey,
  clearActiveHold,
  isActiveHoldStorageKey,
  loadActiveHold,
  parseActiveHold,
  saveActiveHold,
} from './holdStorage'
import type { ReservationHold } from './types'

const activeHold: ReservationHold = {
  holdId: 'hold-101',
  slotId: 101,
  userId: 1,
  status: 'HELD',
  expiresAt: '2099-01-10T01:00:00Z',
}

const activeHoldKey = activeHoldStorageKey(activeHold.userId)

afterEach(() => localStorage.clear())

describe('active hold storage', () => {
  it('stores and clears holds independently per user', () => {
    const otherHold: ReservationHold = {
      ...activeHold,
      holdId: 'hold-202',
      slotId: 202,
      userId: 2,
    }

    saveActiveHold(activeHold)
    saveActiveHold(otherHold)

    expect(loadActiveHold(activeHold.userId, 0)).toEqual(activeHold)
    expect(loadActiveHold(otherHold.userId, 0)).toEqual(otherHold)

    clearActiveHold(activeHold.userId, 'another-hold')
    expect(loadActiveHold(activeHold.userId, 0)).toEqual(activeHold)

    clearActiveHold(activeHold.userId, activeHold.holdId)
    expect(loadActiveHold(activeHold.userId, 0)).toBeNull()
    expect(loadActiveHold(otherHold.userId, 0)).toEqual(otherHold)
  })

  it('removes malformed or expired values', () => {
    localStorage.setItem(activeHoldKey, '{invalid')
    expect(loadActiveHold(activeHold.userId, 0)).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()

    saveActiveHold(activeHold)
    expect(loadActiveHold(activeHold.userId, new Date(activeHold.expiresAt).getTime())).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
  })

  it('parses storage event values without changing browser storage', () => {
    saveActiveHold(activeHold)
    const value = localStorage.getItem(activeHoldKey)

    expect(parseActiveHold(value, 0)).toEqual(activeHold)
    expect(parseActiveHold('{invalid', 0)).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBe(value)
  })

  it('migrates a matching legacy hold to the user-specific key', () => {
    const value = JSON.stringify({ version: 1, hold: activeHold })
    localStorage.setItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY, value)

    expect(loadActiveHold(activeHold.userId, 0)).toEqual(activeHold)
    expect(localStorage.getItem(LEGACY_ACTIVE_HOLD_STORAGE_KEY)).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBe(value)
  })

  it('recognizes legacy and valid user-specific storage keys', () => {
    expect(isActiveHoldStorageKey(LEGACY_ACTIVE_HOLD_STORAGE_KEY)).toBe(true)
    expect(isActiveHoldStorageKey(activeHoldKey)).toBe(true)
    expect(isActiveHoldStorageKey('waitflow.activeHold.invalid')).toBe(false)
    expect(isActiveHoldStorageKey('waitflow.activeHold.0')).toBe(false)
    expect(isActiveHoldStorageKey(null)).toBe(false)
  })
})
