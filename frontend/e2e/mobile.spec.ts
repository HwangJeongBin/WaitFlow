import { expect, test, type Locator, type Page } from '@playwright/test'
import { demoUserPassword } from './support/session'

const SERVICE_NAMES = ['스탠다드 세차', '실내 클리닝', '프리미엄 세차']

async function expectNoHorizontalOverflow(page: Page) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
  expect(overflow, '화면에 수평 Overflow가 없어야 합니다.').toBeLessThanOrEqual(1)
}

async function expectTouchTarget(locator: Locator) {
  await expect(locator).toBeVisible()
  const box = await locator.boundingBox()
  expect(box, '터치 대상의 위치와 크기를 계산할 수 있어야 합니다.').not.toBeNull()
  expect(box!.width, '터치 대상 너비는 44px 이상이어야 합니다.').toBeGreaterThanOrEqual(44)
  expect(box!.height, '터치 대상 높이는 44px 이상이어야 합니다.').toBeGreaterThanOrEqual(44)
}

test('모바일 고객이 예약 화면을 탐색하고 확보한 시간을 해제한다', async ({ page }) => {
  await page.goto('/')
  await page.getByLabel('아이디').fill('user1')
  await page.getByLabel('비밀번호').fill(demoUserPassword())
  await page.getByRole('button', { name: '로그인', exact: true }).click()
  await expect(page.getByRole('heading', { name: /언제 방문하시겠어요/ })).toBeVisible()
  await expectNoHorizontalOverflow(page)

  const navigation = page.getByRole('navigation', { name: '모바일 주요 메뉴' })
  const bookingNavigation = navigation.getByRole('button', { name: '예약', exact: true })
  const activityNavigation = navigation.getByRole('button', { name: /내 예약/ })
  await expectTouchTarget(bookingNavigation)
  await expectTouchTarget(activityNavigation)

  await activityNavigation.click()
  await expect(page).toHaveURL(/#my-bookings$/)
  await expect(page.getByRole('heading', { name: '신청한 일정을 관리하세요' })).toBeVisible()
  await expectNoHorizontalOverflow(page)

  await bookingNavigation.click()
  await expect(page).toHaveURL(/#booking$/)
  await expect(page.getByRole('heading', { name: '원하는 일정을 골라주세요' })).toBeVisible()
  await expect(page.locator('.booking-layout')).toHaveAttribute('aria-busy', 'false')

  let availableTime = page.getByRole('button', { name: /자리 남음/ }).first()
  for (const serviceName of SERVICE_NAMES) {
    await page.getByRole('button', { name: new RegExp(`^${serviceName}`) }).click()
    availableTime = page.getByRole('button', { name: /자리 남음/ }).first()
    if (await availableTime.count()) break
  }

  await expect(availableTime, '예약 가능한 모바일 시간 Button이 필요합니다.').toBeVisible()
  await availableTime.click()

  const bookingSummary = page.getByLabel('모바일 예약 요약')
  const bookingAction = bookingSummary.getByRole('button', { name: '이 시간으로 예약하기' })
  await expectTouchTarget(bookingAction)
  await expectNoHorizontalOverflow(page)

  await bookingAction.click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading', { name: '선택한 시간을 확보했어요' })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '닫기' })).toBeFocused()
  await expectTouchTarget(dialog.getByRole('button', { name: '닫기' }))
  await expectNoHorizontalOverflow(page)

  const releaseResponse = page.waitForResponse((response) =>
    response.request().method() === 'DELETE'
    && /\/api\/v1\/holds\/[^/]+$/.test(response.url()),
  )
  await dialog.getByRole('button', { name: '닫기' }).click()
  expect((await releaseResponse).ok()).toBeTruthy()
  await expect(dialog).toBeHidden()

  await page.setViewportSize({ width: 360, height: 800 })
  await expectNoHorizontalOverflow(page)
  await expectTouchTarget(navigation.getByRole('button', { name: '예약', exact: true }))
  await expectTouchTarget(page.locator('.calendar-grid button:not(:disabled)').first())
})

test('모바일 운영자가 Dashboard를 수평 Scroll 없이 조회한다', async ({ page }) => {
  await page.goto('/#admin')
  await expect(page.getByRole('heading', { name: '운영자 로그인' })).toBeVisible()
  await page.getByLabel('비밀번호').fill('waitflow-admin')
  await page.getByRole('button', { name: '로그인' }).click()

  await expect(page.getByRole('heading', { name: /예약 일정을.*관리하세요/ })).toBeVisible()
  await expect(page.getByRole('navigation', { name: '모바일 주요 메뉴' })).toHaveCount(0)
  await expectTouchTarget(page.getByRole('button', { name: '운영 지표 새로고침' }))
  await expectNoHorizontalOverflow(page)

  for (const heading of ['예정된 예약 시간', '고객 예약 현황', '빈자리 알림 현황']) {
    await page.getByRole('heading', { name: heading }).scrollIntoViewIfNeeded()
    await expectNoHorizontalOverflow(page)
  }

  await page.setViewportSize({ width: 360, height: 800 })
  await expectNoHorizontalOverflow(page)
  await expectTouchTarget(page.getByRole('tab', { name: /예약 확정/ }))
  await page.getByRole('heading', { name: '빈자리 알림 현황' }).scrollIntoViewIfNeeded()
  await expectNoHorizontalOverflow(page)

  await page.getByRole('button', { name: '로그아웃' }).click()
  await expect(page.getByRole('heading', { name: '운영자 로그인' })).toBeVisible()
})
