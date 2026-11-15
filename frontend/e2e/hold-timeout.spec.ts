import { expect, test } from '@playwright/test'

const user = { userId: 1, name: '타임아웃 테스트 사용자' }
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

test('확정 응답이 지연되면 같은 Hold로 예약 상태를 다시 확인한다', async ({ page }) => {
  test.setTimeout(45_000)
  let confirmationAttempts = 0
  let confirmed = false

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
    if (path === `/api/v1/slots/${slot.slotId}/holds` && request.method() === 'POST') {
      return route.fulfill({
        status: 201,
        json: {
          holdId: 'hold-timeout',
          slotId: slot.slotId,
          userId: user.userId,
          status: 'HELD',
          expiresAt: new Date(Date.now() + 60_000).toISOString(),
        },
      })
    }
    if (path === '/api/v1/holds/hold-timeout/confirm' && request.method() === 'POST') {
      confirmationAttempts += 1
      if (confirmationAttempts === 1) {
        await new Promise((resolve) => setTimeout(resolve, 11_000))
        try {
          return await route.abort('timedout')
        } catch {
          return
        }
      }
      confirmed = true
      return route.fulfill({ json: reservation })
    }

    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Unhandled test route' } })
  })

  await page.setViewportSize({ width: 390, height: 844 })
  await page.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), `Basic ${Buffer.from('user1:waitflow-user').toString('base64')}`)
  await page.goto('/')
  await page.getByRole('button', { name: /10:00.*2자리 남음/ }).click()
  await page.getByRole('button', { name: '이 시간으로 예약하기' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '예약 확정' }).click()

  await expect(dialog.getByRole('alert')).toContainText('예약 결과 확인이 지연되고 있어요', { timeout: 15_000 })
  const retryButton = dialog.getByRole('button', { name: '예약 상태 다시 확인' })
  await expect(retryButton).toBeEnabled()
  await expect(retryButton).toBeInViewport()
  await retryButton.click()

  await expect(page.getByText(/예약이 완료되었습니다/)).toBeVisible()
  await expect(dialog).toBeHidden()
  expect(confirmationAttempts).toBe(2)
})
