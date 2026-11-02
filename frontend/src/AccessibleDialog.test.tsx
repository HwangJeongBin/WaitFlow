import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useState } from 'react'
import AccessibleDialog from './AccessibleDialog'

afterEach(() => {
  cleanup()
  document.body.style.overflow = ''
})

function DialogFixture({ busy = false }: { busy?: boolean }) {
  const [open, setOpen] = useState(false)
  return <>
    <button type="button" onClick={() => setOpen(true)}>확인 열기</button>
    {open && <AccessibleDialog labelledBy="test-dialog-title" busy={busy} onClose={() => setOpen(false)}>
      <h2 id="test-dialog-title">예약을 취소할까요?</h2>
      <div className="dialog-actions">
        <button type="button">돌아가기</button>
        <button type="button">예약 취소하기</button>
      </div>
    </AccessibleDialog>}
  </>
}

describe('accessible dialog', () => {
  it('moves focus inside, traps tab navigation and locks background scrolling', async () => {
    const browserUser = userEvent.setup()
    render(<DialogFixture />)

    await browserUser.click(screen.getByRole('button', { name: '확인 열기' }))
    const closeButton = screen.getByRole('button', { name: '닫기' })
    const backButton = screen.getByRole('button', { name: '돌아가기' })
    const confirmButton = screen.getByRole('button', { name: '예약 취소하기' })

    expect(document.activeElement).toBe(closeButton)
    expect(document.body.style.overflow).toBe('hidden')
    await browserUser.tab({ shift: true })
    expect(document.activeElement).toBe(confirmButton)
    await browserUser.tab()
    expect(document.activeElement).toBe(closeButton)
    await browserUser.tab()
    expect(document.activeElement).toBe(backButton)
  })

  it('closes with Escape and restores focus to the trigger', async () => {
    const browserUser = userEvent.setup()
    render(<DialogFixture />)
    const trigger = screen.getByRole('button', { name: '확인 열기' })

    await browserUser.click(trigger)
    await browserUser.keyboard('{Escape}')

    expect(screen.queryByRole('dialog')).toBeNull()
    expect(document.activeElement).toBe(trigger)
    expect(document.body.style.overflow).toBe('')
  })

  it('prevents every dismiss action while an operation is in progress', async () => {
    const browserUser = userEvent.setup()
    render(<DialogFixture busy />)
    await browserUser.click(screen.getByRole('button', { name: '확인 열기' }))

    const closeButton = screen.getByRole('button', { name: '닫기' }) as HTMLButtonElement
    expect(closeButton.disabled).toBe(true)
    await browserUser.keyboard('{Escape}')
    fireEvent.mouseDown(screen.getByRole('presentation'))

    expect(screen.getByRole('dialog')).toBeTruthy()
  })

  it('restores the previous body overflow value after closing', async () => {
    document.body.style.overflow = 'clip'
    const browserUser = userEvent.setup()
    render(<DialogFixture />)

    await browserUser.click(screen.getByRole('button', { name: '확인 열기' }))
    await browserUser.click(screen.getByRole('button', { name: '닫기' }))

    expect(document.body.style.overflow).toBe('clip')
  })
})
