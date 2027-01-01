import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminLogin from './AdminLogin'
import { ApiError, api } from './api'

afterEach(() => {
  cleanup()
  sessionStorage.clear()
  vi.restoreAllMocks()
})

describe('admin login', () => {
  it('opens the operator screen after successful authentication', async () => {
    const browserUser = userEvent.setup()
    const onAuthenticated = vi.fn()
    vi.spyOn(api, 'loginAdmin').mockResolvedValue({ username: 'operator', role: 'ADMIN' })
    render(<AdminLogin onAuthenticated={onAuthenticated} onBack={vi.fn()} />)

    await browserUser.clear(screen.getByLabelText('아이디'))
    await browserUser.type(screen.getByLabelText('아이디'), 'operator')
    await browserUser.type(screen.getByLabelText('비밀번호'), 'secret')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    await waitFor(() => expect(api.loginAdmin).toHaveBeenCalledWith('operator', 'secret'))
    expect(onAuthenticated).toHaveBeenCalledWith({ username: 'operator', role: 'ADMIN' })
  })

  it('tells the operator to wait when sign-in is limited', async () => {
    const browserUser = userEvent.setup()
    vi.spyOn(api, 'loginAdmin').mockRejectedValue(new ApiError(429, { code: 'TOO_MANY_LOGIN_ATTEMPTS', message: '로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.' }))
    render(<AdminLogin onAuthenticated={vi.fn()} onBack={vi.fn()} />)

    await browserUser.type(screen.getByLabelText('비밀번호'), 'wrong')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    expect((await screen.findByRole('alert')).textContent).toBe('로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.')
  })
})
