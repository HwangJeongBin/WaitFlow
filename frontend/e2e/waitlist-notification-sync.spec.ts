import { expect, test } from '@playwright/test'

const user = { userId: 1, name: '빈자리 알림 사용자' }
const slot = {
  slotId: 101,
  serviceName: 'Standard Wash',
  startAt: '2099-01-10T01:00:00Z',
  endAt: '2099-01-10T02:00:00Z',
  capacity: 2,
  remainingCapacity: 1,
  available: true,
  status: 'OPEN',
}
const waiting = {
  waitlistId: 701,
  userId: user.userId,
  type: 'SLOT',
  slotId: slot.slotId,
  serviceName: null,
  availableFrom: null,
  availableUntil: null,
  matchedSlotId: null,
  status: 'WAITING',
  createdAt: '2099-01-01T00:00:00Z',
  notifiedAt: null,
}

test('빈자리 알림 전환을 15초 주기 안에 화면에 반영한다', async ({ page }) => {
  let notified = false

  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/user/session') return route.fulfill({ json: { ...user, username: 'user1', role: 'USER' } })
    if (path === '/api/v1/users') return route.fulfill({ json: [user] })
    if (path === '/api/v1/slots') return route.fulfill({ json: [slot] })
    if (path === `/api/v1/users/${user.userId}/reservations`) return route.fulfill({ json: [] })
    if (path === `/api/v1/users/${user.userId}/waitlists`) {
      return route.fulfill({
        json: [notified
          ? { ...waiting, status: 'NOTIFIED', matchedSlotId: slot.slotId, notifiedAt: '2099-01-01T00:01:00Z' }
          : waiting],
      })
    }
    if (path === `/api/v1/users/${user.userId}/holds/active`) return route.fulfill({ status: 204 })
    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Unhandled test route' } })
  })

  await page.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), `Basic ${Buffer.from('user1:waitflow-user').toString('base64')}`)
  await page.goto('/#my-bookings')
  await expect(page.getByText('알림 대기 중')).toBeVisible()
  notified = true

  await expect(page.getByText('지금 예약 가능')).toBeVisible({ timeout: 18_000 })
  await expect(page.locator('#my-bookings').getByRole('button', { name: '예약하기' })).toBeVisible()
  await expect(page.getByText('기다리던 자리가 열렸어요. 내 예약에서 바로 예약할 수 있어요.')).toBeVisible()
})
