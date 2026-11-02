import { expect, test } from '@playwright/test'

test('운영자가 로그인해 관리 현황을 확인하고 세션을 종료한다', async ({ page }) => {
  await page.goto('/')
  await page.getByRole('button', { name: '운영 관리' }).click()

  await expect(page.getByRole('heading', { name: '운영자 로그인' })).toBeVisible()
  await page.getByLabel('비밀번호').fill('wrong-password')
  await page.getByRole('button', { name: '로그인' }).click()
  await expect(page.getByRole('alert')).toHaveText('아이디 또는 비밀번호를 확인해 주세요.')

  await page.getByLabel('비밀번호').fill('waitflow-admin')
  await page.getByRole('button', { name: '로그인' }).click()

  await expect(page.getByRole('heading', { name: /예약 일정을.*관리하세요/ })).toBeVisible()
  const analytics = page.getByRole('region', { name: '운영 분석 요약' })
  await expect(analytics).toBeVisible()
  await expect(analytics).toContainText('예약 가동률')
  await expect(analytics).toContainText('예정 예약')
  await expect(analytics).toContainText('활성 대기')
  await expect(analytics).toContainText('대기 전환율')
  await expect(page.getByRole('heading', { name: '예정된 예약 시간' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '고객 예약 현황' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '빈자리 알림 현황' })).toBeVisible()

  await page.reload()
  await expect(page.getByRole('heading', { name: /예약 일정을.*관리하세요/ })).toBeVisible()
  await expect(page.getByText('admin · ADMIN')).toBeVisible()

  await page.getByRole('button', { name: '로그아웃' }).click()
  await expect(page.getByRole('heading', { name: '운영자 로그인' })).toBeVisible()
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('waitflow.admin.authorization')))
    .toBeNull()
})
