import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminLogin from './AdminLogin'
import { api } from './api'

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
})
