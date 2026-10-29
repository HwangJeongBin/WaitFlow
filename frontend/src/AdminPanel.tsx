import { useMemo, useState } from 'react'
import { ApiError, api } from './api'
import type { Slot } from './types'

type Props = {
  slots: Slot[]
  username: string
  onBack: () => void
  onLogout: () => void
  onUnauthorized: () => void
  onSlotsChange: () => Promise<void>
}

type AdminNotice = { kind: 'success' | 'error'; message: string } | null

const services = [
  { value: 'Standard Wash', label: '스탠다드 세차' },
  { value: 'Premium Wash', label: '프리미엄 세차' },
  { value: 'Interior Care', label: '실내 클리닝' },
]

const dateFormatter = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  month: 'long',
  day: 'numeric',
  weekday: 'short',
})
const timeFormatter = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

function seoulDateKey(date: Date) {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Seoul',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(date)
}

function tomorrowKey() {
  const tomorrow = new Date()
  tomorrow.setDate(tomorrow.getDate() + 1)
  return seoulDateKey(tomorrow)
}

function serviceLabel(serviceName: string) {
  return services.find((service) => service.value === serviceName)?.label ?? serviceName
}

function errorMessage(error: unknown) {
  return error instanceof ApiError
    ? error.message
    : '요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.'
}

export default function AdminPanel({ slots, username, onBack, onLogout, onUnauthorized, onSlotsChange }: Props) {
  const [serviceName, setServiceName] = useState(services[0]?.value ?? '')
  const [date, setDate] = useState(tomorrowKey)
  const [startTime, setStartTime] = useState('10:00')
  const [endTime, setEndTime] = useState('11:00')
  const [capacity, setCapacity] = useState(2)
  const [capacityDrafts, setCapacityDrafts] = useState<Record<number, number>>({})
  const [actionKey, setActionKey] = useState<string | null>(null)
  const [notice, setNotice] = useState<AdminNotice>(null)

  const upcomingSlots = useMemo(() => slots
    .filter((slot) => new Date(slot.endAt).getTime() > Date.now())
    .sort((left, right) => new Date(left.startAt).getTime() - new Date(right.startAt).getTime()), [slots])
  const openCount = upcomingSlots.filter((slot) => slot.status === 'OPEN').length
  const totalCapacity = upcomingSlots
    .filter((slot) => slot.status === 'OPEN')
    .reduce((sum, slot) => sum + slot.capacity, 0)
  const reservedCount = upcomingSlots.reduce(
    (sum, slot) => sum + (slot.capacity - slot.remainingCapacity),
    0,
  )

  async function runAction(key: string, action: () => Promise<unknown>, success: string) {
    setActionKey(key)
    setNotice(null)
    try {
      await action()
      await onSlotsChange()
      setNotice({ kind: 'success', message: success })
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        onUnauthorized()
        return
      }
      setNotice({ kind: 'error', message: errorMessage(error) })
    } finally {
      setActionKey(null)
    }
  }

  async function createSlot(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (endTime <= startTime) {
      setNotice({ kind: 'error', message: '종료 시간은 시작 시간보다 늦어야 합니다.' })
      return
    }
    await runAction('create', () => api.createAdminSlot({
      serviceName,
      startAt: `${date}T${startTime}:00+09:00`,
      endAt: `${date}T${endTime}:00+09:00`,
      capacity,
    }), '새 예약 일정을 등록했습니다.')
  }

  return (
    <main className="admin-page" id="top">
      <section className="admin-hero">
        <div><p className="eyebrow">{username} 운영자</p><h1>예약 일정을<br />관리하세요</h1><p>새로운 시간을 열고, 정원을 조정하거나 운영이 어려운 일정을 마감할 수 있어요.</p><div className="admin-hero-actions"><button type="button" className="admin-back" onClick={onBack}>← 고객 화면</button><button type="button" className="admin-logout" onClick={onLogout}>로그아웃</button></div></div>
        <div className="admin-stats" aria-label="운영 현황"><div><span>운영 중 일정</span><strong>{openCount}</strong></div><div><span>전체 정원</span><strong>{totalCapacity}</strong></div><div><span>예약 인원</span><strong>{reservedCount}</strong></div></div>
      </section>

      <div className="admin-security-note"><span aria-hidden="true">✓</span><p><strong>운영자 인증이 적용되어 있습니다.</strong> 관리 API는 인증된 ADMIN 계정만 호출할 수 있어요.</p></div>
      {notice && <div className={`notice notice--${notice.kind}`} role="status"><span aria-hidden="true">{notice.kind === 'success' ? '✓' : '!'}</span><p>{notice.message}</p><button type="button" onClick={() => setNotice(null)} aria-label="알림 닫기">×</button></div>}

      <section className="admin-grid">
        <form className="admin-create-card" onSubmit={(event) => void createSlot(event)}>
          <div className="section-title"><span>일정 등록</span><h2>새 예약 시간 열기</h2><p>고객에게 노출할 서비스와 방문 시간을 입력하세요.</p></div>
          <label>서비스<select value={serviceName} onChange={(event) => setServiceName(event.target.value)}>{services.map((service) => <option key={service.value} value={service.value}>{service.label}</option>)}</select></label>
          <label>날짜<input type="date" min={seoulDateKey(new Date())} value={date} onChange={(event) => setDate(event.target.value)} required /></label>
          <div className="admin-form-row"><label>시작 시간<input type="time" value={startTime} onChange={(event) => setStartTime(event.target.value)} required /></label><label>종료 시간<input type="time" value={endTime} onChange={(event) => setEndTime(event.target.value)} required /></label></div>
          <label>예약 정원<input type="number" min="1" max="1000" value={capacity} onChange={(event) => setCapacity(Number(event.target.value))} required /></label>
          <button className="admin-submit" type="submit" disabled={actionKey !== null}>{actionKey === 'create' ? '등록 중…' : '일정 등록하기'}</button>
        </form>

        <section className="admin-schedule-card" aria-labelledby="schedule-title">
          <div className="section-title section-title--row"><div><span>일정 관리</span><h2 id="schedule-title">예정된 예약 시간</h2></div><button className="refresh-button" type="button" disabled={actionKey !== null} onClick={() => void onSlotsChange()}>↻ 새로고침</button></div>
          <div className="admin-schedule-list">
            {upcomingSlots.length === 0 && <div className="empty-row">등록된 향후 일정이 없습니다.</div>}
            {upcomingSlots.map((slot) => {
              const draft = capacityDrafts[slot.slotId] ?? slot.capacity
              const booked = slot.capacity - slot.remainingCapacity
              const busy = actionKey !== null
              return <article className={`admin-slot ${slot.status === 'CLOSED' ? 'is-closed' : ''}`} key={slot.slotId}>
                <div className="admin-slot-main"><span className={`status-chip ${slot.status === 'OPEN' ? 'status-chip--reserved' : ''}`}>{slot.status === 'OPEN' ? '운영 중' : '마감'}</span><h3>{serviceLabel(slot.serviceName)}</h3><p>{dateFormatter.format(new Date(slot.startAt))} · {timeFormatter.format(new Date(slot.startAt))}–{timeFormatter.format(new Date(slot.endAt))}</p><small>{booked}명 예약 · {slot.remainingCapacity}자리 남음</small></div>
                <div className="admin-slot-actions"><label><span>정원</span><input type="number" min={Math.max(1, booked)} max="1000" value={draft} onChange={(event) => setCapacityDrafts((current) => ({ ...current, [slot.slotId]: Number(event.target.value) }))} /></label><button type="button" disabled={busy || draft === slot.capacity} onClick={() => void runAction(`capacity-${slot.slotId}`, () => api.updateAdminSlotCapacity(slot.slotId, draft), '예약 정원을 변경했습니다.')}>{actionKey === `capacity-${slot.slotId}` ? '저장 중…' : '정원 저장'}</button><button type="button" className={slot.status === 'OPEN' ? 'admin-close-button' : 'admin-open-button'} disabled={busy} onClick={() => void runAction(`status-${slot.slotId}`, () => api.updateAdminSlotStatus(slot.slotId, slot.status === 'OPEN' ? 'CLOSED' : 'OPEN'), slot.status === 'OPEN' ? '일정을 마감했습니다.' : '일정을 다시 열었습니다.')}>{actionKey === `status-${slot.slotId}` ? '처리 중…' : slot.status === 'OPEN' ? '일정 마감' : '다시 열기'}</button></div>
              </article>
            })}
          </div>
        </section>
      </section>
    </main>
  )
}
