import { useState } from 'react'
import { ApiError, api } from './api'
import type { UserSession } from './types'

type Props = {
  notice?: string
  onAuthenticated: (session: UserSession) => void
  onAdmin: () => void
}

function loginErrorMessage(error: unknown) {
  if (error instanceof ApiError && error.status === 429) return error.message
  return error instanceof ApiError && error.status === 401
    ? '아이디 또는 비밀번호를 확인해 주세요.'
    : '로그인할 수 없습니다. 서버 연결 상태를 확인해 주세요.'
}

function signupErrorMessage(error: unknown) {
  if (error instanceof ApiError && error.status === 409) return '사용할 수 없는 아이디입니다. 다른 아이디를 입력해 주세요.'
  if (error instanceof ApiError && error.status === 400) return '입력한 내용을 확인해 주세요.'
  return '가입할 수 없습니다. 서버 연결 상태를 확인해 주세요.'
}

export default function CustomerLogin({ notice, onAuthenticated, onAdmin }: Props) {
  const [signingUp, setSigningUp] = useState(false)
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [name, setName] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState('')

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setSubmitting(true)
    setError('')
    try {
      if (signingUp) {
        try {
          await api.signup(username.trim(), password, name.trim())
        } catch (requestError) {
          setError(signupErrorMessage(requestError))
          return
        }
        setSigningUp(false)
      }
      onAuthenticated(await api.loginUser(username.trim(), password))
    } catch (requestError) {
      setError(loginErrorMessage(requestError))
    } finally {
      setSubmitting(false)
    }
  }

  function switchMode() {
    setSigningUp((current) => !current)
    setPassword('')
    setError('')
  }

  return <main className="admin-login-page customer-login-page" id="top">
    <section className="admin-login-card" aria-labelledby="customer-login-title">
      <div className="admin-login-symbol" aria-hidden="true">W</div>
      <p className="eyebrow">WaitFlow 예약</p>
      <h1 id="customer-login-title">{signingUp ? '고객 회원가입' : '고객 로그인'}</h1>
      <p>{signingUp ? '예약에 사용할 계정을 만들어 주세요.' : '내 예약과 대기 내역을 안전하게 관리하려면 로그인해 주세요.'}</p>
      {notice && !error && <div className="admin-login-error" role="status">{notice}</div>}
      {error && <div className="admin-login-error" role="alert">{error}</div>}
      <form onSubmit={(event) => void submit(event)}>
        <label>아이디<input autoComplete="username" autoCapitalize="none" value={username} onChange={(event) => setUsername(event.target.value)} required {...(signingUp ? { minLength: 4, maxLength: 30, pattern: '[A-Za-z0-9][A-Za-z0-9_\\-]*', title: '영문, 숫자, _, - 로 4~30자' } : {})} /></label>
        {signingUp && <label>이름<input autoComplete="name" value={name} onChange={(event) => setName(event.target.value)} maxLength={100} required /></label>}
        <label>비밀번호<input type="password" autoComplete={signingUp ? 'new-password' : 'current-password'} value={password} onChange={(event) => setPassword(event.target.value)} minLength={signingUp ? 8 : undefined} required /></label>
        <button className="admin-submit" type="submit" disabled={submitting}>{submitting ? '확인 중…' : signingUp ? '가입하고 로그인' : '로그인'}</button>
      </form>
      <button className="admin-login-back" type="button" disabled={submitting} onClick={switchMode}>{signingUp ? '로그인으로 돌아가기' : '회원가입'}</button>
      <button className="admin-login-back" type="button" onClick={onAdmin}>운영자 로그인</button>
      {signingUp && <small>아이디는 영문, 숫자, _, - 로 4~30자, 비밀번호는 8자 이상이에요.</small>}
    </section>
  </main>
}
