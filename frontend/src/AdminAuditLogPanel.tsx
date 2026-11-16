import { useEffect, useState } from 'react'
import { ApiError, api } from './api'
import type { AdminAuditAction, AdminAuditLog } from './types'

type Props = {
  refreshKey: number
  onUnauthorized: () => void
}

const actionLabels: Record<AdminAuditAction, string> = {
  SLOT_CREATED: '일정 등록',
  SLOT_CAPACITY_UPDATED: '정원 변경',
  SLOT_STATUS_UPDATED: '운영 상태 변경',
  RESERVATION_CANCELED: '예약 취소',
  WAITLIST_CANCELED: '대기 취소',
}

const timestampFormatter = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  month: 'short',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

export default function AdminAuditLogPanel({ refreshKey, onUnauthorized }: Props) {
  const [logs, setLogs] = useState<AdminAuditLog[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let active = true
    setLoading(true)
    setError(null)
    api.getAdminAuditLogs()
      .then((items) => {
        if (active) setLogs(items)
      })
      .catch((cause: unknown) => {
        if (!active) return
        if (cause instanceof ApiError && cause.status === 401) {
          onUnauthorized()
          return
        }
        setError('운영 변경 이력을 불러오지 못했습니다.')
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => { active = false }
  }, [onUnauthorized, refreshKey])

  return (
    <section className="admin-audit-card" aria-labelledby="admin-audit-title">
      <div className="section-title">
        <span>감사 로그</span>
        <h2 id="admin-audit-title">최근 운영 변경</h2>
        <p>성공한 관리자 변경을 최근 순서로 최대 50건까지 보여드려요.</p>
      </div>
      {loading && <div className="loading-copy">변경 이력을 불러오는 중…</div>}
      {!loading && error && <div className="notice notice--error" role="alert"><span aria-hidden="true">!</span><p>{error}</p></div>}
      {!loading && !error && logs.length === 0 && <div className="empty-row">아직 기록된 운영 변경이 없습니다.</div>}
      {!loading && !error && logs.length > 0 && <div className="admin-audit-list">
        {logs.map((log) => <article className="admin-audit-item" key={log.auditLogId}>
          <span className="admin-audit-action">{actionLabels[log.action]}</span>
          <div><strong>{log.description}</strong><p>{log.actorUsername} · {log.targetType} #{log.targetId}</p></div>
          <time dateTime={log.createdAt}>{timestampFormatter.format(new Date(log.createdAt))}</time>
        </article>)}
      </div>}
    </section>
  )
}
