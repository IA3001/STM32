import { afterEach, expect, it, vi } from 'vitest'
import { runAction } from '../dashboardApi'

afterEach(() => vi.unstubAllGlobals())

it('sends the real STM32 flash action through the dashboard API', async () => {
  const fetch = vi.fn(async () => new Response(JSON.stringify({
    service: 'stm32',
    action: 'flash',
    exit_code: 0,
  })))
  vi.stubGlobal('fetch', fetch)

  await expect(runAction('stm32', 'flash')).resolves.toMatchObject({
    service: 'stm32',
    action: 'flash',
    exit_code: 0,
  })
  expect(fetch).toHaveBeenCalledWith('/api/dashboard/actions', {
    cache: 'no-store',
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ service: 'stm32', action: 'flash' }),
  })
})
