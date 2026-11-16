import { expect, test } from '@playwright/test'

const ADMIN_AUTHORIZATION = `Basic ${Buffer.from('admin:waitflow-admin').toString('base64')}`

test('운영자가 일정의 정원과 상태를 변경한 뒤 원래 값으로 복구한다', async ({ page, request }) => {
  let slotId: number | undefined
  let originalCapacity: number | undefined
  let originalStatus: 'OPEN' | 'CLOSED' | undefined

  try {
    await page.goto('/')
    await page.getByRole('button', { name: '운영 관리' }).click()
    await page.getByLabel('비밀번호').fill('waitflow-admin')
    await page.getByRole('button', { name: '로그인' }).click()
    await expect(page.getByRole('heading', { name: /예약 일정을.*관리하세요/ })).toBeVisible()

    await page.getByLabel('시작 시간').fill('11:00')
    await page.getByLabel('종료 시간').fill('10:00')
    await page.getByRole('button', { name: '일정 등록하기' }).click()
    await expect(page.locator('.notice')).toContainText('종료 시간은 시작 시간보다 늦어야 합니다.')

    const slotCard = page.locator('.admin-slot').first()
    await expect(slotCard).toBeVisible()
    const capacityInput = slotCard.getByRole('spinbutton', { name: '정원' })
    originalCapacity = Number(await capacityInput.inputValue())
    expect(originalCapacity).toBeGreaterThan(0)

    await capacityInput.fill(String(originalCapacity + 1))
    const capacityResponsePromise = page.waitForResponse((response) =>
      response.request().method() === 'PATCH'
      && /\/api\/v1\/admin\/slots\/\d+\/capacity$/.test(response.url()),
    )
    await slotCard.getByRole('button', { name: '정원 저장' }).click()
    const capacityResponse = await capacityResponsePromise
    expect(capacityResponse.ok()).toBeTruthy()
    const changedCapacity = await capacityResponse.json() as { slotId: number; capacity: number }
    slotId = changedCapacity.slotId
    expect(changedCapacity.capacity).toBe(originalCapacity + 1)
    await expect(page.locator('.notice')).toContainText('예약 정원을 변경했습니다.')

    const statusButton = slotCard.getByRole('button', { name: /일정 마감|다시 열기/ })
    originalStatus = await statusButton.textContent() === '일정 마감' ? 'OPEN' : 'CLOSED'
    const statusResponsePromise = page.waitForResponse((response) =>
      response.request().method() === 'PATCH'
      && /\/api\/v1\/admin\/slots\/\d+\/status$/.test(response.url()),
    )
    await statusButton.click()
    const statusResponse = await statusResponsePromise
    expect(statusResponse.ok()).toBeTruthy()
    const changedStatus = await statusResponse.json() as { status: 'OPEN' | 'CLOSED' }
    expect(changedStatus.status).toBe(originalStatus === 'OPEN' ? 'CLOSED' : 'OPEN')
    await expect(page.locator('.notice')).toContainText(originalStatus === 'OPEN' ? '일정을 마감했습니다.' : '일정을 다시 열었습니다.')

    const auditCard = page.locator('.admin-audit-card')
    await expect(auditCard).toContainText('운영 상태 변경')
    await expect(auditCard).toContainText('정원 변경')
    await expect(auditCard).toContainText(`SLOT #${slotId}`)
  } finally {
    if (slotId !== undefined && originalStatus !== undefined) {
      const restoreStatus = await request.patch(`/api/v1/admin/slots/${slotId}/status`, {
        headers: { Authorization: ADMIN_AUTHORIZATION },
        data: { status: originalStatus },
      })
      expect(restoreStatus.ok(), '일정 상태 복구가 성공해야 합니다.').toBeTruthy()
    }
    if (slotId !== undefined && originalCapacity !== undefined) {
      const restoreCapacity = await request.patch(`/api/v1/admin/slots/${slotId}/capacity`, {
        headers: { Authorization: ADMIN_AUTHORIZATION },
        data: { capacity: originalCapacity },
      })
      expect(restoreCapacity.ok(), '일정 정원 복구가 성공해야 합니다.').toBeTruthy()
    }
  }
})
