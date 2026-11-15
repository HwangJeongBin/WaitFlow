import { expect, test } from '@playwright/test'

const user = { userId: 1, name: '탭 동기화 사용자' }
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

test('한 탭의 Hold 생성과 확정 결과를 다른 탭에 반영한다', async ({ context, page }) => {
  let holdRequests = 0
  let confirmationRequests = 0
  let confirmed = false

  await context.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname

    if (path === '/api/v1/user/session') return route.fulfill({ json: { ...user, username: 'user1', role: 'USER' } })
    if (path === '/api/v1/users') return route.fulfill({ json: [user] })
    if (path === '/api/v1/slots') return route.fulfill({ json: [slot] })
    if (path === `/api/v1/users/${user.userId}/reservations`) {
      return route.fulfill({ json: confirmed ? [reservation] : [] })
    }
    if (path === `/api/v1/users/${user.userId}/waitlists`) return route.fulfill({ json: [] })
    if (path === `/api/v1/users/${user.userId}/holds/active`) return route.fulfill({ status: 204 })
    if (path === `/api/v1/slots/${slot.slotId}/holds` && request.method() === 'POST') {
      holdRequests += 1
      return route.fulfill({
        status: 201,
        json: {
          holdId: 'hold-cross-tab',
          slotId: slot.slotId,
          userId: user.userId,
          status: 'HELD',
          expiresAt: new Date(Date.now() + 60_000).toISOString(),
        },
      })
    }
    if (path === '/api/v1/holds/hold-cross-tab/confirm' && request.method() === 'POST') {
      confirmationRequests += 1
      confirmed = true
      return route.fulfill({ json: reservation })
    }

    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Unhandled test route' } })
  })

  const otherPage = await context.newPage()
  const authorization = `Basic ${Buffer.from('user1:waitflow-user').toString('base64')}`
  await Promise.all([
    page.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), authorization),
    otherPage.addInitScript((value) => sessionStorage.setItem('waitflow.user.authorization', value), authorization),
  ])
  await Promise.all([
    page.goto('/'),
    otherPage.goto('/'),
  ])
  await otherPage.getByRole('button', { name: /10:00.*2자리 남음/ }).waitFor()

  await page.getByRole('button', { name: /10:00.*2자리 남음/ }).click()
  await page.getByRole('button', { name: '이 시간으로 예약하기' }).click()

  const primaryDialog = page.getByRole('dialog')
  const syncedDialog = otherPage.getByRole('dialog')
  await expect(primaryDialog).toBeVisible()
  await expect(syncedDialog).toBeVisible()
  expect(holdRequests).toBe(1)

  await primaryDialog.getByRole('button', { name: '예약 확정' }).click()

  await expect(page.getByText(/예약이 완료되었습니다/)).toBeVisible()
  await expect(syncedDialog).toBeHidden()
  await expect(otherPage.getByText('다른 창에서 예약 상태가 변경되어 최신 내역을 불러왔어요.')).toBeVisible()
  await expect(otherPage.getByRole('button', { name: '일정 변경' })).toBeVisible()
  expect(confirmationRequests).toBe(1)
})
