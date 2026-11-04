export const DEMO_USER_STORAGE_KEY = 'waitflow.userId'

function parseUserId(value: string | null) {
  if (value === null || value.trim() === '') return null
  const userId = Number(value)
  return Number.isSafeInteger(userId) && userId > 0 ? userId : null
}

export function loadDemoUserId() {
  try {
    const sessionValue = sessionStorage.getItem(DEMO_USER_STORAGE_KEY)
    const sessionUserId = parseUserId(sessionValue)
    if (sessionUserId !== null) {
      localStorage.removeItem(DEMO_USER_STORAGE_KEY)
      return sessionUserId
    }
    if (sessionValue !== null) sessionStorage.removeItem(DEMO_USER_STORAGE_KEY)

    const legacyValue = localStorage.getItem(DEMO_USER_STORAGE_KEY)
    if (legacyValue === null) return null
    const legacyUserId = parseUserId(legacyValue)
    localStorage.removeItem(DEMO_USER_STORAGE_KEY)
    if (legacyUserId === null) return null
    sessionStorage.setItem(DEMO_USER_STORAGE_KEY, String(legacyUserId))
    return legacyUserId
  } catch {
    return null
  }
}

export function saveDemoUserId(userId: number) {
  try {
    sessionStorage.setItem(DEMO_USER_STORAGE_KEY, String(userId))
    localStorage.removeItem(DEMO_USER_STORAGE_KEY)
  } catch {
    // The demo remains usable with the in-memory selection when storage is unavailable.
  }
}
