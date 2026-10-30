import { useCallback, useEffect, useState } from 'react'
import { ApiError, api } from './api'
import type { AdminAnalytics } from './types'

type Props = {
  onUnauthorized: () => void
  refreshKey: number
}

function percentage(value: number) {
  return Number.isInteger(value) ? value.toFixed(0) : value.toFixed(1)
}

export default function AdminAnalyticsPanel({ onUnauthorized, refreshKey }: Props) {
  const [analytics, setAnalytics] = useState<AdminAnalytics | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState(false)

  const loadAnalytics = useCallback(async () => {
    setLoading(true)
    setError(false)
    try {
      setAnalytics(await api.getAdminAnalytics())
    } catch (requestError) {
      if (requestError instanceof ApiError && requestError.status === 401) {
        onUnauthorized()
        return
      }
      setError(true)
    } finally {
      setLoading(false)
    }
  }, [onUnauthorized])

  useEffect(() => {
    void loadAnalytics()
  }, [loadAnalytics, refreshKey])

  if (loading && !analytics) {
    return <section className="admin-analytics admin-analytics--loading" aria-busy="true">운영 지표를 불러오는 중…</section>
  }

  if (error && !analytics) {
    return <section className="admin-analytics admin-analytics--error"><p>운영 지표를 불러오지 못했습니다.</p><button type="button" onClick={() => void loadAnalytics()}>다시 시도</button></section>
  }

  if (!analytics) return null

  return <section className="admin-analytics" aria-label="운영 분석 요약" aria-busy={loading}>
    <div className="admin-analytics-heading"><div><span>운영 분석</span><strong>핵심 지표</strong></div><button type="button" disabled={loading} aria-label="운영 지표 새로고침" onClick={() => void loadAnalytics()}>↻</button></div>
    {error && <p className="admin-analytics-warning" role="status">최신 지표를 갱신하지 못해 이전 값을 표시합니다.</p>}
    <div className="admin-analytics-grid">
      <article><span>예약 가동률</span><strong>{percentage(analytics.occupancyRate)}<small>%</small></strong><p>{analytics.reservedSeats}명 / 운영 정원 {analytics.totalCapacity}명</p><div className="analytics-progress" aria-hidden="true"><i style={{ width: `${analytics.occupancyRate}%` }} /></div></article>
      <article><span>예정 예약</span><strong>{analytics.activeReservations}<small>건</small></strong><p>운영 중 일정 {analytics.openSlots}개</p></article>
      <article><span>활성 대기</span><strong>{analytics.activeWaitlists}<small>건</small></strong><p>지금 예약 가능 {analytics.notifiedWaitlists}건</p></article>
      <article><span>대기 전환율</span><strong>{percentage(analytics.waitlistConversionRate)}<small>%</small></strong><p>{analytics.convertedWaitlists}건 전환 / 처리 완료 {analytics.resolvedWaitlists}건</p></article>
    </div>
    <p className="admin-analytics-caption">대기 전환율은 예약 전환 또는 취소로 처리 완료된 신청을 기준으로 계산합니다.</p>
  </section>
}
