import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import CustomerLogin from './CustomerLogin'
import { api } from './api'

afterEach(() => {
  cleanup()
  sessionStorage.clear()
  vi.restoreAllMocks()
})

describe('customer login', () => {
  it('opens the customer screen after successful authentication', async () => {
    const browserUser = userEvent.setup()
    const onAuthenticated = vi.fn()
    const session = { userId: 1, name: 'User 1', username: 'user1', role: 'USER' as const }
    vi.spyOn(api, 'loginUser').mockResolvedValue(session)
    render(<CustomerLogin onAuthenticated={onAuthenticated} onAdmin={vi.fn()} />)

    await browserUser.type(screen.getByLabelText('비밀번호'), 'waitflow-user')
    await browserUser.click(screen.getByRole('button', { name: '로그인' }))

    await waitFor(() => expect(api.loginUser).toHaveBeenCalledWith('user1', 'waitflow-user'))
    expect(onAuthenticated).toHaveBeenCalledWith(session)
  })
})
