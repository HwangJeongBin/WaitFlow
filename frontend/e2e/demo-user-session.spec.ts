import { expect, test } from '@playwright/test'

const users = [
  { userId: 1, name: '첫 번째 사용자' },
  { userId: 2, name: '두 번째 사용자' },
]

test('서로 다른 탭의 체험 사용자를 새로고침 후에도 독립적으로 유지한다', async ({ context }) => {
  await context.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/users') {
      await route.fulfill({ json: users })
      return
    }
    if (path.endsWith('/holds/active')) {
      await route.fulfill({ status: 204 })
      return
    }
    if (path === '/api/v1/slots' || path.endsWith('/reservations') || path.endsWith('/waitlists')) {
      await route.fulfill({ json: [] })
      return
    }
    await route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'Not found' } })
  })

  const firstTab = await context.newPage()
  const secondTab = await context.newPage()
  await Promise.all([firstTab.goto('/'), secondTab.goto('/')])

  const firstPicker = firstTab.getByLabel('체험 사용자 선택')
  const secondPicker = secondTab.getByLabel('체험 사용자 선택')
  await expect(firstPicker).toHaveValue('1')
  await expect(secondPicker).toHaveValue('1')

  await secondPicker.selectOption('2')
  await expect(secondPicker).toHaveValue('2')

  await expect.poll(() => firstTab.evaluate(() => sessionStorage.getItem('waitflow.userId'))).toBe('1')
  await expect.poll(() => secondTab.evaluate(() => sessionStorage.getItem('waitflow.userId'))).toBe('2')

  await Promise.all([firstTab.reload(), secondTab.reload()])
  await expect(firstPicker).toHaveValue('1')
  await expect(secondPicker).toHaveValue('2')
  await expect.poll(() => firstTab.evaluate(() => localStorage.getItem('waitflow.userId'))).toBeNull()
})
