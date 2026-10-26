import { useCallback, useEffect, useMemo, useState } from 'react'
import { ApiError, api } from './api'
import type { Reservation, Slot, User, Waitlist } from './types'

type Notice = { kind: 'success' | 'error'; message: string } | null

const ACTIVE_WAITLIST_STATUSES = new Set(['WAITING', 'NOTIFIED'])

const dateFormatter = new Intl.DateTimeFormat('ko-KR', {
  month: 'long',
  day: 'numeric',
  weekday: 'short',
})

const timeFormatter = new Intl.DateTimeFormat('ko-KR', {
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

function formatDate(value: string) {
  return dateFormatter.format(new Date(value))
}

function formatTimeRange(startAt: string, endAt: string) {
  return `${timeFormatter.format(new Date(startAt))} – ${timeFormatter.format(new Date(endAt))}`
}

function getErrorMessage(error: unknown) {
  if (error instanceof ApiError) return error.message
  if (error instanceof TypeError) {
    return '서버에 연결할 수 없습니다. 백엔드가 실행 중인지 확인해 주세요.'
  }
  return '예상하지 못한 오류가 발생했습니다.'
}

function App() {
  const [users, setUsers] = useState<User[]>([])
  const [slots, setSlots] = useState<Slot[]>([])
  const [reservations, setReservations] = useState<Reservation[]>([])
  const [waitlists, setWaitlists] = useState<Waitlist[]>([])
  const [selectedUserId, setSelectedUserId] = useState<number | null>(null)
  const [initialLoading, setInitialLoading] = useState(true)
  const [activityLoading, setActivityLoading] = useState(false)
  const [actionKey, setActionKey] = useState<string | null>(null)
  const [notice, setNotice] = useState<Notice>(null)

  const loadActivity = useCallback(async (userId: number) => {
    setActivityLoading(true)
    try {
      const [nextReservations, nextWaitlists] = await Promise.all([
        api.getReservations(userId),
        api.getWaitlists(userId),
      ])
      setReservations(nextReservations)
      setWaitlists(nextWaitlists)
    } finally {
      setActivityLoading(false)
    }
  }, [])

  const refreshAll = useCallback(async (userId: number) => {
    const [nextSlots] = await Promise.all([api.getSlots(), loadActivity(userId)])
    setSlots(nextSlots)
  }, [loadActivity])

  useEffect(() => {
    let active = true
    async function initialize() {
      try {
        const [nextUsers, nextSlots] = await Promise.all([api.getUsers(), api.getSlots()])
        if (!active) return
        setUsers(nextUsers)
        setSlots(nextSlots)
        const storedUserId = Number(localStorage.getItem('waitflow.userId'))
        const initialUser = nextUsers.find((user) => user.userId === storedUserId)
          ?? nextUsers[0]
        setSelectedUserId(initialUser?.userId ?? null)
      } catch (error) {
        if (active) setNotice({ kind: 'error', message: getErrorMessage(error) })
      } finally {
        if (active) setInitialLoading(false)
      }
    }
    void initialize()
    return () => { active = false }
  }, [])

  useEffect(() => {
    if (selectedUserId === null) return
    localStorage.setItem('waitflow.userId', String(selectedUserId))
    setNotice(null)
    void loadActivity(selectedUserId).catch((error: unknown) => {
      setNotice({ kind: 'error', message: getErrorMessage(error) })
    })
  }, [loadActivity, selectedUserId])

  const activeReservations = useMemo(
    () => reservations.filter((reservation) => reservation.status === 'RESERVED'),
    [reservations],
  )

  const activeWaitlists = useMemo(
    () => waitlists.filter((waitlist) => ACTIVE_WAITLIST_STATUSES.has(waitlist.status)),
    [waitlists],
  )

  const selectedUser = users.find((user) => user.userId === selectedUserId)

  async function runAction(key: string, task: () => Promise<unknown>, success: string) {
    if (selectedUserId === null) return
    setActionKey(key)
    setNotice(null)
    try {
      await task()
      await refreshAll(selectedUserId)
      setNotice({ kind: 'success', message: success })
    } catch (error) {
      setNotice({ kind: 'error', message: getErrorMessage(error) })
    } finally {
      setActionKey(null)
    }
  }

  function reservationFor(slotId: number) {
    return activeReservations.find((reservation) => reservation.slotId === slotId)
  }

  function waitlistFor(slotId: number) {
    return activeWaitlists.find(
      (waitlist) => waitlist.slotId === slotId || waitlist.matchedSlotId === slotId,
    )
  }

  function handleSlotAction(slot: Slot) {
    if (selectedUserId === null) return
    const waitlist = waitlistFor(slot.slotId)
    if (waitlist?.status === 'NOTIFIED') {
      void runAction(
        `slot-${slot.slotId}`,
        () => api.createReservation(slot.slotId, selectedUserId, waitlist.waitlistId),
        '알림받은 자리를 예약했습니다.',
      )
      return
    }
    if (slot.available) {
      void runAction(
        `slot-${slot.slotId}`,
        () => api.createReservation(slot.slotId, selectedUserId),
        '예약이 완료되었습니다.',
      )
      return
    }
    void runAction(
      `slot-${slot.slotId}`,
      () => api.joinWaitlist(slot.slotId, selectedUserId),
      '대기 목록에 등록되었습니다.',
    )
  }

  return (
    <div className="app-shell">
      <header className="topbar">
        <a className="brand" href="#top" aria-label="WaitFlow 홈">
          <span className="brand-mark" aria-hidden="true">
            <span />
            <span />
            <span />
          </span>
          <span>WaitFlow</span>
        </a>
        <div className="user-picker">
          <label htmlFor="demo-user">데모 사용자</label>
          <select
            id="demo-user"
            value={selectedUserId ?? ''}
            onChange={(event) => setSelectedUserId(Number(event.target.value))}
            disabled={users.length === 0}
          >
            {users.map((user) => (
              <option key={user.userId} value={user.userId}>{user.name}</option>
            ))}
          </select>
        </div>
      </header>

      <main id="top">
        <section className="hero" aria-labelledby="hero-title">
          <div className="hero-copy">
            <p className="eyebrow">WAITFLOW</p>
            <h1 id="hero-title">원하는 예약,<br />놓치지 않도록.</h1>
            <p className="hero-description">
              가능한 시간은 바로 예약하고, 만석이면 간편하게 대기하세요.
              빈자리가 생기는 순간 WaitFlow가 다음 순서를 이어드려요.
            </p>
            <a className="primary-link" href="#slots">예약 시간 보기 <span>↓</span></a>
          </div>
          <div className="queue-visual" aria-label="예약과 대기 흐름을 표현한 그래픽">
            <div className="queue-card queue-card--done">
              <span className="queue-number">01</span>
              <div><strong>예약이 완료됐어요</strong><small>Premium Wash · 오후 7:00</small></div>
              <span className="queue-state">완료</span>
            </div>
            <div className="queue-card queue-card--active">
              <span className="queue-number">02</span>
              <div><strong>빈자리를 기다리고 있어요</strong><small>현재 첫 번째 순서예요</small></div>
              <span className="pulse" aria-hidden="true" />
            </div>
            <div className="queue-card queue-card--next">
              <span className="queue-number">03</span>
              <div><strong>자리 알림을 보내드려요</strong><small>취소 자리가 생기는 순간</small></div>
              <span className="queue-arrow">→</span>
            </div>
          </div>
        </section>

        {notice && (
          <div className={`notice notice--${notice.kind}`} role="status">
            <span aria-hidden="true">{notice.kind === 'success' ? '✓' : '!'}</span>
            <p>{notice.message}</p>
            <button type="button" onClick={() => setNotice(null)} aria-label="알림 닫기">×</button>
          </div>
        )}

        <section className="overview" aria-label="현재 이용 현황">
          <div>
            <span>예약 가능한 시간</span>
            <strong>{slots.filter((slot) => slot.available).length}</strong>
          </div>
          <div>
            <span>내 예약</span>
            <strong>{activeReservations.length}</strong>
          </div>
          <div>
            <span>내 대기</span>
            <strong>{activeWaitlists.length}</strong>
          </div>
          <button
            className="refresh-button"
            type="button"
            disabled={selectedUserId === null || activityLoading}
            onClick={() => {
              if (selectedUserId !== null) {
                void refreshAll(selectedUserId).catch((error: unknown) => {
                  setNotice({ kind: 'error', message: getErrorMessage(error) })
                })
              }
            }}
          >
            <span aria-hidden="true">↻</span> 새로고침
          </button>
        </section>

        <section className="content-section" id="slots" aria-labelledby="slots-title">
          <div className="section-heading">
            <div>
              <p className="section-kicker">AVAILABLE SCHEDULE</p>
              <h2 id="slots-title">예약 시간</h2>
            </div>
            <p>{selectedUser?.name ?? '사용자'}님의 예약 가능 상태입니다.</p>
          </div>

          <div className="slot-grid" aria-busy={initialLoading}>
            {initialLoading && [0, 1, 2].map((item) => (
              <div className="slot-card skeleton" key={item} aria-hidden="true" />
            ))}
            {!initialLoading && slots.length === 0 && (
              <div className="empty-state">등록된 예약 시간이 없습니다.</div>
            )}
            {slots.map((slot) => {
              const reservation = reservationFor(slot.slotId)
              const waitlist = waitlistFor(slot.slotId)
              const isWorking = actionKey === `slot-${slot.slotId}`
              const buttonLabel = reservation
                ? '예약 완료'
                : waitlist?.status === 'NOTIFIED'
                  ? '알림 자리 예약하기'
                  : waitlist?.status === 'WAITING'
                    ? '대기 중'
                    : slot.available
                      ? '지금 예약하기'
                      : '빈자리 대기하기'

              return (
                <article className={`slot-card ${slot.available ? '' : 'slot-card--full'}`} key={slot.slotId}>
                  <div className="slot-card__topline">
                    <span className={`availability ${slot.available ? 'availability--open' : 'availability--full'}`}>
                      {slot.available ? '예약 가능' : '현재 만석'}
                    </span>
                    <span className="slot-id">#{String(slot.slotId).padStart(2, '0')}</span>
                  </div>
                  <h3>{slot.serviceName}</h3>
                  <div className="slot-time">
                    <strong>{formatDate(slot.startAt)}</strong>
                    <span>{formatTimeRange(slot.startAt, slot.endAt)}</span>
                  </div>
                  <div className="capacity-row">
                    <div className="capacity-track" aria-hidden="true">
                      <span style={{ width: `${(slot.remainingCapacity / slot.capacity) * 100}%` }} />
                    </div>
                    <span>{slot.remainingCapacity} / {slot.capacity} 자리</span>
                  </div>
                  <button
                    className="slot-action"
                    type="button"
                    disabled={Boolean(reservation || waitlist?.status === 'WAITING' || isWorking)}
                    onClick={() => handleSlotAction(slot)}
                  >
                    {isWorking ? '처리 중…' : buttonLabel}
                  </button>
                </article>
              )
            })}
          </div>
        </section>

        <section className="content-section activity-section" aria-labelledby="activity-title">
          <div className="section-heading">
            <div>
              <p className="section-kicker">MY ACTIVITY</p>
              <h2 id="activity-title">나의 예약과 대기</h2>
            </div>
            <p>최근 신청 내역과 현재 상태를 한곳에서 확인하세요.</p>
          </div>

          <div className="activity-grid" aria-busy={activityLoading}>
            <div className="activity-panel">
              <div className="panel-title">
                <h3>예약 내역</h3>
                <span>{reservations.length}</span>
              </div>
              <div className="activity-list">
                {activityLoading && <p className="loading-copy">예약 내역을 불러오는 중…</p>}
                {!activityLoading && reservations.length === 0 && (
                  <p className="empty-copy">아직 예약 내역이 없습니다.</p>
                )}
                {!activityLoading && reservations.map((reservation) => (
                  <article className="activity-item" key={reservation.reservationId}>
                    <div className="activity-date">
                      <strong>{new Date(reservation.startAt).getDate()}</strong>
                      <span>{new Intl.DateTimeFormat('ko-KR', { month: 'short' }).format(new Date(reservation.startAt))}</span>
                    </div>
                    <div className="activity-detail">
                      <strong>{reservation.serviceName}</strong>
                      <span>{formatTimeRange(reservation.startAt, reservation.endAt)}</span>
                    </div>
                    <span className={`status-chip status-chip--${reservation.status.toLowerCase()}`}>
                      {reservation.status === 'RESERVED' ? '예약됨' : '취소됨'}
                    </span>
                    {reservation.status === 'RESERVED' && (
                      <button
                        className="text-button"
                        type="button"
                        disabled={actionKey === `reservation-${reservation.reservationId}`}
                        onClick={() => void runAction(
                          `reservation-${reservation.reservationId}`,
                          () => api.cancelReservation(reservation.reservationId),
                          '예약을 취소했습니다. 다음 대기자에게 빈자리 알림이 전달됩니다.',
                        )}
                      >
                        취소
                      </button>
                    )}
                  </article>
                ))}
              </div>
            </div>

            <div className="activity-panel">
              <div className="panel-title">
                <h3>대기 내역</h3>
                <span>{waitlists.length}</span>
              </div>
              <div className="activity-list">
                {activityLoading && <p className="loading-copy">대기 내역을 불러오는 중…</p>}
                {!activityLoading && waitlists.length === 0 && (
                  <p className="empty-copy">아직 대기 내역이 없습니다.</p>
                )}
                {!activityLoading && waitlists.map((waitlist) => {
                  const slot = slots.find((item) => item.slotId === (waitlist.matchedSlotId ?? waitlist.slotId))
                  const cancelable = ACTIVE_WAITLIST_STATUSES.has(waitlist.status)
                  return (
                    <article className="activity-item" key={waitlist.waitlistId}>
                      <div className="wait-symbol" aria-hidden="true">⌛</div>
                      <div className="activity-detail">
                        <strong>{slot?.serviceName ?? waitlist.serviceName ?? '조건 대기'}</strong>
                        <span>{slot ? formatTimeRange(slot.startAt, slot.endAt) : '조건에 맞는 시간을 찾는 중'}</span>
                      </div>
                      <span className={`status-chip status-chip--${waitlist.status.toLowerCase()}`}>
                        {{ WAITING: '대기 중', NOTIFIED: '자리 알림', RESERVED: '예약됨', CANCELED: '취소됨' }[waitlist.status]}
                      </span>
                      {cancelable && (
                        <button
                          className="text-button"
                          type="button"
                          disabled={actionKey === `waitlist-${waitlist.waitlistId}`}
                          onClick={() => void runAction(
                            `waitlist-${waitlist.waitlistId}`,
                            () => api.cancelWaitlist(waitlist.waitlistId),
                            '대기 등록을 취소했습니다.',
                          )}
                        >
                          취소
                        </button>
                      )}
                    </article>
                  )
                })}
              </div>
            </div>
          </div>
        </section>
      </main>

      <footer>
        <div className="brand brand--footer">
          <span className="brand-mark" aria-hidden="true"><span /><span /><span /></span>
          <span>WaitFlow</span>
        </div>
        <p>빈자리를 놓치지 않는 예약 대기 서비스</p>
        <a href="http://localhost:8080/swagger-ui.html" target="_blank" rel="noreferrer">API 문서 ↗</a>
      </footer>
    </div>
  )
}

export default App
