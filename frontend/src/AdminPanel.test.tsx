import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AdminPanel from './AdminPanel'
import { api } from './api'
import type { AdminReservation, Slot } from './types'

const slot: Slot = {
  slotId: 201,
  serviceName: 'Premium Wash',
  startAt: '2099-03-10T01:00:00Z',
  endAt: '2099-03-10T02:00:00Z',
  capacity: 4,
  remainingCapacity: 3,
  available: true,
  status: 'OPEN',
}

const reservation: AdminReservation = {
  reservationId: 301,
  slotId: slot.slotId,
  userId: 7,
  userName: '김고객',
  status: 'RESERVED',
  createdAt: '2099-03-01T01:00:00Z',
  canceledAt: null,
  serviceName: slot.serviceName,
  startAt: slot.startAt,
  endAt: slot.endAt,
}

beforeEach(() => {
  vi.spyOn(api, 'getAdminAnalytics').mockResolvedValue({
    generatedAt: '2099-03-01T00:00:00Z',
    upcomingSlots: 1,
    openSlots: 1,
    totalCapacity: 4,
    reservedSeats: 1,
    occupancyRate: 25,
    activeReservations: 1,
    activeWaitlists: 0,
    notifiedWaitlists: 0,
    convertedWaitlists: 0,
    canceledWaitlists: 0,
    resolvedWaitlists: 0,
    waitlistConversionRate: 0,
  })
  vi.spyOn(api, 'getAdminReservations').mockResolvedValue([])
  vi.spyOn(api, 'getAdminWaitlists').mockResolvedValue([])
  vi.spyOn(api, 'getAdminAuditLogs').mockResolvedValue([])
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('admin schedule management', () => {
  it('creates a slot from the operator form', async () => {
    const browserUser = userEvent.setup()
    const onSlotsChange = vi.fn().mockResolvedValue(undefined)
    const createSlot = vi.spyOn(api, 'createAdminSlot').mockResolvedValue(slot)
    const getAnalytics = vi.mocked(api.getAdminAnalytics)
    render(<AdminPanel slots={[]} username="admin" onBack={vi.fn()} onLogout={vi.fn()} onUnauthorized={vi.fn()} onSlotsChange={onSlotsChange} />)

    await browserUser.selectOptions(screen.getByLabelText('서비스'), 'Premium Wash')
    await browserUser.clear(screen.getByLabelText('날짜'))
    await browserUser.type(screen.getByLabelText('날짜'), '2099-03-10')
    await browserUser.clear(screen.getByLabelText('예약 정원'))
    await browserUser.type(screen.getByLabelText('예약 정원'), '4')
    await browserUser.click(screen.getByRole('button', { name: '일정 등록하기' }))

    await waitFor(() => expect(createSlot).toHaveBeenCalledWith({
      serviceName: 'Premium Wash',
      startAt: '2099-03-10T10:00:00+09:00',
      endAt: '2099-03-10T11:00:00+09:00',
      capacity: 4,
    }))
    expect(onSlotsChange).toHaveBeenCalledOnce()
    await waitFor(() => expect(getAnalytics).toHaveBeenCalledTimes(2))
    expect(await screen.findByText('새 예약 일정을 등록했습니다.')).toBeTruthy()
  })

  it('closes an open slot without deleting its schedule', async () => {
    const browserUser = userEvent.setup()
    const onSlotsChange = vi.fn().mockResolvedValue(undefined)
    const updateStatus = vi.spyOn(api, 'updateAdminSlotStatus').mockResolvedValue({
      ...slot,
      available: false,
      status: 'CLOSED',
    })
    render(<AdminPanel slots={[slot]} username="admin" onBack={vi.fn()} onLogout={vi.fn()} onUnauthorized={vi.fn()} onSlotsChange={onSlotsChange} />)

    await browserUser.click(screen.getByRole('button', { name: '일정 마감' }))

    await waitFor(() => expect(updateStatus).toHaveBeenCalledWith(slot.slotId, 'CLOSED'))
    expect(onSlotsChange).toHaveBeenCalledOnce()
    expect(await screen.findByText('일정을 마감했습니다.')).toBeTruthy()
  })

  it('shows a customer reservation and cancels it after confirmation', async () => {
    const browserUser = userEvent.setup()
    vi.mocked(api.getAdminReservations).mockResolvedValue([reservation])
    const cancelReservation = vi.spyOn(api, 'cancelAdminReservation').mockResolvedValue(undefined)
    const onSlotsChange = vi.fn().mockResolvedValue(undefined)
    render(<AdminPanel slots={[slot]} username="admin" onBack={vi.fn()} onLogout={vi.fn()} onUnauthorized={vi.fn()} onSlotsChange={onSlotsChange} />)

    expect(await screen.findByText('김고객')).toBeTruthy()
    await browserUser.click(screen.getByRole('button', { name: '예약 취소' }))
    expect(await screen.findByRole('dialog')).toBeTruthy()
    await browserUser.click(screen.getByRole('button', { name: '예약 취소하기' }))

    await waitFor(() => expect(cancelReservation).toHaveBeenCalledWith(reservation.reservationId))
    expect(onSlotsChange).toHaveBeenCalledOnce()
    expect(await screen.findByText('김고객님의 예약을 취소했습니다.')).toBeTruthy()
  })
})
