import { afterEach, describe, expect, it } from 'vitest'
import { ACTIVE_HOLD_STORAGE_KEY, clearActiveHold, loadActiveHold, parseActiveHold, saveActiveHold } from './holdStorage'
import type { ReservationHold } from './types'

const activeHold: ReservationHold = {
  holdId: 'hold-101',
  slotId: 101,
  userId: 1,
  status: 'HELD',
  expiresAt: '2099-01-10T01:00:00Z',
}

afterEach(() => localStorage.clear())

describe('active hold storage', () => {
  it('round-trips a valid hold and clears only the matching hold', () => {
    saveActiveHold(activeHold)

    expect(loadActiveHold(0)).toEqual(activeHold)
    clearActiveHold('another-hold')
    expect(loadActiveHold(0)).toEqual(activeHold)
    clearActiveHold(activeHold.holdId)
    expect(loadActiveHold(0)).toBeNull()
  })

  it('removes malformed or expired values', () => {
    localStorage.setItem(ACTIVE_HOLD_STORAGE_KEY, '{invalid')
    expect(loadActiveHold(0)).toBeNull()
    expect(localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)).toBeNull()

    saveActiveHold(activeHold)
    expect(loadActiveHold(new Date(activeHold.expiresAt).getTime())).toBeNull()
    expect(localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)).toBeNull()
  })

  it('parses storage event values without changing browser storage', () => {
    saveActiveHold(activeHold)
    const value = localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)

    expect(parseActiveHold(value, 0)).toEqual(activeHold)
    expect(parseActiveHold('{invalid', 0)).toBeNull()
    expect(localStorage.getItem(ACTIVE_HOLD_STORAGE_KEY)).toBe(value)
  })
})
