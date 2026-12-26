import { expect, test } from '@playwright/test'
import { csrfHeaders, demoUserPassword } from './support/session'

const SERVICE_NAMES = ['스탠다드 세차', '실내 클리닝', '프리미엄 세차']

test('사용자가 시간을 확보하고 예약을 확정한 뒤 내 예약에서 확인한다', async ({ page }) => {
  let reservationId: number | undefined

  try {
    await page.goto('/')
    await page.getByLabel('아이디').fill('user10')
    await page.getByLabel('비밀번호').fill(demoUserPassword())
    await page.getByRole('button', { name: '로그인', exact: true }).click()
    await expect(page.getByRole('heading', { name: /언제 방문하시겠어요/ })).toBeVisible()
    await expect(page.locator('.booking-layout')).toHaveAttribute('aria-busy', 'false')

    let selectedService: string | undefined
    let availableTime = page.getByRole('button', { name: /자리 남음/ }).first()

    for (const serviceName of SERVICE_NAMES) {
      await page.getByRole('button', { name: new RegExp(`^${serviceName}`) }).click()
      availableTime = page.getByRole('button', { name: /자리 남음/ }).first()
      if (await availableTime.count()) {
        selectedService = serviceName
        break
      }
    }

    expect(selectedService, '예약 가능한 서비스가 필요합니다.').toBeTruthy()
    await availableTime.click()
    await page.getByRole('button', { name: '이 시간으로 예약하기' }).click()

    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('heading', { name: '선택한 시간을 확보했어요' })).toBeVisible()
    await expect(dialog.getByRole('timer')).toContainText('초')

    const confirmResponse = page.waitForResponse((response) =>
      response.request().method() === 'POST'
      && /\/api\/v1\/holds\/[^/]+\/confirm$/.test(response.url()),
    )
    await dialog.getByRole('button', { name: '예약 확정' }).click()

    const response = await confirmResponse
    expect(response.ok()).toBeTruthy()
    const reservation = await response.json() as { reservationId: number }
    reservationId = reservation.reservationId

    await expect(page.getByRole('status')).toContainText('예약이 완료되었습니다')
    const reservationItem = page.locator('.manage-item')
      .filter({ hasText: '예약 확정' })
      .filter({ hasText: selectedService! })
      .first()
    await expect(reservationItem).toBeVisible()

    await reservationItem.getByRole('button', { name: '일정 변경' }).click()
    const rescheduleDialog = page.getByRole('dialog')
    await expect(rescheduleDialog.getByRole('heading', { name: '예약 일정 변경' })).toBeVisible()
    const targetTime = rescheduleDialog.locator('.reschedule-times button').first()
    await expect(targetTime, '같은 서비스의 변경 가능한 시간이 필요합니다.').toBeVisible()
    await targetTime.click()

    const rescheduleResponse = page.waitForResponse((candidate) =>
      candidate.request().method() === 'PATCH'
      && new RegExp(`/api/v1/reservations/${reservationId}/slot$`).test(candidate.url()),
    )
    await rescheduleDialog.getByRole('button', { name: '변경 확정' }).click()

    const changed = await rescheduleResponse
    expect(changed.ok()).toBeTruthy()
    const changedReservation = await changed.json() as { reservationId: number }
    expect(changedReservation.reservationId).toBe(reservationId)
    await expect(page.getByRole('status')).toContainText('예약을 변경했습니다')
    await expect(rescheduleDialog).toBeHidden()
  } finally {
    if (reservationId !== undefined) {
      const cleanup = await page.request.delete(`/api/v1/reservations/${reservationId}`, {
        headers: await csrfHeaders(page),
      })
      expect(cleanup.ok()).toBeTruthy()
    }
  }
})
