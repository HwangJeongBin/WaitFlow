import { expect, test } from '@playwright/test'

const user = { userId: 1, name: '복구 테스트 사용자' }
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
const reservation = {
  reservationId: 501,
  slotId: slot.slotId,
  userId: user.userId,
  status: 'RESERVED',
  createdAt: '2099-01-01T00:00:00Z',
  canceledAt: null,
  serviceName: slot.serviceName,
  startAt: slot.startAt,
  endAt: slot.endAt,
}

test('새로고침 후 진행 중인 Hold를 복원해 예약을 확정한다', async ({ page }) => {
  let holdRequests = 0
  let confirmationRequests = 0
  let confirmed = false
  let activeHold: Record<string, unknown> | null = null

  await page.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname

    if (path === '/api/v1/user/session') return route.fulfill({ json: { ...user, username: 'user1', role: 'USER' } })
    if (path === '/api/v1/users') return route.fulfill({ json: [user] })
    if (path === '/api/v1/slots') return route.fulfill({ json: [slot] })
    if (path === `/api/v1/users/${user.userId}/reservations`) {
      return route.fulfill({ json: confirmed ? [reservation] : [] })
    }
    if (path === `/api/v1/users/${user.userId}/waitlists`) return route.fulfill({ json: [] })
    if (path === `/api/v1/users/${user.userId}/holds/active`) {
      return activeHold
        ? route.fulfill({ json: activeHold })
        : route.fulfill({ status: 204 })
    }
    if (path === `/api/v1/slots/${slot.slotId}/holds` && request.method() === 'POST') {
      holdRequests += 1
      activeHold = {
        holdId: 'hold-recovery',
        slotId: slot.slotId,
        userId: user.userId,
        status: 'HELD',
        expiresAt: new Date(Date.now() + 60_000).toISOString(),
      }
      return route.fulfill({
        status: 201,
        json: activeHold,
      })
    }
    if (path === '/api/v1/holds/hold-recovery/confirm' && request.method() === 'POST') {
      confirmationRequests += 1
      confirmed = true
      activeHold = null
      return route.fulfill({ json: reservation })
    }

    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Unhandled test route' } })
  })

  await page.setViewportSize({ width: 390, height: 844 })
  await page.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), `Basic ${Buffer.from('user1:waitflow-user').toString('base64')}`)
  await page.goto('/')
  await page.getByRole('button', { name: /10:00.*2자리 남음/ }).click()
  await page.getByRole('button', { name: '이 시간으로 예약하기' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()

  await page.evaluate(() => localStorage.removeItem('waitflow.activeHold.1'))
  await page.reload()

  const restoredDialog = page.getByRole('dialog')
  await expect(restoredDialog).toBeVisible()
  await expect(restoredDialog.getByRole('timer')).toContainText('초')
  expect(holdRequests).toBe(1)
  await restoredDialog.getByRole('button', { name: '예약 확정' }).click()

  await expect(page.getByText(/예약이 완료되었습니다/)).toBeVisible()
  await expect(restoredDialog).toBeHidden()
  expect(confirmationRequests).toBe(1)
  await expect.poll(() => page.evaluate(() => localStorage.getItem('waitflow.activeHold.1'))).toBeNull()
})
