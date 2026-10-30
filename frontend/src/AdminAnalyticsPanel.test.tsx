import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminAnalyticsPanel from './AdminAnalyticsPanel'
import { api } from './api'
import type { AdminAnalytics } from './types'

const analytics: AdminAnalytics = {
  generatedAt: '2099-04-01T00:00:00Z',
  upcomingSlots: 8,
  openSlots: 6,
  totalCapacity: 20,
  reservedSeats: 9,
  occupancyRate: 45,
  activeReservations: 9,
  activeWaitlists: 7,
  notifiedWaitlists: 2,
  convertedWaitlists: 6,
  canceledWaitlists: 2,
  resolvedWaitlists: 8,
  waitlistConversionRate: 75,
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('admin analytics summary', () => {
  it('shows explainable operational metrics and refreshes them', async () => {
    const browserUser = userEvent.setup()
    const getAnalytics = vi.spyOn(api, 'getAdminAnalytics').mockResolvedValue(analytics)

    render(<AdminAnalyticsPanel onUnauthorized={vi.fn()} refreshKey={0} />)

    const occupancyLabel = await screen.findByText('예약 가동률')
    expect(occupancyLabel.parentElement?.textContent).toContain('45%')
    expect(screen.getByText('9명 / 운영 정원 20명')).toBeTruthy()
    expect(screen.getByText('지금 예약 가능 2건')).toBeTruthy()
    expect(screen.getByText('6건 전환 / 처리 완료 8건')).toBeTruthy()
    await browserUser.click(screen.getByRole('button', { name: '운영 지표 새로고침' }))
    expect(getAnalytics).toHaveBeenCalledTimes(2)
  })
})
