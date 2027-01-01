import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import CustomerLogin from './CustomerLogin'
import { ApiError, api } from './api'

const session = { userId: 1, name: 'User 1', username: 'user1', role: 'USER' as const }

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('customer login', () => {
  it('opens the customer screen after successful authentication', async () => {
    const browserUser = userEvent.setup()
    const onAuthenticated = vi.fn()
    vi.spyOn(api, 'loginUser').mockResolvedValue(session)
    render(<CustomerLogin onAuthenticated={onAuthenticated} onAdmin={vi.fn()} />)

    await browserUser.type(screen.getByLabelText('아이디'), 'user1')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    await waitFor(() => expect(api.loginUser).toHaveBeenCalledWith('user1', 'test-password'))
    expect(onAuthenticated).toHaveBeenCalledWith(session)
  })

  it('shows one message for any rejected credentials', async () => {
    const browserUser = userEvent.setup()
    const onAuthenticated = vi.fn()
    vi.spyOn(api, 'loginUser').mockRejectedValue(new ApiError(401, { code: 'LOGIN_FAILED', message: '아이디 또는 비밀번호가 올바르지 않습니다.' }))
    render(<CustomerLogin onAuthenticated={onAuthenticated} onAdmin={vi.fn()} />)

    await browserUser.type(screen.getByLabelText('아이디'), 'nobody')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    expect((await screen.findByRole('alert')).textContent).toBe('아이디 또는 비밀번호를 확인해 주세요.')
    expect(onAuthenticated).not.toHaveBeenCalled()
  })

  it('tells the user to wait when sign-in is limited', async () => {
    const browserUser = userEvent.setup()
    vi.spyOn(api, 'loginUser').mockRejectedValue(new ApiError(429, { code: 'TOO_MANY_LOGIN_ATTEMPTS', message: '로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.' }))
    render(<CustomerLogin onAuthenticated={vi.fn()} onAdmin={vi.fn()} />)

    await browserUser.type(screen.getByLabelText('아이디'), 'user1')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    expect((await screen.findByRole('alert')).textContent).toBe('로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.')
  })

  it('signs up and then signs in with the new account', async () => {
    const browserUser = userEvent.setup()
    const onAuthenticated = vi.fn()
    const signup = vi.spyOn(api, 'signup').mockResolvedValue(undefined)
    const login = vi.spyOn(api, 'loginUser').mockResolvedValue({ ...session, username: 'new-user' })
    render(<CustomerLogin onAuthenticated={onAuthenticated} onAdmin={vi.fn()} />)

    await browserUser.click(screen.getByRole('button', { name: '회원가입' }))
    await browserUser.type(screen.getByLabelText('아이디'), 'new-user')
    await browserUser.type(screen.getByLabelText('이름'), '새 사용자')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    await waitFor(() => expect(onAuthenticated).toHaveBeenCalledOnce())
    expect(signup).toHaveBeenCalledWith('new-user', 'test-password', '새 사용자')
    expect(login).toHaveBeenCalledWith('new-user', 'test-password')
  })

  it('stays on the signup form when the id is unavailable', async () => {
    const browserUser = userEvent.setup()
    const login = vi.spyOn(api, 'loginUser')
    vi.spyOn(api, 'signup').mockRejectedValue(new ApiError(409, { code: 'LOGIN_ID_UNAVAILABLE', message: '사용할 수 없는 아이디입니다.' }))
    render(<CustomerLogin onAuthenticated={vi.fn()} onAdmin={vi.fn()} />)

    await browserUser.click(screen.getByRole('button', { name: '회원가입' }))
    await browserUser.type(screen.getByLabelText('아이디'), 'taken')
    await browserUser.type(screen.getByLabelText('이름'), '새 사용자')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'test-password')
    await browserUser.click(screen.getByRole('button', { name: '가입하고 로그인' }))

    expect((await screen.findByRole('alert')).textContent).toContain('사용할 수 없는 아이디')
    expect(login).not.toHaveBeenCalled()
  })
})
