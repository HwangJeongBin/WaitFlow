import { useEffect, useMemo, useState } from 'react'
import { ApiError, api } from './api'
import type { AdminWaitlist } from './types'

type Props = {
  onUnauthorized: () => void
  onChange?: () => void
}

const ACTIVE_STATUSES = new Set(['WAITING', 'NOTIFIED'])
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

function statusLabel(status: AdminWaitlist['status']) {
  if (status === 'WAITING') return '알림 대기'
  if (status === 'NOTIFIED') return '예약 가능 알림'
  if (status === 'RESERVED') return '예약 전환'
  return '취소됨'
}

function scheduleLabel(waitlist: AdminWaitlist) {
  const startAt = waitlist.matchedStartAt ?? waitlist.availableFrom
  const endAt = waitlist.matchedEndAt ?? waitlist.availableUntil
  if (!startAt || !endAt) return '일정 정보 없음'
  if (waitlist.type === 'CONDITION' && !waitlist.matchedStartAt) {
    return `${dateFormatter.format(new Date(startAt))} 희망 범위`
  }
  return `${dateFormatter.format(new Date(startAt))} · ${timeFormatter.format(new Date(startAt))}–${timeFormatter.format(new Date(endAt))}`
}

export default function AdminWaitlistPanel({ onUnauthorized, onChange }: Props) {
  const [waitlists, setWaitlists] = useState<AdminWaitlist[]>([])
  const [loading, setLoading] = useState(true)
  const [filter, setFilter] = useState<'ACTIVE' | 'HISTORY'>('ACTIVE')
  const [query, setQuery] = useState('')
  const [cancelCandidate, setCancelCandidate] = useState<AdminWaitlist | null>(null)
  const [actionId, setActionId] = useState<number | null>(null)
  const [notice, setNotice] = useState<{ kind: 'success' | 'error'; message: string } | null>(null)

  const filteredWaitlists = useMemo(() => {
    const normalizedQuery = query.trim().toLocaleLowerCase()
    return waitlists.filter((waitlist) => {
      const active = ACTIVE_STATUSES.has(waitlist.status)
      const matchesStatus = filter === 'ACTIVE' ? active : !active
      const matchesQuery = !normalizedQuery || [
        waitlist.userName,
        waitlist.serviceName ?? '',
        String(waitlist.waitlistId),
      ].some((value) => value.toLocaleLowerCase().includes(normalizedQuery))
      return matchesStatus && matchesQuery
    })
  }, [filter, query, waitlists])

  async function loadWaitlists() {
    setLoading(true)
    try {
      setWaitlists(await api.getAdminWaitlists())
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        onUnauthorized()
        return
      }
      setNotice({ kind: 'error', message: '대기 현황을 불러오지 못했습니다.' })
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    void loadWaitlists()
    // Authentication callbacks are stable for the lifetime of this mounted panel.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function cancelWaitlist() {
    if (!cancelCandidate) return
    setActionId(cancelCandidate.waitlistId)
    setNotice(null)
    try {
      await api.cancelAdminWaitlist(cancelCandidate.waitlistId)
      await loadWaitlists()
      onChange?.()
      setNotice({ kind: 'success', message: `${cancelCandidate.userName}님의 대기 신청을 취소했습니다.` })
      setCancelCandidate(null)
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        onUnauthorized()
        return
      }
      setNotice({ kind: 'error', message: error instanceof ApiError ? error.message : '대기 신청을 취소하지 못했습니다.' })
    } finally {
      setActionId(null)
    }
  }

  return <section className="admin-reservations-card" aria-labelledby="admin-waitlists-title">
    <div className="section-title section-title--row"><div><span>대기 관리</span><h2 id="admin-waitlists-title">빈자리 알림 현황</h2><p>최근 100건의 슬롯·조건 대기를 확인하고 활성 신청을 관리하세요.</p></div><button className="refresh-button" type="button" disabled={loading || actionId !== null} onClick={() => void loadWaitlists()}>↻ 새로고침</button></div>
    {notice && <div className={`notice notice--${notice.kind}`} role="status"><span aria-hidden="true">{notice.kind === 'success' ? '✓' : '!'}</span><p>{notice.message}</p><button type="button" onClick={() => setNotice(null)} aria-label="알림 닫기">×</button></div>}
    <div className="admin-reservation-tools">
      <div className="admin-reservation-tabs" role="tablist" aria-label="대기 상태"><button type="button" role="tab" aria-selected={filter === 'ACTIVE'} className={filter === 'ACTIVE' ? 'is-selected' : ''} onClick={() => setFilter('ACTIVE')}>활성 대기 <span>{waitlists.filter((item) => ACTIVE_STATUSES.has(item.status)).length}</span></button><button type="button" role="tab" aria-selected={filter === 'HISTORY'} className={filter === 'HISTORY' ? 'is-selected' : ''} onClick={() => setFilter('HISTORY')}>처리 내역 <span>{waitlists.filter((item) => !ACTIVE_STATUSES.has(item.status)).length}</span></button></div>
      <label className="admin-reservation-search"><span className="sr-only">대기 검색</span><input type="search" placeholder="고객명, 서비스, 대기번호 검색" value={query} onChange={(event) => setQuery(event.target.value)} /></label>
    </div>
    <div className="admin-reservation-list" aria-busy={loading}>
      {loading && <div className="loading-copy">대기 현황을 불러오는 중…</div>}
      {!loading && filteredWaitlists.length === 0 && <div className="empty-row">조건에 맞는 대기 신청이 없습니다.</div>}
      {!loading && filteredWaitlists.map((waitlist) => <article className="admin-reservation-item admin-waitlist-item" key={waitlist.waitlistId}>
        <div className="admin-waitlist-icon" aria-hidden="true">{waitlist.type === 'SLOT' ? 'S' : 'C'}</div>
        <div className="admin-reservation-customer"><span className={`status-chip status-chip--${waitlist.status.toLowerCase()}`}>{statusLabel(waitlist.status)}</span><h3>{waitlist.userName}</h3><p>대기번호 #{waitlist.waitlistId} · {waitlist.type === 'SLOT' ? '지정 시간' : '조건 대기'}</p></div>
        <div className="admin-reservation-time"><strong>{waitlist.serviceName ?? '서비스 미지정'}</strong><span>{scheduleLabel(waitlist)}</span></div>
        {ACTIVE_STATUSES.has(waitlist.status) ? <button className="admin-reservation-cancel" type="button" disabled={actionId !== null} onClick={() => setCancelCandidate(waitlist)}>대기 취소</button> : <span className="admin-reservation-canceled-at">{statusLabel(waitlist.status)}</span>}
      </article>)}
    </div>

    {cancelCandidate && <div className="dialog-backdrop" role="presentation"><section className="dialog" role="dialog" aria-modal="true" aria-labelledby="admin-waitlist-cancel-title"><button className="dialog-close" type="button" aria-label="닫기" disabled={actionId !== null} onClick={() => setCancelCandidate(null)}>×</button><span className="dialog-icon dialog-icon--danger" aria-hidden="true">!</span><h2 id="admin-waitlist-cancel-title">이 대기 신청을 취소할까요?</h2><p>{cancelCandidate.userName}님의 {cancelCandidate.serviceName ?? '빈자리 알림'} 신청입니다. 취소 후에는 빈자리가 생겨도 알림을 받을 수 없어요.</p><div className="dialog-actions"><button type="button" className="dialog-secondary" disabled={actionId !== null} onClick={() => setCancelCandidate(null)}>돌아가기</button><button type="button" className="dialog-danger" disabled={actionId !== null} onClick={() => void cancelWaitlist()}>{actionId !== null ? '취소 중…' : '대기 취소하기'}</button></div></section></div>}
  </section>
}
