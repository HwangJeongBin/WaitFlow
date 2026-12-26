export const USER_SESSION_CHANGE_KEY = 'waitflow.user.session-change'

/** 다른 탭에 세션이 바뀐 사실만 알린다. 계정 정보는 저장하지 않는다. */
export function announceUserSessionChange() {
  try {
    localStorage.setItem(USER_SESSION_CHANGE_KEY, crypto.randomUUID())
  } catch {
    // 저장소를 쓸 수 없어도 현재 탭의 로그인은 유지한다.
  }
}
