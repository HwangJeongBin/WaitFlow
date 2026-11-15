import { expect, test } from '@playwright/test'

const user = { userId: 1, name: '서버 동기화 사용자' }
const slot = {
  slotId: 101,
  serviceName: 'Standard Wash',
  startAt: '2099-01-10T01:00:00Z',
  endAt: '2099-01-10T02:00:00Z',
  capacity: 2,
  remainingCapacity: 2,
  available: true,
  status: 'OPEN',
}
const hold = {
  holdId: 'hold-server-sync',
  slotId: slot.slotId,
  userId: user.userId,
  status: 'HELD',
  expiresAt: '2099-01-10T00:59:00Z',
}

test('다른 화면에서 종료된 Hold를 5초 주기 안에 정리한다', async ({ page }) => {
  let active = true

  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/user/session') return route.fulfill({ json: { ...user, username: 'user1', role: 'USER' } })
    if (path === '/api/v1/users') return route.fulfill({ json: [user] })
    if (path === '/api/v1/slots') return route.fulfill({ json: [slot] })
    if (path === `/api/v1/users/${user.userId}/reservations`) return route.fulfill({ json: [] })
    if (path === `/api/v1/users/${user.userId}/waitlists`) return route.fulfill({ json: [] })
    if (path === `/api/v1/users/${user.userId}/holds/active`) {
      return active ? route.fulfill({ json: hold }) : route.fulfill({ status: 204 })
    }
    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Unhandled test route' } })
  })

  await page.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), `Basic ${Buffer.from('user1:waitflow-user').toString('base64')}`)
  await page.goto('/')
  await expect(page.getByRole('dialog')).toBeVisible()
  await expect.poll(() => page.evaluate(() => localStorage.getItem('waitflow.activeHold.1'))).not.toBeNull()

  active = false

  await expect(page.getByRole('dialog')).toBeHidden({ timeout: 7_000 })
  await expect(page.getByText('다른 화면에서 예약 상태가 변경되어 최신 내역을 불러왔어요.')).toBeVisible()
  await expect.poll(() => page.evaluate(() => localStorage.getItem('waitflow.activeHold.1'))).toBeNull()
})
