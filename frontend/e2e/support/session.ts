import { expect, type Page, type Route } from '@playwright/test'

export const CSRF_TOKEN = 'e2e-csrf-token'

/** 실제 서버처럼 CSRF 쿠키만 내려주고 본문은 비운다. */
export function fulfillCsrfToken(route: Route) {
  return route.fulfill({ status: 204, headers: { 'Set-Cookie': `XSRF-TOKEN=${CSRF_TOKEN}; Path=/; SameSite=Lax` } })
}

export function demoUserPassword() {
  const password = process.env.WAITFLOW_DEMO_USER_PASSWORD
  if (!password) throw new Error('WAITFLOW_DEMO_USER_PASSWORD를 서버와 같은 값으로 설정한 뒤 실행하세요.')
  return password
}

export async function csrfHeaders(page: Page) {
  const token = (await page.context().cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value
  expect(token, '로그인한 브라우저에는 CSRF 쿠키가 있어야 합니다.').toBeTruthy()
  return { 'X-XSRF-TOKEN': token! }
}
