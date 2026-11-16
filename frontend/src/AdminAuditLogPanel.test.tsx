import { cleanup, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AdminAuditLogPanel from './AdminAuditLogPanel'
import { ApiError, api } from './api'

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('admin audit log panel', () => {
  it('shows recent successful operator changes', async () => {
    vi.spyOn(api, 'getAdminAuditLogs').mockResolvedValue([{
      auditLogId: 1,
      actorUsername: 'admin',
      action: 'SLOT_CAPACITY_UPDATED',
      targetType: 'SLOT',
      targetId: 201,
      description: '정원 4 → 6',
      createdAt: '2099-03-10T01:30:00Z',
    }])

    render(<AdminAuditLogPanel refreshKey={0} onUnauthorized={vi.fn()} />)

    expect(await screen.findByText('정원 변경')).toBeTruthy()
    expect(screen.getByText('정원 4 → 6')).toBeTruthy()
    expect(screen.getByText('admin · SLOT #201')).toBeTruthy()
  })

  it('hands expired admin authentication to the parent', async () => {
    const onUnauthorized = vi.fn()
    vi.spyOn(api, 'getAdminAuditLogs').mockRejectedValue(new ApiError(401, {
      code: 'ADMIN_AUTHENTICATION_REQUIRED',
      message: '운영자 로그인이 필요합니다.',
    }))

    render(<AdminAuditLogPanel refreshKey={0} onUnauthorized={onUnauthorized} />)

    await waitFor(() => expect(onUnauthorized).toHaveBeenCalledOnce())
  })
})
