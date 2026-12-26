import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from './App'
import { ApiError, USER_SESSION_EXPIRED_EVENT, api } from './api'
import { activeHoldStorageKey, saveActiveHold } from './holdStorage'
import { USER_SESSION_CHANGE_KEY } from './sessionSync'
import type { Reservation, ReservationHold, Slot, UserSession, Waitlist } from './types'

const user: UserSession = {
  userId: 1,
  name: '테스트 사용자',
  username: 'user1',
  role: 'USER',
}
const activeHoldKey = activeHoldStorageKey(user.userId)
const slot: Slot = {
  slotId: 101,
  serviceName: 'Standard Wash',
  startAt: '2099-01-10T01:00:00Z',
  endAt: '2099-01-10T02:00:00Z',
  capacity: 2,
  remainingCapacity: 2,
  available: true,
  status: 'OPEN',
}
const targetSlot: Slot = {
  ...slot,
  slotId: 102,
  startAt: '2099-01-11T02:00:00Z',
  endAt: '2099-01-11T03:00:00Z',
  remainingCapacity: 1,
}
const reservation: Reservation = {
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
const waitingWaitlist: Waitlist = {
  waitlistId: 701,
  userId: user.userId,
  type: 'SLOT',
  slotId: slot.slotId,
  serviceName: null,
  availableFrom: null,
  availableUntil: null,
  matchedSlotId: null,
  status: 'WAITING',
  createdAt: '2099-01-01T00:00:00Z',
  notifiedAt: null,
}

function hold(expiresInMs = 30_000): ReservationHold {
  return {
    holdId: 'hold-101',
    slotId: slot.slotId,
    userId: user.userId,
    status: 'HELD',
    expiresAt: new Date(Date.now() + expiresInMs).toISOString(),
  }
}

function mockInitialData() {
  vi.spyOn(api, 'restoreUserSession').mockResolvedValue(user)
  vi.spyOn(api, 'getSlots').mockResolvedValue([slot])
  vi.spyOn(api, 'getReservations').mockResolvedValue([])
  vi.spyOn(api, 'getWaitlists').mockResolvedValue([])
  vi.spyOn(api, 'getActiveReservationHold').mockResolvedValue(undefined)
}

async function chooseAvailableTime() {
  const browserUser = userEvent.setup()
  render(<App />)
  const timeButton = await screen.findByRole(
    'button',
    { name: /10:00.*2자리 남음/ },
    { timeout: 8_000 },
  )
  await browserUser.click(timeButton)
  return { browserUser, reserveButton: screen.getByRole('button', { name: '이 시간으로 예약하기' }) }
}

afterEach(() => {
  cleanup()
  localStorage.clear()
  sessionStorage.clear()
  window.history.replaceState(null, '', '/')
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('mobile booking action', () => {
  class FakeIntersectionObserver {
    static instances: FakeIntersectionObserver[] = []
    observed: Element[] = []
    disconnected = false

    constructor(private readonly callback: IntersectionObserverCallback) {
      FakeIntersectionObserver.instances.push(this)
    }

    observe(element: Element) { this.observed.push(element) }
    unobserve() {}
    takeRecords() { return [] }
    disconnect() { this.disconnected = true }

    emit(isIntersecting: boolean) {
      act(() => this.callback(
        [{ isIntersecting } as IntersectionObserverEntry],
        this as unknown as IntersectionObserver,
      ))
    }
  }

  function activeObservers() {
    return FakeIntersectionObserver.instances.filter((observer) => !observer.disconnected)
  }

  async function findActiveObserver() {
    return waitFor(() => {
      const [observer, ...others] = activeObservers()
      expect(others).toHaveLength(0)
      if (!observer) throw new Error('활성 IntersectionObserver가 없습니다.')
      return observer
    })
  }

  function useFakeObserver() {
    FakeIntersectionObserver.instances = []
    vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
  }

  it('observes the booking section after the session is restored', async () => {
    useFakeObserver()
    mockInitialData()
    render(<App />)
    await screen.findByText(user.name)

    const observer = await findActiveObserver()
    expect(observer.observed).toEqual([document.getElementById('booking')])
    expect(screen.queryByLabelText('모바일 예약 요약')).toBeNull()

    observer.emit(true)
    expect(screen.getByLabelText('모바일 예약 요약')).toBeTruthy()
    observer.emit(false)
    expect(screen.queryByLabelText('모바일 예약 요약')).toBeNull()
  })

  it('disconnects and resets on logout, then observes the new section after login', async () => {
    useFakeObserver()
    mockInitialData()
    vi.spyOn(api, 'loginUser').mockResolvedValue(user)
    const logout = vi.spyOn(api, 'logoutUser').mockResolvedValue(undefined)
    const browserUser = userEvent.setup()
    render(<App />)
    await screen.findByText(user.name)
    const firstObserver = await findActiveObserver()
    firstObserver.emit(true)

    await browserUser.click(screen.getByRole('button', { name: '로그아웃' }))
    expect(await screen.findByRole('heading', { name: '고객 로그인' })).toBeTruthy()
    expect(logout).toHaveBeenCalledOnce()
    expect(firstObserver.disconnected).toBe(true)
    expect(activeObservers()).toHaveLength(0)

    await browserUser.type(screen.getByLabelText('아이디'), user.username)
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))
    await screen.findByText(user.name)
    const nextObserver = await findActiveObserver()
    expect(nextObserver.observed).toEqual([document.getElementById('booking')])
    expect(screen.queryByLabelText('모바일 예약 요약')).toBeNull()

    nextObserver.emit(true)
    expect(screen.getByLabelText('모바일 예약 요약')).toBeTruthy()
  })
})

describe('mobile customer navigation', () => {
  it('keeps booking and reservation history reachable through the mobile menu', async () => {
    mockInitialData()
    const browserUser = userEvent.setup()
    Element.prototype.scrollIntoView = vi.fn()
    render(<App />)
    const navigation = await screen.findByRole('navigation', { name: '모바일 주요 메뉴' })

    await browserUser.click(within(navigation).getByRole('button', { name: '내 예약' }))
    expect(window.location.hash).toBe('#my-bookings')
    expect(navigation.querySelector('[aria-current="page"]')?.textContent).toContain('내 예약')

    await browserUser.click(within(navigation).getByRole('button', { name: '예약' }))
    expect(window.location.hash).toBe('#booking')
    expect(navigation.querySelector('[aria-current="page"]')?.textContent).toContain('예약')
  })
})

describe('authenticated user session', () => {
  it('returns to the login screen when the server session has expired', async () => {
    mockInitialData()
    render(<App />)
    await screen.findByText(user.name)

    act(() => { window.dispatchEvent(new Event(USER_SESSION_EXPIRED_EVENT)) })

    expect(await screen.findByRole('heading', { name: '고객 로그인' })).toBeTruthy()
    expect(screen.getByRole('status').textContent).toContain('로그인이 만료되었어요')
    expect(screen.queryByText(user.name)).toBeNull()
  })

  it('follows an account change made in another tab', async () => {
    mockInitialData()
    render(<App />)
    await screen.findByText(user.name)
    vi.mocked(api.restoreUserSession).mockResolvedValue({ ...user, userId: 2, name: '다른 사용자', username: 'user2' })

    act(() => { window.dispatchEvent(new StorageEvent('storage', { key: USER_SESSION_CHANGE_KEY })) })

    expect(await screen.findByText('다른 사용자')).toBeTruthy()
    expect(screen.queryByText(user.name)).toBeNull()
  })

  it('keeps the signed-in screen when the logout request fails', async () => {
    mockInitialData()
    vi.spyOn(api, 'logoutUser').mockRejectedValue(new TypeError('network'))
    const browserUser = userEvent.setup()
    render(<App />)
    await screen.findByText(user.name)

    await browserUser.click(screen.getByRole('button', { name: '로그아웃' }))

    expect(await screen.findByText(/로그아웃하지 못했어요/)).toBeTruthy()
    expect(screen.getByText(user.name)).toBeTruthy()
  })

  it('restores the authenticated customer for the current tab', async () => {
    mockInitialData()

    render(<App />)

    expect(await screen.findByText(user.name)).toBeTruthy()
    expect(api.restoreUserSession).toHaveBeenCalledOnce()
    expect(screen.queryByRole('heading', { name: '고객 로그인' })).toBeNull()
  })

  it('shows the customer login when no session can be restored', async () => {
    vi.spyOn(api, 'restoreUserSession').mockResolvedValue(null)
    vi.spyOn(api, 'getSlots').mockResolvedValue([slot])

    render(<App />)

    expect(await screen.findByRole('heading', { name: '고객 로그인' })).toBeTruthy()
  })
})

describe('waitlist notification synchronization', () => {
  function mockWaitlistTransition() {
    vi.spyOn(api, 'restoreUserSession').mockResolvedValue(user)
    vi.spyOn(api, 'getSlots').mockResolvedValue([slot])
    vi.spyOn(api, 'getReservations').mockResolvedValue([])
    vi.spyOn(api, 'getWaitlists')
      .mockResolvedValueOnce([waitingWaitlist])
      .mockResolvedValue([{ ...waitingWaitlist, status: 'NOTIFIED', matchedSlotId: slot.slotId, notifiedAt: '2099-01-01T00:01:00Z' }])
    vi.spyOn(api, 'getActiveReservationHold').mockResolvedValue(undefined)
  }

  it('shows a newly available waitlist when the window regains focus', async () => {
    mockWaitlistTransition()
    render(<App />)
    expect(await screen.findByText('알림 대기 중')).toBeTruthy()

    fireEvent.focus(window)

    const notifiedStatus = await screen.findByText('지금 예약 가능')
    const waitlistItem = notifiedStatus.closest('article')
    expect(waitlistItem).not.toBeNull()
    expect(within(waitlistItem as HTMLElement).getByRole('button', { name: '예약하기' })).toBeTruthy()
    expect(screen.getByText('기다리던 자리가 열렸어요. 내 예약에서 바로 예약할 수 있어요.')).toBeTruthy()
  })

  it('keeps the waiting state when background synchronization fails', async () => {
    mockWaitlistTransition()
    vi.mocked(api.getWaitlists).mockReset()
      .mockResolvedValueOnce([waitingWaitlist])
      .mockRejectedValueOnce(new TypeError('network unavailable'))
    render(<App />)
    expect(await screen.findByText('알림 대기 중')).toBeTruthy()

    fireEvent.focus(window)

    await waitFor(() => expect(api.getWaitlists).toHaveBeenCalledTimes(2))
    expect(screen.getByText('알림 대기 중')).toBeTruthy()
    expect(screen.queryByText('지금 예약 가능')).toBeNull()
  })
})

describe('reservation hold flow', () => {
  it('acquires a hold and confirms the reservation from the countdown dialog', async () => {
    mockInitialData()
    const createHold = vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold())
    const confirmHold = vi.spyOn(api, 'confirmReservationHold').mockResolvedValue({
      reservationId: 501,
      slotId: slot.slotId,
      userId: user.userId,
      status: 'RESERVED',
      createdAt: new Date().toISOString(),
      canceledAt: null,
      serviceName: slot.serviceName,
      startAt: slot.startAt,
      endAt: slot.endAt,
    })

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)

    expect(createHold).toHaveBeenCalledOnce()
    expect(createHold).toHaveBeenCalledWith(slot.slotId)
    expect((await screen.findByRole('timer')).textContent).toContain('초')
    expect(localStorage.getItem(activeHoldKey)).not.toBeNull()
    await browserUser.click(screen.getByRole('button', { name: '예약 확정' }))

    await waitFor(() => expect(confirmHold).toHaveBeenCalledWith('hold-101'))
    expect(await screen.findByText(/예약이 완료되었습니다/)).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
  })

  it('restores an active hold after reload and confirms it without acquiring another hold', async () => {
    saveActiveHold(hold())
    mockInitialData()
    const createHold = vi.spyOn(api, 'createReservationHold')
    const confirmHold = vi.spyOn(api, 'confirmReservationHold').mockResolvedValue(reservation)

    const browserUser = userEvent.setup()
    render(<App />)

    expect(await screen.findByRole('dialog')).toBeTruthy()
    expect(screen.getByRole('timer').textContent).toContain('초')
    expect(createHold).not.toHaveBeenCalled()
    expect(api.getActiveReservationHold).not.toHaveBeenCalled()
    await browserUser.click(screen.getByRole('button', { name: '예약 확정' }))

    await waitFor(() => expect(confirmHold).toHaveBeenCalledWith('hold-101'))
    expect(await screen.findByText(/예약이 완료되었습니다/)).toBeTruthy()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
  })

  it('restores an active hold from the server when browser storage is empty', async () => {
    mockInitialData()
    vi.mocked(api.getActiveReservationHold).mockResolvedValue(hold())

    render(<App />)

    expect(await screen.findByRole('dialog')).toBeTruthy()
    expect(api.getActiveReservationHold).toHaveBeenCalledOnce()
    expect(api.getActiveReservationHold).toHaveBeenCalledWith()
    expect(localStorage.getItem(activeHoldKey)).not.toBeNull()
  })

  it('keeps normal booking available when server hold recovery fails', async () => {
    mockInitialData()
    vi.mocked(api.getActiveReservationHold).mockRejectedValue(new ApiError(503, {
      code: 'HOLD_SERVICE_UNAVAILABLE',
      message: '예약 Hold 서비스를 일시적으로 사용할 수 없습니다.',
    }))

    render(<App />)

    expect(await screen.findByRole('button', { name: /10:00.*2자리 남음/ }, { timeout: 5_000 })).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('closes a stale hold when the window regains focus', async () => {
    saveActiveHold(hold())
    mockInitialData()
    render(<App />)
    expect(await screen.findByRole('dialog')).toBeTruthy()

    await act(async () => { await Promise.resolve() })
    fireEvent.focus(window)

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
    expect(await screen.findByText('다른 화면에서 예약 상태가 변경되어 최신 내역을 불러왔어요.')).toBeTruthy()
    await waitFor(() => expect(api.getSlots).toHaveBeenCalledTimes(2))
  })

  it('keeps the hold open when server reconciliation fails', async () => {
    saveActiveHold(hold())
    mockInitialData()
    vi.mocked(api.getActiveReservationHold).mockRejectedValue(new ApiError(503, {
      code: 'HOLD_SERVICE_UNAVAILABLE',
      message: '예약 Hold 서비스를 일시적으로 사용할 수 없습니다.',
    }))
    render(<App />)
    expect(await screen.findByRole('dialog')).toBeTruthy()

    await act(async () => { await Promise.resolve() })
    fireEvent.focus(window)

    await waitFor(() => expect(api.getActiveReservationHold).toHaveBeenCalledOnce())
    expect(screen.getByRole('dialog')).toBeTruthy()
    expect(localStorage.getItem(activeHoldKey)).not.toBeNull()
  })

  it('opens a hold created in another tab for the selected user', async () => {
    mockInitialData()
    render(<App />)
    await screen.findByRole('button', { name: /10:00.*2자리 남음/ }, { timeout: 5_000 })

    saveActiveHold(hold())
    const newValue = localStorage.getItem(activeHoldKey)
    fireEvent(window, new StorageEvent('storage', {
      key: activeHoldKey,
      newValue,
    }))

    expect(await screen.findByRole('dialog')).toBeTruthy()
    expect(screen.getByRole('timer').textContent).toContain('초')
  })

  it('closes the matching hold and refreshes data when another tab removes it', async () => {
    saveActiveHold(hold())
    mockInitialData()
    render(<App />)
    expect(await screen.findByRole('dialog')).toBeTruthy()
    const oldValue = localStorage.getItem(activeHoldKey)

    localStorage.removeItem(activeHoldKey)
    fireEvent(window, new StorageEvent('storage', {
      key: activeHoldKey,
      oldValue,
      newValue: null,
    }))

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(await screen.findByText('다른 창에서 예약 상태가 변경되어 최신 내역을 불러왔어요.')).toBeTruthy()
    await waitFor(() => expect(api.getSlots).toHaveBeenCalledTimes(2))
  })

  it("ignores another user's hold storage event without replacing the current hold", async () => {
    saveActiveHold(hold())
    mockInitialData()
    render(<App />)
    expect(await screen.findByRole('dialog')).toBeTruthy()
    const otherUserHold = { ...hold(), holdId: 'other-user-hold', userId: 2 }
    const otherUserHoldKey = activeHoldStorageKey(otherUserHold.userId)
    saveActiveHold(otherUserHold)

    fireEvent(window, new StorageEvent('storage', {
      key: otherUserHoldKey,
      newValue: localStorage.getItem(otherUserHoldKey),
    }))

    expect(screen.getByRole('dialog')).toBeTruthy()
    expect(screen.queryByText('다른 창에서 예약 상태가 변경되어 최신 내역을 불러왔어요.')).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).not.toBeNull()
    expect(localStorage.getItem(otherUserHoldKey)).not.toBeNull()
  })

  it('ignores a stored hold that belongs to a different user without deleting it', async () => {
    saveActiveHold({ ...hold(), userId: 2 })
    mockInitialData()

    render(<App />)

    await screen.findByRole('button', { name: /10:00.*2자리 남음/ }, { timeout: 5_000 })
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(localStorage.getItem(activeHoldStorageKey(2))).not.toBeNull()
  })

  it('removes a stored hold when its slot is no longer available', async () => {
    saveActiveHold({ ...hold(), slotId: 999 })
    mockInitialData()

    render(<App />)

    await waitFor(() => expect(localStorage.getItem(activeHoldKey)).toBeNull())
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('releases the hold when the confirmation dialog is closed', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold())
    const cancelHold = vi.spyOn(api, 'cancelReservationHold').mockResolvedValue(undefined)

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)
    await screen.findByRole('dialog')
    await browserUser.click(screen.getByRole('button', { name: '닫기' }))

    await waitFor(() => expect(cancelHold).toHaveBeenCalledWith('hold-101'))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
  }, 10_000)

  it('allows only one hold request when the reservation button is clicked repeatedly', async () => {
    mockInitialData()
    let resolveHold: ((value: ReservationHold) => void) | undefined
    const pendingHold = new Promise<ReservationHold>((resolve) => { resolveHold = resolve })
    const createHold = vi.spyOn(api, 'createReservationHold').mockReturnValue(pendingHold)

    const { reserveButton } = await chooseAvailableTime()
    fireEvent.click(reserveButton)
    fireEvent.click(reserveButton)

    expect(createHold).toHaveBeenCalledOnce()
    resolveHold?.(hold())
    await screen.findByRole('dialog')
  })

  it('closes an expired hold and asks the user to choose a time again', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold(100))

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)
    await screen.findByRole('dialog')

    expect(await screen.findByText(/예약 가능 시간을 초과했어요/, {}, { timeout: 1_500 })).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(localStorage.getItem(activeHoldKey)).toBeNull()
  })

  it('waits for the server result when the hold expires during confirmation', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold())
    let resolveConfirmation: ((value: Reservation) => void) | undefined
    const pendingConfirmation = new Promise<Reservation>((resolve) => { resolveConfirmation = resolve })
    vi.spyOn(api, 'confirmReservationHold').mockReturnValue(pendingConfirmation)

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)
    await browserUser.click(await screen.findByRole('button', { name: '예약 확정' }))
    const lookupsBeforeFocus = vi.mocked(api.getActiveReservationHold).mock.calls.length
    fireEvent.focus(window)
    await act(async () => { await Promise.resolve() })
    expect(api.getActiveReservationHold).toHaveBeenCalledTimes(lookupsBeforeFocus)

    vi.spyOn(Date, 'now').mockReturnValue(Date.now() + 31_000)
    await waitFor(() => expect(screen.getByRole('timer').textContent).toContain('0'), { timeout: 2_000 })
    expect(screen.getByRole('dialog')).toBeTruthy()
    expect(screen.getByRole('button', { name: '처리 중…' }).hasAttribute('disabled')).toBe(true)

    await act(async () => {
      resolveConfirmation?.(reservation)
      await pendingConfirmation
    })
    expect(screen.getByText(/예약이 완료되었습니다/)).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
  }, 10_000)

  it('closes the dialog and refreshes availability when the server reports an expired hold', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold())
    vi.spyOn(api, 'confirmReservationHold').mockRejectedValue(new ApiError(410, {
      code: 'HOLD_NOT_FOUND_OR_EXPIRED',
      message: '예약 Hold가 없거나 만료되었습니다.',
    }))

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)
    await browserUser.click(await screen.findByRole('button', { name: '예약 확정' }))

    expect(await screen.findByText('예약 가능 시간을 초과했어요. 시간을 다시 선택해 주세요.')).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
    await waitFor(() => expect(api.getSlots).toHaveBeenCalledTimes(2))
  }, 15_000)

  it('keeps an ambiguous timeout open and confirms the reservation on retry', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockImplementation(async () => hold())
    const confirmHold = vi.spyOn(api, 'confirmReservationHold')
      .mockRejectedValueOnce(new ApiError(0, {
        code: 'REQUEST_TIMEOUT',
        message: '예약 결과 확인이 지연되고 있습니다.',
      }))
      .mockResolvedValueOnce(reservation)

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)
    await browserUser.click(await screen.findByRole('button', { name: '예약 확정' }))

    expect((await screen.findByRole('alert')).textContent).toContain('예약 결과 확인이 지연되고 있어요')
    const retryButton = screen.getByRole('button', { name: '예약 상태 다시 확인' })
    vi.spyOn(Date, 'now').mockReturnValue(Date.now() + 31_000)
    await waitFor(() => expect(screen.getByRole('timer').textContent).toContain('0'), { timeout: 2_000 })
    expect(retryButton.hasAttribute('disabled')).toBe(false)

    await browserUser.click(retryButton)
    await waitFor(() => expect(confirmHold).toHaveBeenCalledTimes(2))
    expect(await screen.findByText(/예약이 완료되었습니다/)).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
  }, 10_000)

  it('shows the server error and keeps the selected time when hold acquisition fails', async () => {
    mockInitialData()
    vi.spyOn(api, 'createReservationHold').mockRejectedValue(new ApiError(409, {
      code: 'HOLD_UNAVAILABLE',
      message: '현재 생성 가능한 예약 Hold가 없습니다.',
    }))

    const { browserUser, reserveButton } = await chooseAvailableTime()
    await browserUser.click(reserveButton)

    expect(await screen.findByText('현재 생성 가능한 예약 Hold가 없습니다.')).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.getByRole('button', { name: /10:00.*2자리 남음/ }).getAttribute('aria-pressed')).toBe('true')
  })
})

describe('reservation reschedule flow', () => {
  function mockReservationData() {
    vi.spyOn(api, 'restoreUserSession').mockResolvedValue(user)
    vi.spyOn(api, 'getSlots').mockResolvedValue([slot, targetSlot])
    vi.spyOn(api, 'getReservations').mockResolvedValue([reservation])
    vi.spyOn(api, 'getWaitlists').mockResolvedValue([])
  }

  it('requires a new time and reschedules the existing reservation', async () => {
    mockReservationData()
    const reschedule = vi.spyOn(api, 'rescheduleReservation').mockResolvedValue({
      reservationId: reservation.reservationId,
      slotId: targetSlot.slotId,
      userId: reservation.userId,
      status: 'RESERVED',
    })
    const browserUser = userEvent.setup()
    render(<App />)

    await browserUser.click(await screen.findByRole('button', { name: '일정 변경' }, { timeout: 5_000 }))
    const dialog = await screen.findByRole('dialog')
    const confirm = within(dialog).getByRole('button', { name: '변경 확정' })
    expect(confirm.hasAttribute('disabled')).toBe(true)

    await browserUser.click(within(dialog).getByRole('button', { name: /11:00.*1자리 남음/ }))
    expect(confirm.hasAttribute('disabled')).toBe(false)
    await browserUser.click(confirm)

    await waitFor(() => expect(reschedule).toHaveBeenCalledWith(
      reservation.reservationId,
      targetSlot.slotId,
    ))
    expect(await screen.findByText(/예약을 변경했습니다/)).toBeTruthy()
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('keeps the reschedule dialog open when the server rejects the target', async () => {
    mockReservationData()
    vi.spyOn(api, 'rescheduleReservation').mockRejectedValue(new ApiError(409, {
      code: 'SLOT_FULL',
      message: '예약 가능한 자리가 없습니다.',
    }))
    const browserUser = userEvent.setup()
    render(<App />)

    await browserUser.click(await screen.findByRole('button', { name: '일정 변경' }, { timeout: 5_000 }))
    const dialog = await screen.findByRole('dialog')
    await browserUser.click(within(dialog).getByRole('button', { name: /11:00.*1자리 남음/ }))
    await browserUser.click(within(dialog).getByRole('button', { name: '변경 확정' }))

    expect(await screen.findByText('예약 가능한 자리가 없습니다.')).toBeTruthy()
    expect(screen.getByRole('dialog')).toBeTruthy()
    expect(screen.getByText(/현재 일정/)).toBeTruthy()
  }, 15_000)
})
