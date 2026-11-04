import { afterEach, describe, expect, it } from 'vitest'
import { DEMO_USER_STORAGE_KEY, loadDemoUserId, saveDemoUserId } from './demoUserStorage'

afterEach(() => {
  localStorage.clear()
  sessionStorage.clear()
})

describe('demo user storage', () => {
  it('stores the selected user in the current tab session', () => {
    saveDemoUserId(2)

    expect(loadDemoUserId()).toBe(2)
    expect(sessionStorage.getItem(DEMO_USER_STORAGE_KEY)).toBe('2')
    expect(localStorage.getItem(DEMO_USER_STORAGE_KEY)).toBeNull()
  })

  it('migrates a valid legacy local value into the current tab session', () => {
    localStorage.setItem(DEMO_USER_STORAGE_KEY, '3')

    expect(loadDemoUserId()).toBe(3)
    expect(sessionStorage.getItem(DEMO_USER_STORAGE_KEY)).toBe('3')
    expect(localStorage.getItem(DEMO_USER_STORAGE_KEY)).toBeNull()
  })

  it('removes malformed values without selecting a user', () => {
    sessionStorage.setItem(DEMO_USER_STORAGE_KEY, 'invalid')
    localStorage.setItem(DEMO_USER_STORAGE_KEY, '-1')

    expect(loadDemoUserId()).toBeNull()
    expect(sessionStorage.getItem(DEMO_USER_STORAGE_KEY)).toBeNull()
    expect(localStorage.getItem(DEMO_USER_STORAGE_KEY)).toBeNull()
  })
})
