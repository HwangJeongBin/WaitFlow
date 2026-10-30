import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminWaitlistPanel from './AdminWaitlistPanel'
import { api } from './api'
import type { AdminWaitlist } from './types'

const waitlist: AdminWaitlist = {
  waitlistId: 401,
  userId: 8,
  userName: '이대기',
  type: 'SLOT',
  slotId: 201,
  serviceName: 'Premium Wash',
  availableFrom: '2099-03-10T01:00:00Z',
  availableUntil: '2099-03-10T02:00:00Z',
  matchedSlotId: null,
  matchedStartAt: null,
  matchedEndAt: null,
  status: 'WAITING',
  createdAt: '2099-03-01T01:00:00Z',
  notifiedAt: null,
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('admin waitlist management', () => {
  it('shows an active waitlist and cancels it after confirmation', async () => {
    const browserUser = userEvent.setup()
    vi.spyOn(api, 'getAdminWaitlists').mockResolvedValue([waitlist])
    const cancelWaitlist = vi.spyOn(api, 'cancelAdminWaitlist').mockResolvedValue(undefined)
    const onChange = vi.fn()
    render(<AdminWaitlistPanel onUnauthorized={vi.fn()} onChange={onChange} />)

    expect(await screen.findByText('이대기')).toBeTruthy()
    await browserUser.click(screen.getByRole('button', { name: '대기 취소' }))
    expect(await screen.findByRole('dialog')).toBeTruthy()
    await browserUser.click(screen.getByRole('button', { name: '대기 취소하기' }))

    await waitFor(() => expect(cancelWaitlist).toHaveBeenCalledWith(waitlist.waitlistId))
    expect(onChange).toHaveBeenCalledOnce()
    expect(await screen.findByText('이대기님의 대기 신청을 취소했습니다.')).toBeTruthy()
  })
})
