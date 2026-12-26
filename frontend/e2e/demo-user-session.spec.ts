import { expect, test, type BrowserContext, type Page } from '@playwright/test'
import { CSRF_TOKEN, fulfillCsrfToken } from './support/session'

const users = [
  { userId: 1, name: '첫 번째 사용자', username: 'user1', role: 'USER' },
  { userId: 2, name: '두 번째 사용자', username: 'user2', role: 'USER' },
]

/** 브라우저 컨텍스트마다 서버 세션 하나를 흉내 낸다. */
async function mockServerSession(context: BrowserContext) {
  let current: typeof users[number] | undefined
  await context.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/v1/auth/csrf') return fulfillCsrfToken(route)
    if (request.method() !== 'GET') expect(request.headers()['x-xsrf-token']).toBe(CSRF_TOKEN)
    if (path === '/api/v1/auth/login') {
      current = users.find((user) => user.username === request.postDataJSON().username)
      return route.fulfill({ json: current })
    }
    if (path === '/api/v1/auth/logout') {
      current = undefined
      return route.fulfill({ status: 204 })
    }
    if (path === '/api/v1/user/session') {
      return route.fulfill(current
        ? { json: current }
        : { status: 401, json: { code: 'USER_AUTHENTICATION_REQUIRED', message: '사용자 로그인이 필요합니다.' } })
    }
    if (path === '/api/v1/me/holds/active') return route.fulfill({ status: 204 })
    if (path === '/api/v1/slots' || path.startsWith('/api/v1/me/')) return route.fulfill({ json: [] })
    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Not found' } })
  })
}

async function signIn(page: Page, username: string) {
  await page.getByLabel('아이디').fill(username)
  await page.getByLabel('비밀번호').fill('mock-password')
  await page.getByRole('button', { name: '로그인', exact: true }).click()
}

test('서로 다른 브라우저의 로그인 사용자를 새로고침 후에도 독립적으로 유지한다', async ({ browser, baseURL }) => {
  const contexts = await Promise.all([browser.newContext({ baseURL }), browser.newContext({ baseURL })])
  try {
    await Promise.all(contexts.map(mockServerSession))
    const [first, second] = await Promise.all(contexts.map((context) => context.newPage()))
    await Promise.all([first.goto('/'), second.goto('/')])
    await signIn(first, 'user1')
    await signIn(second, 'user2')
    await expect(first.getByText('첫 번째 사용자').first()).toBeVisible()
    await expect(second.getByText('두 번째 사용자').first()).toBeVisible()
    expect(await first.evaluate(() => sessionStorage.length)).toBe(0)

    await Promise.all([first.reload(), second.reload()])
    await expect(first.getByText('첫 번째 사용자').first()).toBeVisible()
    await expect(second.getByText('두 번째 사용자').first()).toBeVisible()
  } finally {
    await Promise.all(contexts.map((context) => context.close()))
  }
})

test('같은 브라우저의 다른 탭은 로그아웃과 계정 변경을 따라간다', async ({ context }) => {
  await mockServerSession(context)
  const first = await context.newPage()
  await first.goto('/')
  await signIn(first, 'user1')
  await expect(first.getByText('첫 번째 사용자').first()).toBeVisible()
  const second = await context.newPage()
  await second.goto('/')
  await expect(second.getByText('첫 번째 사용자').first()).toBeVisible()

  await first.getByRole('button', { name: '로그아웃' }).click()
  await expect(second.getByRole('heading', { name: '고객 로그인' })).toBeVisible()

  await signIn(first, 'user2')
  await expect(second.getByText('두 번째 사용자').first()).toBeVisible()
})
