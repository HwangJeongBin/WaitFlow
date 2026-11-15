import { expect, test } from '@playwright/test'

const credentials = (username: string) => `Basic ${Buffer.from(`${username}:waitflow-user`).toString('base64')}`
const users = new Map([
  [credentials('user1'), { userId: 1, name: '첫 번째 사용자', username: 'user1', role: 'USER' }],
  [credentials('user2'), { userId: 2, name: '두 번째 사용자', username: 'user2', role: 'USER' }],
])

test('서로 다른 탭의 로그인 사용자를 새로고침 후에도 독립적으로 유지한다', async ({ context }) => {
  await context.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    const user = users.get(route.request().headers().authorization)
    if (path === '/api/v1/user/session') {
      await route.fulfill(user
        ? { json: user }
        : { status: 401, json: { code: 'USER_AUTHENTICATION_REQUIRED', message: '사용자 로그인이 필요합니다.' } })
      return
    }
    if (path.endsWith('/holds/active')) return route.fulfill({ status: 204 })
    if (path === '/api/v1/slots' || path.endsWith('/reservations') || path.endsWith('/waitlists')) {
      return route.fulfill({ json: [] })
    }
    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Not found' } })
  })

  const firstTab = await context.newPage()
  const secondTab = await context.newPage()
  await Promise.all([firstTab.goto('/'), secondTab.goto('/')])

  await firstTab.getByLabel('비밀번호').fill('waitflow-user')
  await firstTab.getByRole('button', { name: '로그인', exact: true }).click()
  await secondTab.getByLabel('아이디').fill('user2')
  await secondTab.getByLabel('비밀번호').fill('waitflow-user')
  await secondTab.getByRole('button', { name: '로그인', exact: true }).click()

  await expect(firstTab.getByText('첫 번째 사용자').first()).toBeVisible()
  await expect(secondTab.getByText('두 번째 사용자').first()).toBeVisible()
  await expect.poll(() => firstTab.evaluate(() => sessionStorage.getItem('waitflow.user.authorization')))
    .toBe(credentials('user1'))
  await expect.poll(() => secondTab.evaluate(() => sessionStorage.getItem('waitflow.user.authorization')))
    .toBe(credentials('user2'))

  await Promise.all([firstTab.reload(), secondTab.reload()])
  await expect(firstTab.getByText('첫 번째 사용자').first()).toBeVisible()
  await expect(secondTab.getByText('두 번째 사용자').first()).toBeVisible()
})
