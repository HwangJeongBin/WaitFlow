import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { ApiError, USER_SESSION_EXPIRED_EVENT, api } from './api'
import AccessibleDialog from './AccessibleDialog'
import AdminLogin from './AdminLogin'
import AdminPanel from './AdminPanel'
import CustomerLogin from './CustomerLogin'
import { clearActiveHold, isActiveHoldStorageKey, loadActiveHold, parseActiveHold, saveActiveHold } from './holdStorage'
import { USER_SESSION_CHANGE_KEY, announceUserSessionChange } from './sessionSync'
import type { AdminSession, Reservation, ReservationHold, Slot, UserSession, Waitlist } from './types'

type Notice = { kind: 'success' | 'error'; message: string } | null
type CustomerSection = 'booking' | 'my-bookings'
type DialogAction =
  | { kind: 'reserve' | 'wait'; slot: Slot }
  | { kind: 'hold'; slot: Slot; hold: ReservationHold }
  | { kind: 'condition'; serviceName: string; dateKey: string }
  | { kind: 'reschedule'; reservation: Reservation }
  | { kind: 'cancel-reservation'; reservation: Reservation }
  | { kind: 'cancel-waitlist'; waitlist: Waitlist }
  | null

const ACTIVE_WAITLIST_STATUSES = new Set(['WAITING', 'NOTIFIED'])
const HOLD_SYNC_INTERVAL_MS = 5_000
const CUSTOMER_ACTIVITY_SYNC_INTERVAL_MS = 15_000
const SEOUL_TIME_ZONE = 'Asia/Seoul'
const TODAY_KEY = toDateKey(new Date())

const serviceCatalog: Record<string, { name: string; description: string; duration: string; price: string }> = {
  'Standard Wash': { name: '스탠다드 세차', description: '외부 세차와 기본 실내 정리', duration: '60분', price: '25,000원' },
  'Premium Wash': { name: '프리미엄 세차', description: '차량 안팎을 꼼꼼하게 관리', duration: '60분', price: '45,000원' },
  'Interior Care': { name: '실내 클리닝', description: '시트와 매트 중심의 실내 관리', duration: '60분', price: '35,000원' },
}

const dateFormatter = new Intl.DateTimeFormat('ko-KR', { timeZone: SEOUL_TIME_ZONE, month: 'long', day: 'numeric', weekday: 'short' })
const fullDateFormatter = new Intl.DateTimeFormat('ko-KR', { timeZone: SEOUL_TIME_ZONE, year: 'numeric', month: 'long', day: 'numeric', weekday: 'short' })
const monthFormatter = new Intl.DateTimeFormat('ko-KR', { year: 'numeric', month: 'long' })
const timeFormatter = new Intl.DateTimeFormat('ko-KR', { timeZone: SEOUL_TIME_ZONE, hour: '2-digit', minute: '2-digit', hour12: false })

function toDateKey(value: Date | string) {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: SEOUL_TIME_ZONE, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date(value))
  const get = (type: string) => parts.find((part) => part.type === type)?.value ?? ''
  return `${get('year')}-${get('month')}-${get('day')}`
}

function parseDateKey(value: string) {
  const [year = 1970, month = 1, day = 1] = value.split('-').map(Number)
  return new Date(year, month - 1, day, 12)
}

function formatDate(value: string) { return dateFormatter.format(new Date(value)) }
function formatDateKey(value: string) { return fullDateFormatter.format(parseDateKey(value)) }
function formatTimeRange(startAt: string, endAt: string) { return `${timeFormatter.format(new Date(startAt))} – ${timeFormatter.format(new Date(endAt))}` }

function getService(serviceName: string) {
  return serviceCatalog[serviceName] ?? { name: serviceName, description: '예약 가능한 서비스', duration: '60분', price: '현장 결제' }
}

function getCalendarDays(month: Date) {
  const first = new Date(month.getFullYear(), month.getMonth(), 1, 12)
  const firstSunday = new Date(first)
  firstSunday.setDate(first.getDate() - first.getDay())
  return Array.from({ length: 42 }, (_, index) => {
    const date = new Date(firstSunday)
    date.setDate(firstSunday.getDate() + index)
    return date
  })
}

function getErrorMessage(error: unknown) {
  if (error instanceof ApiError) return error.message
  if (error instanceof TypeError) return '서버에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.'
  return '예상하지 못한 오류가 발생했습니다.'
}

function scrollToSection(id: string) { document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' }) }

function App() {
  const [adminMode, setAdminMode] = useState(false)
  const [adminSession, setAdminSession] = useState<AdminSession | null>(null)
  const [adminChecking, setAdminChecking] = useState(false)
  const [customerSession, setCustomerSession] = useState<UserSession | null>(null)
  const [customerChecking, setCustomerChecking] = useState(true)
  const [loginNotice, setLoginNotice] = useState('')
  const [slots, setSlots] = useState<Slot[]>([])
  const [reservations, setReservations] = useState<Reservation[]>([])
  const [waitlists, setWaitlists] = useState<Waitlist[]>([])
  const [selectedUserId, setSelectedUserId] = useState<number | null>(null)
  const [selectedService, setSelectedService] = useState('')
  const [selectedDate, setSelectedDate] = useState('')
  const [selectedSlotId, setSelectedSlotId] = useState<number | null>(null)
  const [visibleMonth, setVisibleMonth] = useState(() => {
    const now = new Date()
    return new Date(now.getFullYear(), now.getMonth(), 1, 12)
  })
  const [historyOpen, setHistoryOpen] = useState(false)
  const [initialLoading, setInitialLoading] = useState(true)
  const [activityLoading, setActivityLoading] = useState(false)
  const [actionKey, setActionKey] = useState<string | null>(null)
  const [notice, setNotice] = useState<Notice>(null)
  const [dialog, setDialog] = useState<DialogAction>(null)
  const [rescheduleDate, setRescheduleDate] = useState('')
  const [rescheduleSlotId, setRescheduleSlotId] = useState<number | null>(null)
  const [holdSecondsRemaining, setHoldSecondsRemaining] = useState<number | null>(null)
  const [timedOutHoldId, setTimedOutHoldId] = useState<string | null>(null)
  const [holdStorageRevision, setHoldStorageRevision] = useState(0)
  const [customerSection, setCustomerSection] = useState<CustomerSection>(() => window.location.hash === '#my-bookings' ? 'my-bookings' : 'booking')
  const [bookingInView, setBookingInView] = useState(() => window.location.hash === '#booking')
  const reservationRequestRef = useRef<number | null>(null)
  const confirmingHoldIdRef = useRef<string | null>(null)
  const unresolvedHoldIdRef = useRef<string | null>(null)
  const recoveredHoldUserIdRef = useRef<number | null>(null)
  const dialogStateRef = useRef<DialogAction>(null)
  const waitlistsStateRef = useRef<Waitlist[]>([])
  const currentUserIdRef = useRef<number | null>(null)
  dialogStateRef.current = dialog
  waitlistsStateRef.current = waitlists
  currentUserIdRef.current = selectedUserId

  useEffect(() => {
    if (window.location.hash === '#admin') {
      void openAdmin()
    }
  }, [])

  const customerSignedIn = customerSession !== null
  useEffect(() => {
    if (customerChecking) return
    if (adminMode || !customerSignedIn) {
      setBookingInView(false)
      return
    }
    if (typeof IntersectionObserver === 'undefined') return
    const bookingSection = document.getElementById('booking')
    if (!bookingSection) return

    const observer = new IntersectionObserver(([entry]) => {
      setBookingInView(entry?.isIntersecting ?? false)
    }, { threshold: 0.01 })
    observer.observe(bookingSection)
    return () => observer.disconnect()
  }, [adminMode, customerChecking, customerSignedIn])

  const applyCustomerSession = useCallback((session: UserSession | null) => {
    setCustomerSession(session)
    setSelectedUserId(session?.userId ?? null)
    setReservations([])
    setWaitlists([])
    setDialog(null)
    setActionKey(null)
    setTimedOutHoldId(null)
    confirmingHoldIdRef.current = null
    unresolvedHoldIdRef.current = null
    recoveredHoldUserIdRef.current = null
  }, [])

  useEffect(() => {
    function handleExpiredSession() {
      if (currentUserIdRef.current === null) return
      applyCustomerSession(null)
      setLoginNotice('로그인이 만료되었어요. 다시 로그인해 주세요.')
    }

    // 같은 브라우저의 탭은 세션을 공유하므로 다른 탭의 로그인·로그아웃을 따라간다.
    async function handleSessionStorage(event: StorageEvent) {
      if (event.key !== USER_SESSION_CHANGE_KEY) return
      try {
        const session = await api.restoreUserSession()
        if ((session?.userId ?? null) === currentUserIdRef.current) return
        applyCustomerSession(session)
        setLoginNotice(session ? '' : '다른 창에서 로그아웃했어요.')
      } catch {
        // 확인하지 못한 계정으로 계속 요청하지 않도록 화면을 닫는다.
        applyCustomerSession(null)
        setLoginNotice('로그인 상태를 확인하지 못했어요. 다시 로그인해 주세요.')
      }
    }

    const handleStorage = (event: StorageEvent) => { void handleSessionStorage(event) }
    window.addEventListener(USER_SESSION_EXPIRED_EVENT, handleExpiredSession)
    window.addEventListener('storage', handleStorage)
    return () => {
      window.removeEventListener(USER_SESSION_EXPIRED_EVENT, handleExpiredSession)
      window.removeEventListener('storage', handleStorage)
    }
  }, [applyCustomerSession])

  const loadActivity = useCallback(async (userId: number) => {
    setActivityLoading(true)
    try {
      const [nextReservations, nextWaitlists] = await Promise.all([api.getReservations(), api.getWaitlists()])
      if (currentUserIdRef.current !== userId) return
      setReservations(nextReservations)
      setWaitlists(nextWaitlists)
    } finally { setActivityLoading(false) }
  }, [])

  const refreshAll = useCallback(async (userId: number) => {
    const [nextSlots] = await Promise.all([api.getSlots(), loadActivity(userId)])
    setSlots(nextSlots)
  }, [loadActivity])

  const refreshSlots = useCallback(async () => {
    setSlots(await api.getSlots())
  }, [])

  useEffect(() => {
    let active = true
    async function initialize() {
      try {
        const [nextSession, nextSlots] = await Promise.all([api.restoreUserSession(), api.getSlots()])
        if (!active) return
        setCustomerSession(nextSession)
        setSlots(nextSlots)
        setSelectedUserId(nextSession?.userId ?? null)
      } catch (error) {
        if (active) setNotice({ kind: 'error', message: getErrorMessage(error) })
      } finally {
        if (active) {
          setCustomerChecking(false)
          setInitialLoading(false)
        }
      }
    }
    void initialize()
    return () => { active = false }
  }, [])

  useEffect(() => {
    if (dialog !== null || initialLoading || selectedUserId === null) return
    const storedHold = loadActiveHold(selectedUserId)
    if (!storedHold) return
    const heldSlot = slots.find((slot) => slot.slotId === storedHold.slotId)
    if (!heldSlot) {
      clearActiveHold(storedHold.userId, storedHold.holdId)
      return
    }
    setDialog({ kind: 'hold', slot: heldSlot, hold: storedHold })
  }, [dialog, holdStorageRevision, initialLoading, selectedUserId, slots])

  useEffect(() => {
    if (dialog !== null || initialLoading || selectedUserId === null) return
    if (recoveredHoldUserIdRef.current === selectedUserId) return
    recoveredHoldUserIdRef.current = selectedUserId
    if (loadActiveHold(selectedUserId) !== null) return

    let active = true
    void api.getActiveReservationHold()
      .then((hold) => {
        if (!active || !hold) return
        const heldSlot = slots.find((slot) => slot.slotId === hold.slotId)
        if (!heldSlot) return
        saveActiveHold(hold)
        setDialog((current) => current === null ? { kind: 'hold', slot: heldSlot, hold } : current)
      })
      .catch(() => {
        // Redis recovery is optional; normal PostgreSQL-backed browsing remains available.
      })
    return () => { active = false }
  }, [dialog, initialLoading, selectedUserId, slots])

  useEffect(() => {
    function handleHoldStorage(event: StorageEvent) {
      if (!isActiveHoldStorageKey(event.key) || (event.storageArea !== null && event.storageArea !== localStorage)) return
      const previousHold = parseActiveHold(event.oldValue, Number.NEGATIVE_INFINITY)
      const nextHold = parseActiveHold(event.newValue)
      const eventHold = nextHold ?? previousHold
      if (!eventHold || eventHold.userId !== selectedUserId) return
      setHoldStorageRevision((current) => current + 1)

      const currentDialog = dialogStateRef.current
      if (currentDialog?.kind !== 'hold' || previousHold?.holdId !== currentDialog.hold.holdId || nextHold?.holdId === currentDialog.hold.holdId) return

      confirmingHoldIdRef.current = null
      unresolvedHoldIdRef.current = null
      setTimedOutHoldId(null)
      setActionKey(null)
      setDialog(null)
      setNotice({ kind: 'success', message: '다른 창에서 예약 상태가 변경되어 최신 내역을 불러왔어요.' })
      if (selectedUserId !== null) void refreshAll(selectedUserId).catch(() => undefined)
    }

    window.addEventListener('storage', handleHoldStorage)
    return () => window.removeEventListener('storage', handleHoldStorage)
  }, [refreshAll, selectedUserId])

  useEffect(() => {
    if (selectedUserId === null) return
    setNotice(null)
    void loadActivity(selectedUserId).catch((error: unknown) => setNotice({ kind: 'error', message: getErrorMessage(error) }))
  }, [loadActivity, selectedUserId])

  useEffect(() => {
    if (dialog?.kind !== 'hold') {
      unresolvedHoldIdRef.current = null
      setHoldSecondsRemaining(null)
      return
    }

    const expiresAt = new Date(dialog.hold.expiresAt).getTime()
    const updateCountdown = () => {
      const seconds = Math.max(0, Math.ceil((expiresAt - Date.now()) / 1000))
      setHoldSecondsRemaining(seconds)
      if (seconds === 0) {
        if (confirmingHoldIdRef.current === dialog.hold.holdId || unresolvedHoldIdRef.current === dialog.hold.holdId) return
        clearActiveHold(dialog.hold.userId, dialog.hold.holdId)
        setDialog((current) => current?.kind === 'hold' && current.hold.holdId === dialog.hold.holdId ? null : current)
        setNotice({ kind: 'error', message: '예약 가능 시간을 초과했어요. 시간을 다시 선택해 주세요.' })
        if (selectedUserId !== null) void refreshAll(selectedUserId).catch(() => undefined)
      }
    }

    updateCountdown()
    const timer = window.setInterval(updateCountdown, 250)
    return () => window.clearInterval(timer)
  }, [dialog, refreshAll, selectedUserId])

  useEffect(() => {
    if (dialog?.kind !== 'hold' || selectedUserId === null) return
    const activeDialog = dialog
    const activeUserId = selectedUserId
    let active = true
    let checking = false

    async function reconcileActiveHold() {
      if (checking || confirmingHoldIdRef.current === activeDialog.hold.holdId || unresolvedHoldIdRef.current === activeDialog.hold.holdId) return
      checking = true
      try {
        const serverHold = await api.getActiveReservationHold()
        if (!active || confirmingHoldIdRef.current === activeDialog.hold.holdId || unresolvedHoldIdRef.current === activeDialog.hold.holdId) return
        if (serverHold?.holdId === activeDialog.hold.holdId) return

        clearActiveHold(activeDialog.hold.userId, activeDialog.hold.holdId)
        const serverSlot = serverHold ? slots.find((slot) => slot.slotId === serverHold.slotId) : undefined
        if (serverHold && serverSlot) saveActiveHold(serverHold)
        setDialog((current) => {
          if (current?.kind !== 'hold' || current.hold.holdId !== activeDialog.hold.holdId) return current
          return serverHold && serverSlot ? { kind: 'hold', slot: serverSlot, hold: serverHold } : null
        })
        setNotice({ kind: 'success', message: '다른 화면에서 예약 상태가 변경되어 최신 내역을 불러왔어요.' })
        await refreshAll(activeUserId).catch(() => undefined)
      } catch {
        // Keep the current hold when server reconciliation is temporarily unavailable.
      } finally {
        checking = false
      }
    }

    const handleFocus = () => { void reconcileActiveHold() }
    const handleVisibility = () => {
      if (document.visibilityState === 'visible') void reconcileActiveHold()
    }
    const interval = window.setInterval(() => { void reconcileActiveHold() }, HOLD_SYNC_INTERVAL_MS)
    window.addEventListener('focus', handleFocus)
    document.addEventListener('visibilitychange', handleVisibility)
    return () => {
      active = false
      window.clearInterval(interval)
      window.removeEventListener('focus', handleFocus)
      document.removeEventListener('visibilitychange', handleVisibility)
    }
  }, [dialog, refreshAll, selectedUserId, slots])

  useEffect(() => {
    if (adminMode || initialLoading || activityLoading || selectedUserId === null || dialog !== null) return
    const activeUserId = selectedUserId
    let active = true
    let checking = false

    async function syncCustomerActivity() {
      if (checking || document.visibilityState === 'hidden') return
      checking = true
      try {
        const previousWaitlists = waitlistsStateRef.current
        const [nextSlots, nextReservations, nextWaitlists] = await Promise.all([
          api.getSlots(),
          api.getReservations(),
          api.getWaitlists(),
        ])
        if (!active) return

        const previousById = new Map(previousWaitlists.map((waitlist) => [waitlist.waitlistId, waitlist.status]))
        const newlyNotified = nextWaitlists.some((waitlist) =>
          waitlist.status === 'NOTIFIED' && previousById.get(waitlist.waitlistId) === 'WAITING')
        setSlots(nextSlots)
        setReservations(nextReservations)
        setWaitlists(nextWaitlists)
        if (newlyNotified) {
          setNotice({ kind: 'success', message: '기다리던 자리가 열렸어요. 내 예약에서 바로 예약할 수 있어요.' })
        }
      } catch {
        // Background synchronization retries on the next interval or focus.
      } finally {
        checking = false
      }
    }

    const handleFocus = () => { void syncCustomerActivity() }
    const handleVisibility = () => {
      if (document.visibilityState === 'visible') void syncCustomerActivity()
    }
    const interval = window.setInterval(() => { void syncCustomerActivity() }, CUSTOMER_ACTIVITY_SYNC_INTERVAL_MS)
    window.addEventListener('focus', handleFocus)
    document.addEventListener('visibilitychange', handleVisibility)
    return () => {
      active = false
      window.clearInterval(interval)
      window.removeEventListener('focus', handleFocus)
      document.removeEventListener('visibilitychange', handleVisibility)
    }
  }, [activityLoading, adminMode, dialog, initialLoading, selectedUserId])

  const futureSlots = useMemo(() => slots.filter((slot) => new Date(slot.endAt).getTime() > Date.now()), [slots])
  const serviceNames = useMemo(() => [...new Set(futureSlots.map((slot) => slot.serviceName))], [futureSlots])

  useEffect(() => {
    const firstService = serviceNames[0]
    if (!selectedService && firstService) setSelectedService(firstService)
  }, [selectedService, serviceNames])

  useEffect(() => {
    if (!selectedService || selectedDate) return
    const firstSlot = futureSlots.find((slot) => slot.serviceName === selectedService)
    if (!firstSlot) return
    const dateKey = toDateKey(firstSlot.startAt)
    const date = parseDateKey(dateKey)
    setSelectedDate(dateKey)
    setVisibleMonth(new Date(date.getFullYear(), date.getMonth(), 1, 12))
  }, [futureSlots, selectedDate, selectedService])

  const activeReservations = useMemo(() => reservations
    .filter((reservation) => reservation.status === 'RESERVED' && new Date(reservation.endAt).getTime() > Date.now())
    .sort((a, b) => new Date(a.startAt).getTime() - new Date(b.startAt).getTime()), [reservations])
  const activeWaitlists = useMemo(() => waitlists.filter((waitlist) => ACTIVE_WAITLIST_STATUSES.has(waitlist.status)), [waitlists])
  const historyItems = useMemo(() => reservations.filter((reservation) => reservation.status === 'CANCELED' || new Date(reservation.endAt).getTime() <= Date.now()), [reservations])
  const selectedUser = customerSession
  const selectedServiceInfo = selectedService ? getService(selectedService) : null

  const serviceDateSlots = useMemo(() => {
    const grouped = new Map<string, Slot[]>()
    futureSlots.filter((slot) => slot.serviceName === selectedService).forEach((slot) => {
      const key = toDateKey(slot.startAt)
      grouped.set(key, [...(grouped.get(key) ?? []), slot])
    })
    return grouped
  }, [futureSlots, selectedService])

  const selectedDateSlots = useMemo(() => (serviceDateSlots.get(selectedDate) ?? []).sort((a, b) => new Date(a.startAt).getTime() - new Date(b.startAt).getTime()), [selectedDate, serviceDateSlots])
  const selectedSlot = selectedDateSlots.find((slot) => slot.slotId === selectedSlotId) ?? null
  const calendarDays = useMemo(() => getCalendarDays(visibleMonth), [visibleMonth])
  const rescheduleReservation = dialog?.kind === 'reschedule' ? dialog.reservation : null
  const rescheduleCandidates = useMemo(() => {
    if (!rescheduleReservation) return []
    return futureSlots
      .filter((slot) => slot.slotId !== rescheduleReservation.slotId
        && slot.serviceName === rescheduleReservation.serviceName
        && slot.status === 'OPEN'
        && slot.available
        && !reservationFor(slot.slotId))
      .sort((left, right) => new Date(left.startAt).getTime() - new Date(right.startAt).getTime())
  }, [activeReservations, futureSlots, rescheduleReservation])
  const rescheduleDates = useMemo(() => [...new Set(rescheduleCandidates.map((slot) => toDateKey(slot.startAt)))], [rescheduleCandidates])
  const rescheduleDateSlots = useMemo(() => rescheduleCandidates.filter((slot) => toDateKey(slot.startAt) === rescheduleDate), [rescheduleCandidates, rescheduleDate])
  const rescheduleTarget = rescheduleCandidates.find((slot) => slot.slotId === rescheduleSlotId) ?? null
  const holdConfirmationTimedOut = dialog?.kind === 'hold' && timedOutHoldId === dialog.hold.holdId

  async function runAction(key: string, task: () => Promise<unknown>, success: string) {
    if (selectedUserId === null) return false
    setActionKey(key)
    setNotice(null)
    try {
      await task()
      await refreshAll(selectedUserId)
      setNotice({ kind: 'success', message: success })
      return true
    } catch (error) {
      setNotice({ kind: 'error', message: getErrorMessage(error) })
      return false
    } finally { setActionKey(null) }
  }

  function reservationFor(slotId: number) { return activeReservations.find((reservation) => reservation.slotId === slotId) }
  function waitlistFor(slotId: number) { return activeWaitlists.find((waitlist) => waitlist.slotId === slotId || waitlist.matchedSlotId === slotId) }

  const selectedSlotReservation = selectedSlot ? reservationFor(selectedSlot.slotId) : undefined
  const selectedSlotWaitlist = selectedSlot ? waitlistFor(selectedSlot.slotId) : undefined
  const selectedSlotNotified = selectedSlotWaitlist?.status === 'NOTIFIED'
  const selectedSlotActionDisabled = !selectedSlot || Boolean(selectedSlotReservation || (selectedSlotWaitlist && !selectedSlotNotified) || actionKey || selectedSlot.status === 'CLOSED')
  const selectedSlotActionLabel = !selectedSlot
    ? '시간을 선택해 주세요'
    : selectedSlotReservation
      ? '이미 예약한 시간이에요'
      : selectedSlotWaitlist && !selectedSlotNotified
        ? '빈자리 알림을 기다리는 중'
        : selectedSlot.status === 'CLOSED'
          ? '운영 마감된 시간이에요'
          : actionKey === `slot-${selectedSlot.slotId}`
            ? '시간 확보 중…'
            : selectedSlot.available || selectedSlotNotified
              ? '이 시간으로 예약하기'
              : '이 시간 빈자리 알림받기'

  async function beginReservation(slot: Slot) {
    if (selectedUserId === null || reservationRequestRef.current !== null) return
    const notifiedWaitlist = waitlistFor(slot.slotId)
    if (notifiedWaitlist?.status === 'NOTIFIED') {
      setDialog({ kind: 'reserve', slot })
      return
    }

    reservationRequestRef.current = slot.slotId
    setActionKey(`slot-${slot.slotId}`)
    setNotice(null)
    try {
      const hold = await api.createReservationHold(slot.slotId)
      saveActiveHold(hold)
      unresolvedHoldIdRef.current = null
      setTimedOutHoldId(null)
      setDialog({ kind: 'hold', slot, hold })
    } catch (error) {
      setNotice({ kind: 'error', message: getErrorMessage(error) })
      await refreshAll(selectedUserId).catch(() => undefined)
    } finally {
      reservationRequestRef.current = null
      setActionKey(null)
    }
  }

  function runSelectedSlotAction() {
    if (!selectedSlot || selectedSlotActionDisabled) return
    if (selectedSlot.available || selectedSlotNotified) {
      void beginReservation(selectedSlot)
    } else {
      setDialog({ kind: 'wait', slot: selectedSlot })
    }
  }

  async function closeDialog() {
    if (actionKey !== null) return
    const currentDialog = dialog
    setDialog(null)
    setRescheduleDate('')
    setRescheduleSlotId(null)
    if (currentDialog?.kind !== 'hold') return

    clearActiveHold(currentDialog.hold.userId, currentDialog.hold.holdId)
    if (unresolvedHoldIdRef.current === currentDialog.hold.holdId) unresolvedHoldIdRef.current = null
    setTimedOutHoldId((current) => current === currentDialog.hold.holdId ? null : current)

    setActionKey(`hold-${currentDialog.hold.holdId}`)
    try {
      await api.cancelReservationHold(currentDialog.hold.holdId)
    } catch (error) {
      if (!(error instanceof ApiError) || error.code !== 'HOLD_NOT_FOUND_OR_EXPIRED') {
        setNotice({ kind: 'error', message: '시간 확보를 바로 해제하지 못했어요. 잠시 후 자동으로 해제됩니다.' })
      }
    } finally {
      setActionKey(null)
    }
  }

  async function confirmHeldReservation(currentDialog: Extract<DialogAction, { kind: 'hold' }>) {
    if (selectedUserId === null || confirmingHoldIdRef.current !== null) return false
    const key = `hold-${currentDialog.hold.holdId}`
    confirmingHoldIdRef.current = currentDialog.hold.holdId
    unresolvedHoldIdRef.current = null
    setTimedOutHoldId(null)
    setActionKey(key)
    setNotice(null)
    try {
      await api.confirmReservationHold(currentDialog.hold.holdId)
      clearActiveHold(currentDialog.hold.userId, currentDialog.hold.holdId)
      unresolvedHoldIdRef.current = currentDialog.hold.holdId
      await refreshAll(selectedUserId).catch(() => undefined)
      setNotice({ kind: 'success', message: `${formatDate(currentDialog.slot.startAt)} 예약이 완료되었습니다.` })
      return true
    } catch (error) {
      if (error instanceof ApiError && error.code === 'REQUEST_TIMEOUT') {
        unresolvedHoldIdRef.current = currentDialog.hold.holdId
        setTimedOutHoldId(currentDialog.hold.holdId)
      } else if (error instanceof ApiError && error.code === 'HOLD_NOT_FOUND_OR_EXPIRED') {
        clearActiveHold(currentDialog.hold.userId, currentDialog.hold.holdId)
        unresolvedHoldIdRef.current = null
        setTimedOutHoldId(null)
        setDialog((current) => current?.kind === 'hold' && current.hold.holdId === currentDialog.hold.holdId ? null : current)
        setNotice({ kind: 'error', message: '예약 가능 시간을 초과했어요. 시간을 다시 선택해 주세요.' })
        await refreshAll(selectedUserId).catch(() => undefined)
      } else {
        setNotice({ kind: 'error', message: getErrorMessage(error) })
      }
      return false
    } finally {
      if (confirmingHoldIdRef.current === currentDialog.hold.holdId) confirmingHoldIdRef.current = null
      setActionKey(null)
    }
  }

  async function confirmDialog() {
    if (!dialog || selectedUserId === null) return
    let completed = false
    if (dialog.kind === 'hold') {
      completed = await confirmHeldReservation(dialog)
    } else if (dialog.kind === 'reserve') {
      const notifiedWaitlist = waitlistFor(dialog.slot.slotId)
      completed = await runAction(`slot-${dialog.slot.slotId}`, () => api.createReservation(dialog.slot.slotId, notifiedWaitlist?.waitlistId), `${formatDate(dialog.slot.startAt)} 예약이 완료되었습니다.`)
    } else if (dialog.kind === 'wait') {
      completed = await runAction(`slot-${dialog.slot.slotId}`, () => api.joinWaitlist(dialog.slot.slotId), '빈자리가 생기면 바로 알려드릴게요.')
    } else if (dialog.kind === 'condition') {
      completed = await runAction(`condition-${dialog.dateKey}`, () => api.joinConditionalWaitlist(dialog.serviceName, `${dialog.dateKey}T00:00:00+09:00`, `${dialog.dateKey}T23:59:59+09:00`), '선택한 날짜에 자리가 생기면 알려드릴게요.')
    } else if (dialog.kind === 'reschedule' && rescheduleTarget) {
      completed = await runAction(`reservation-${dialog.reservation.reservationId}`, () => api.rescheduleReservation(dialog.reservation.reservationId, rescheduleTarget.slotId), `${formatDate(rescheduleTarget.startAt)} ${formatTimeRange(rescheduleTarget.startAt, rescheduleTarget.endAt)}로 예약을 변경했습니다.`)
    } else if (dialog.kind === 'cancel-reservation') {
      completed = await runAction(`reservation-${dialog.reservation.reservationId}`, () => api.cancelReservation(dialog.reservation.reservationId), '예약을 취소했습니다.')
    } else if (dialog.kind === 'cancel-waitlist') {
      completed = await runAction(`waitlist-${dialog.waitlist.waitlistId}`, () => api.cancelWaitlist(dialog.waitlist.waitlistId), '대기 신청을 취소했습니다.')
    }
    if (completed) { setDialog(null); setSelectedSlotId(null); setRescheduleDate(''); setRescheduleSlotId(null) }
  }

  function openRescheduleDialog(reservation: Reservation) {
    const candidates = futureSlots
      .filter((slot) => slot.slotId !== reservation.slotId
        && slot.serviceName === reservation.serviceName
        && slot.status === 'OPEN'
        && slot.available
        && !reservationFor(slot.slotId))
      .sort((left, right) => new Date(left.startAt).getTime() - new Date(right.startAt).getTime())
    setRescheduleDate(candidates[0] ? toDateKey(candidates[0].startAt) : '')
    setRescheduleSlotId(null)
    setDialog({ kind: 'reschedule', reservation })
  }

  function selectService(serviceName: string) {
    const firstSlot = futureSlots.find((slot) => slot.serviceName === serviceName)
    setSelectedService(serviceName)
    setSelectedSlotId(null)
    if (firstSlot) {
      const dateKey = toDateKey(firstSlot.startAt)
      const date = parseDateKey(dateKey)
      setSelectedDate(dateKey)
      setVisibleMonth(new Date(date.getFullYear(), date.getMonth(), 1, 12))
    }
  }

  const currentMonth = new Date()
  currentMonth.setDate(1)
  currentMonth.setHours(12, 0, 0, 0)
  const lastMonth = new Date(currentMonth.getFullYear(), currentMonth.getMonth() + 2, 1, 12)
  const canGoPrevious = visibleMonth.getTime() > currentMonth.getTime()
  const canGoNext = visibleMonth.getTime() < lastMonth.getTime()
  const tomorrow = new Date()
  tomorrow.setDate(tomorrow.getDate() + 1)
  const tomorrowKey = toDateKey(tomorrow)
  const tomorrowOpenCount = futureSlots.filter((slot) => toDateKey(slot.startAt) === tomorrowKey && slot.available).length

  function showCustomerSection(id: CustomerSection) {
    setAdminMode(false)
    setCustomerSection(id)
    setBookingInView(id === 'booking')
    window.history.replaceState(null, '', `#${id}`)
    window.setTimeout(() => scrollToSection(id), 0)
  }

  async function openAdmin() {
    window.history.replaceState(null, '', '#admin')
    setAdminMode(true)
    setAdminChecking(true)
    window.scrollTo({ top: 0, behavior: 'smooth' })
    try {
      setAdminSession(await api.restoreAdminSession())
    } catch (error) {
      setNotice({ kind: 'error', message: getErrorMessage(error) })
      setAdminSession(null)
    } finally {
      setAdminChecking(false)
    }
  }

  function logoutAdmin() {
    api.logoutAdmin()
    setAdminSession(null)
  }

  function authenticateCustomer(session: UserSession) {
    applyCustomerSession(session)
    setLoginNotice('')
    setNotice(null)
    announceUserSessionChange()
  }

  async function logoutCustomer() {
    try {
      await api.logoutUser()
    } catch (error) {
      setNotice({ kind: 'error', message: `로그아웃하지 못했어요. ${getErrorMessage(error)}` })
      return
    }
    applyCustomerSession(null)
    setLoginNotice('')
    setNotice(null)
    announceUserSessionChange()
  }

  return (
    <div className={`app-shell ${adminMode ? 'is-admin' : 'is-customer'}`}>
      <header className="topbar">
        <a className="brand" href="#top" aria-label="WaitFlow 홈"><span className="brand-mark" aria-hidden="true"><span /><span /><span /></span><span>WaitFlow</span></a>
        <nav aria-label="주요 메뉴">{adminMode ? <button className="mode-toggle" type="button" onClick={() => showCustomerSection('booking')}>고객 화면</button> : <><button type="button" onClick={() => showCustomerSection('booking')}>예약하기</button><button type="button" onClick={() => showCustomerSection('my-bookings')}>내 예약</button><button className="mode-toggle" type="button" onClick={() => void openAdmin()}>운영 관리</button></>}</nav>
        {adminMode ? <span className="admin-mode-badge">{adminSession ? `${adminSession.username} · ADMIN` : '운영자 로그인'}</span> : customerSession ? <div className="account-picker">
          <span className="avatar" aria-hidden="true">{selectedUser?.name?.slice(0, 1) ?? 'U'}</span>
          <span>{customerSession.name}</span>
          <button type="button" onClick={() => void logoutCustomer()}>로그아웃</button>
        </div> : <span className="admin-mode-badge">고객 로그인</span>}
      </header>

      {adminMode ? adminChecking
        ? <main className="admin-login-page"><div className="loading-copy">운영자 세션을 확인하는 중…</div></main>
        : adminSession
          ? <AdminPanel slots={slots} username={adminSession.username} onBack={() => showCustomerSection('booking')} onLogout={logoutAdmin} onUnauthorized={logoutAdmin} onSlotsChange={refreshSlots} />
          : <AdminLogin onAuthenticated={setAdminSession} onBack={() => showCustomerSection('booking')} />
        : customerChecking
          ? <main className="admin-login-page"><div className="loading-copy">고객 세션을 확인하는 중…</div></main>
          : !customerSession
            ? <CustomerLogin notice={loginNotice} onAuthenticated={authenticateCustomer} onAdmin={() => void openAdmin()} />
            : <main id="top">
        <section className="welcome" aria-labelledby="welcome-title">
          <div>
            <p className="eyebrow">간편한 예약과 빈자리 알림</p>
            <h1 id="welcome-title">{selectedUser?.name ?? '고객'}님,<br />언제 방문하시겠어요?</h1>
            <p>원하는 서비스와 날짜를 고르면 가능한 시간을 바로 확인할 수 있어요.</p>
            <button className="primary-button" type="button" onClick={() => showCustomerSection('booking')}>예약 시작하기</button>
          </div>
          <aside className="welcome-summary" aria-label="나의 이용 현황">
            <div className="summary-highlight"><span>내일 예약 가능한 시간</span><strong>{tomorrowOpenCount}<small>개</small></strong></div>
            <div className="summary-row"><span>예정된 예약</span><strong>{activeReservations.length}</strong></div>
            <div className="summary-row"><span>기다리는 자리</span><strong>{activeWaitlists.length}</strong></div>
          </aside>
        </section>

        {notice && <div className={`notice notice--${notice.kind}`} role="status"><span aria-hidden="true">{notice.kind === 'success' ? '✓' : '!'}</span><p>{notice.message}</p><button type="button" onClick={() => setNotice(null)} aria-label="알림 닫기">×</button></div>}

        <section className="booking-section" id="booking" aria-labelledby="booking-title">
          <div className="section-title"><span>예약하기</span><h2 id="booking-title">원하는 일정을 골라주세요</h2><p>서비스, 날짜, 시간을 순서대로 선택하면 예약 정보를 한눈에 확인할 수 있어요.</p></div>
          <div className="booking-layout" aria-busy={initialLoading}>
            <div className="booking-steps">
              <section className="booking-step" aria-labelledby="service-title">
                <div className="step-heading"><span>1</span><div><h3 id="service-title">서비스 선택</h3><p>받고 싶은 관리를 선택하세요.</p></div></div>
                <div className="service-options">
                  {initialLoading && [0, 1, 2].map((item) => <div className="service-card skeleton" key={item} />)}
                  {!initialLoading && serviceNames.map((serviceName) => {
                    const service = getService(serviceName)
                    return <button type="button" className={`service-card ${selectedService === serviceName ? 'is-selected' : ''}`} key={serviceName} onClick={() => selectService(serviceName)} aria-pressed={selectedService === serviceName}>
                      <span className="service-check" aria-hidden="true">{selectedService === serviceName ? '✓' : ''}</span><strong>{service.name}</strong><small>{service.description}</small><span className="service-meta">{service.duration} · {service.price}</span>
                    </button>
                  })}
                </div>
              </section>

              <section className="booking-step" aria-labelledby="date-title">
                <div className="step-heading"><span>2</span><div><h3 id="date-title">날짜 선택</h3><p>파란 점이 있는 날은 바로 예약할 수 있어요.</p></div></div>
                <div className="calendar">
                  <div className="calendar-header"><button type="button" disabled={!canGoPrevious} aria-label="이전 달" onClick={() => setVisibleMonth(new Date(visibleMonth.getFullYear(), visibleMonth.getMonth() - 1, 1, 12))}>‹</button><strong>{monthFormatter.format(visibleMonth)}</strong><button type="button" disabled={!canGoNext} aria-label="다음 달" onClick={() => setVisibleMonth(new Date(visibleMonth.getFullYear(), visibleMonth.getMonth() + 1, 1, 12))}>›</button></div>
                  <div className="calendar-weekdays" aria-hidden="true">{['일', '월', '화', '수', '목', '금', '토'].map((day) => <span key={day}>{day}</span>)}</div>
                  <div className="calendar-grid">
                    {calendarDays.map((date) => {
                      const dateKey = toDateKey(date)
                      const inMonth = date.getMonth() === visibleMonth.getMonth()
                      const isPast = dateKey < TODAY_KEY
                      const openCount = (serviceDateSlots.get(dateKey) ?? []).filter((slot) => slot.available).length
                      return <button type="button" key={dateKey} className={`${selectedDate === dateKey ? 'is-selected' : ''} ${openCount > 0 ? 'has-openings' : ''}`} disabled={!inMonth || isPast} aria-label={`${dateFormatter.format(date)}${openCount > 0 ? `, 예약 가능 ${openCount}개` : ', 빈자리 알림 신청 가능'}`} aria-pressed={selectedDate === dateKey} onClick={() => { setSelectedDate(dateKey); setSelectedSlotId(null) }}><span>{date.getDate()}</span>{inMonth && !isPast && <i aria-hidden="true" />}</button>
                    })}
                  </div>
                  <div className="calendar-legend"><span><i /> 예약 가능</span><span><i /> 일정 없음·만석</span></div>
                </div>
              </section>

              <section className="booking-step" aria-labelledby="time-title">
                <div className="step-heading"><span>3</span><div><h3 id="time-title">시간 선택</h3><p>{selectedDate ? formatDateKey(selectedDate) : '날짜를 먼저 선택해 주세요.'}</p></div></div>
                {selectedDateSlots.length > 0 ? <div className="time-options">
                  {selectedDateSlots.map((slot) => {
                    const reserved = Boolean(reservationFor(slot.slotId))
                    const waiting = Boolean(waitlistFor(slot.slotId))
                    return <button type="button" className={`${selectedSlotId === slot.slotId ? 'is-selected' : ''} ${slot.available ? '' : 'is-full'}`} key={slot.slotId} onClick={() => setSelectedSlotId(slot.slotId)} aria-pressed={selectedSlotId === slot.slotId}><strong>{timeFormatter.format(new Date(slot.startAt))}</strong><span>{reserved ? '예약 완료' : waiting ? '대기 중' : slot.status === 'CLOSED' ? '운영 마감' : slot.available ? `${slot.remainingCapacity}자리 남음` : '현재 만석'}</span></button>
                  })}
                </div> : <div className="no-times"><span aria-hidden="true">○</span><strong>선택한 날짜에는 등록된 시간이 없어요</strong><p>원하시면 이 날짜에 새 일정이 열릴 때 알려드릴게요.</p><button type="button" disabled={!selectedService || !selectedDate || actionKey !== null} onClick={() => setDialog({ kind: 'condition', serviceName: selectedService, dateKey: selectedDate })}>빈자리 알림 신청</button></div>}
              </section>
            </div>

            <aside className="booking-summary">
              <p>예약 정보</p><h3>{selectedServiceInfo?.name ?? '서비스를 선택해 주세요'}</h3>
              <dl><div><dt>날짜</dt><dd>{selectedDate ? formatDateKey(selectedDate) : '선택 전'}</dd></div><div><dt>시간</dt><dd>{selectedSlot ? formatTimeRange(selectedSlot.startAt, selectedSlot.endAt) : '선택 전'}</dd></div><div><dt>소요 시간</dt><dd>{selectedServiceInfo?.duration ?? '—'}</dd></div><div><dt>예상 금액</dt><dd>{selectedServiceInfo?.price ?? '—'}</dd></div></dl>
              <button className="summary-action" type="button" disabled={selectedSlotActionDisabled} onClick={runSelectedSlotAction}>{selectedSlotActionLabel}</button>
              <p className="summary-note">예약을 시작하면 선택한 시간을 잠시 확보해요. 체험 화면에서는 결제하지 않아요.</p>
            </aside>
          </div>
        </section>

        <section className="my-section" id="my-bookings" aria-labelledby="my-title">
          <div className="section-title section-title--row"><div><span>내 예약</span><h2 id="my-title">신청한 일정을 관리하세요</h2></div><button className="refresh-button" type="button" disabled={selectedUserId === null || activityLoading} onClick={() => selectedUserId !== null && void refreshAll(selectedUserId).catch((error: unknown) => setNotice({ kind: 'error', message: getErrorMessage(error) }))}>↻ 새로고침</button></div>
          <div className="manage-block">
            <div className="manage-heading"><h3>예정된 예약</h3><span>{activeReservations.length}</span></div>
            {activityLoading && <div className="loading-copy">예약 내역을 불러오는 중…</div>}
            {!activityLoading && activeReservations.length === 0 && <div className="empty-manage"><strong>예정된 예약이 없어요</strong><p>원하는 날짜를 골라 첫 예약을 만들어 보세요.</p><button type="button" onClick={() => showCustomerSection('booking')}>예약하러 가기</button></div>}
            {!activityLoading && activeReservations.map((reservation) => <article className="manage-item" key={reservation.reservationId}><div className="manage-date"><strong>{new Date(reservation.startAt).getDate()}</strong><span>{new Intl.DateTimeFormat('ko-KR', { month: 'short', timeZone: SEOUL_TIME_ZONE }).format(new Date(reservation.startAt))}</span></div><div className="manage-detail"><span className="status-chip status-chip--reserved">예약 확정</span><h4>{getService(reservation.serviceName).name}</h4><p>{formatDate(reservation.startAt)} · {formatTimeRange(reservation.startAt, reservation.endAt)}</p></div><div className="manage-actions"><button className="secondary-button accent" type="button" disabled={actionKey !== null} onClick={() => openRescheduleDialog(reservation)}>일정 변경</button><button className="secondary-button danger" type="button" disabled={actionKey !== null} onClick={() => setDialog({ kind: 'cancel-reservation', reservation })}>예약 취소</button></div></article>)}
          </div>

          <div className="manage-block">
            <div className="manage-heading"><h3>빈자리 알림</h3><span>{activeWaitlists.length}</span></div>
            {!activityLoading && activeWaitlists.length === 0 && <div className="empty-row">기다리고 있는 자리가 없어요.</div>}
            {!activityLoading && activeWaitlists.map((waitlist) => {
              const slot = slots.find((item) => item.slotId === (waitlist.matchedSlotId ?? waitlist.slotId))
              const serviceName = slot?.serviceName ?? waitlist.serviceName ?? '조건 대기'
              return <article className="manage-item" key={waitlist.waitlistId}><div className="wait-icon" aria-hidden="true">⌛</div><div className="manage-detail"><span className={`status-chip status-chip--${waitlist.status.toLowerCase()}`}>{waitlist.status === 'NOTIFIED' ? '지금 예약 가능' : '알림 대기 중'}</span><h4>{getService(serviceName).name}</h4><p>{slot ? `${formatDate(slot.startAt)} · ${formatTimeRange(slot.startAt, slot.endAt)}` : waitlist.availableFrom ? `${formatDate(waitlist.availableFrom)} 중 가능한 시간` : '조건에 맞는 시간을 찾고 있어요'}</p></div>{waitlist.status === 'NOTIFIED' && slot ? <button className="secondary-button accent" type="button" onClick={() => setDialog({ kind: 'reserve', slot })}>예약하기</button> : <button className="secondary-button" type="button" disabled={actionKey !== null} onClick={() => setDialog({ kind: 'cancel-waitlist', waitlist })}>알림 취소</button>}</article>
            })}
          </div>

          {historyItems.length > 0 && <div className="history-block"><button type="button" className="history-toggle" aria-expanded={historyOpen} onClick={() => setHistoryOpen((open) => !open)}>지난 예약 및 취소 내역 <span>{historyItems.length}</span><i aria-hidden="true">{historyOpen ? '⌃' : '⌄'}</i></button>{historyOpen && historyItems.map((reservation) => <div className="history-item" key={reservation.reservationId}><div><strong>{getService(reservation.serviceName).name}</strong><span>{formatDate(reservation.startAt)} · {formatTimeRange(reservation.startAt, reservation.endAt)}</span></div><span>{reservation.status === 'CANCELED' ? '취소됨' : '이용 완료'}</span></div>)}</div>}
        </section>
      </main>}

      <footer><div className="brand brand--footer"><span className="brand-mark" aria-hidden="true"><span /><span /><span /></span><span>WaitFlow</span></div><p>원하는 시간은 예약하고, 빈자리는 기다리지 말고 알림받으세요.</p></footer>

      {!adminMode && customerSession && <nav className="mobile-navigation" aria-label="모바일 주요 메뉴">
        <button type="button" aria-current={customerSection === 'booking' ? 'page' : undefined} onClick={() => showCustomerSection('booking')}><span className="mobile-nav-icon mobile-nav-icon--booking" aria-hidden="true" /><span>예약</span></button>
        <button type="button" aria-current={customerSection === 'my-bookings' ? 'page' : undefined} onClick={() => showCustomerSection('my-bookings')}><span className="mobile-nav-icon mobile-nav-icon--history" aria-hidden="true" /><span>내 예약</span>{activeReservations.length + activeWaitlists.length > 0 && <strong aria-label={`진행 중 ${activeReservations.length + activeWaitlists.length}건`}>{activeReservations.length + activeWaitlists.length}</strong>}</button>
      </nav>}

      {!adminMode && customerSession && bookingInView && <aside className="mobile-booking-action" aria-label="모바일 예약 요약" aria-live="polite">
        <div><span>{selectedServiceInfo?.name ?? '예약 정보'}</span><strong>{selectedSlot ? `${formatDate(selectedSlot.startAt)} · ${timeFormatter.format(new Date(selectedSlot.startAt))}` : '시간을 선택해 주세요'}</strong></div>
        <button type="button" disabled={selectedSlotActionDisabled} onClick={runSelectedSlotAction}>{selectedSlotActionLabel}</button>
      </aside>}

      {dialog && <AccessibleDialog labelledBy="dialog-title" busy={actionKey !== null} onClose={closeDialog}><span className={`dialog-icon ${dialog.kind.startsWith('cancel') ? 'dialog-icon--danger' : ''}`} aria-hidden="true">{dialog.kind.startsWith('cancel') ? '!' : dialog.kind === 'hold' ? '⏱' : dialog.kind === 'reschedule' ? '↻' : '✓'}</span><h2 id="dialog-title">{dialog.kind === 'hold' ? '선택한 시간을 확보했어요' : dialog.kind === 'reserve' ? '이 일정으로 예약할까요?' : dialog.kind === 'wait' || dialog.kind === 'condition' ? '빈자리 알림을 신청할까요?' : dialog.kind === 'reschedule' ? '예약 일정 변경' : '정말 취소할까요?'}</h2>{dialog.kind === 'reschedule' ? <div className="reschedule-form"><div className="reschedule-current"><span>현재 일정</span><strong>{formatDate(dialog.reservation.startAt)} · {formatTimeRange(dialog.reservation.startAt, dialog.reservation.endAt)}</strong></div>{rescheduleCandidates.length > 0 ? <><label htmlFor="reschedule-date">새 날짜</label><input id="reschedule-date" type="date" min={TODAY_KEY} value={rescheduleDate} onChange={(event) => { setRescheduleDate(event.target.value); setRescheduleSlotId(null) }} /><div className="reschedule-date-shortcuts" aria-label="예약 가능한 날짜">{rescheduleDates.map((dateKey) => <button type="button" key={dateKey} className={rescheduleDate === dateKey ? 'is-selected' : ''} aria-pressed={rescheduleDate === dateKey} onClick={() => { setRescheduleDate(dateKey); setRescheduleSlotId(null) }}>{formatDateKey(dateKey)}</button>)}</div><fieldset><legend>새 시간</legend>{rescheduleDateSlots.length > 0 ? <div className="reschedule-times">{rescheduleDateSlots.map((slot) => <button type="button" key={slot.slotId} className={rescheduleSlotId === slot.slotId ? 'is-selected' : ''} aria-pressed={rescheduleSlotId === slot.slotId} onClick={() => setRescheduleSlotId(slot.slotId)}><strong>{formatTimeRange(slot.startAt, slot.endAt)}</strong><span>{slot.remainingCapacity}자리 남음</span></button>)}</div> : <p className="reschedule-empty">선택한 날짜에 변경 가능한 시간이 없어요.</p>}</fieldset>{rescheduleTarget && <div className="reschedule-next" role="status"><span>변경할 일정</span><strong>{formatDate(rescheduleTarget.startAt)} · {formatTimeRange(rescheduleTarget.startAt, rescheduleTarget.endAt)}</strong></div>}</> : <div className="reschedule-empty"><strong>현재 변경 가능한 일정이 없어요</strong><p>같은 서비스의 새로운 일정이 열리면 다시 확인해 주세요.</p></div>}</div> : <p>{dialog.kind === 'hold' || dialog.kind === 'reserve' ? `${getService(dialog.slot.serviceName).name} · ${formatDate(dialog.slot.startAt)} ${formatTimeRange(dialog.slot.startAt, dialog.slot.endAt)}` : dialog.kind === 'wait' ? `${getService(dialog.slot.serviceName).name} · ${formatDate(dialog.slot.startAt)} ${formatTimeRange(dialog.slot.startAt, dialog.slot.endAt)}` : dialog.kind === 'condition' ? `${getService(dialog.serviceName).name} · ${formatDateKey(dialog.dateKey)} 중 가능한 시간` : dialog.kind === 'cancel-reservation' ? `${getService(dialog.reservation.serviceName).name} 예약이 취소되며, 빈자리는 다음 대기자에게 안내돼요.` : '신청한 빈자리 알림을 더 이상 받을 수 없어요.'}</p>}{dialog.kind === 'hold' && <div className={`hold-timer ${holdSecondsRemaining !== null && holdSecondsRemaining <= 10 ? 'is-urgent' : ''}`} role="timer" aria-live="polite"><span><strong>{holdSecondsRemaining ?? '—'}</strong>초</span><p>{holdConfirmationTimedOut ? '서버 응답이 늦어 예약 결과를 다시 확인해야 해요.' : '남은 시간 안에 예약을 확정해 주세요.'}</p></div>}{holdConfirmationTimedOut && <div className="hold-retry-message" role="alert"><strong>예약 결과 확인이 지연되고 있어요</strong><p>중복 예약 없이 현재 상태를 다시 확인할 수 있어요.</p></div>}<div className="dialog-actions"><button type="button" className="dialog-secondary" disabled={actionKey !== null} onClick={() => void closeDialog()}>돌아가기</button><button type="button" className={dialog.kind.startsWith('cancel') ? 'dialog-danger' : 'dialog-primary'} disabled={actionKey !== null || (dialog.kind === 'hold' && holdSecondsRemaining === 0 && !holdConfirmationTimedOut) || (dialog.kind === 'reschedule' && !rescheduleTarget)} onClick={() => void confirmDialog()}>{actionKey ? '처리 중…' : dialog.kind.startsWith('cancel') ? '취소하기' : dialog.kind === 'reschedule' ? '변경 확정' : holdConfirmationTimedOut ? '예약 상태 다시 확인' : dialog.kind === 'hold' || dialog.kind === 'reserve' ? '예약 확정' : '알림 신청'}</button></div></AccessibleDialog>}
    </div>
  )
}

export default App
