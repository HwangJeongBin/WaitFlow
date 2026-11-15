import { useState } from 'react'
import { ApiError, api } from './api'
import type { UserSession } from './types'

type Props = {
  onAuthenticated: (session: UserSession) => void
  onAdmin: () => void
}

export default function CustomerLogin({ onAuthenticated, onAdmin }: Props) {
  const [username, setUsername] = useState('user1')
  const [password, setPassword] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState('')

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setSubmitting(true)
    setError('')
    try {
      onAuthenticated(await api.loginUser(username.trim(), password))
    } catch (requestError) {
      setError(requestError instanceof ApiError && requestError.status === 401
        ? '아이디 또는 비밀번호를 확인해 주세요.'
        : '로그인할 수 없습니다. 서버 연결 상태를 확인해 주세요.')
    } finally {
      setSubmitting(false)
    }
  }

  return <main className="admin-login-page customer-login-page" id="top">
    <section className="admin-login-card" aria-labelledby="customer-login-title">
      <div className="admin-login-symbol" aria-hidden="true">W</div>
      <p className="eyebrow">WaitFlow 예약</p>
      <h1 id="customer-login-title">고객 로그인</h1>
      <p>내 예약과 대기 내역을 안전하게 관리하려면 로그인해 주세요.</p>
      {error && <div className="admin-login-error" role="alert">{error}</div>}
      <form onSubmit={(event) => void submit(event)}>
        <label>아이디<input autoComplete="username" value={username} onChange={(event) => setUsername(event.target.value)} required /></label>
        <label>비밀번호<input type="password" autoComplete="current-password" value={password} onChange={(event) => setPassword(event.target.value)} required /></label>
        <button className="admin-submit" type="submit" disabled={submitting}>{submitting ? '확인 중…' : '로그인'}</button>
      </form>
      <button className="admin-login-back" type="button" onClick={onAdmin}>운영자 로그인</button>
      <small>로컬 데모 기본 계정은 README에서 확인할 수 있어요.</small>
    </section>
  </main>
}
