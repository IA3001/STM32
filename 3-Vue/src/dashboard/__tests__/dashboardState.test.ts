import { describe, expect, it } from 'vitest'
import { emptyModuleLog, reduceEvents, reduceModuleLog } from '../dashboardState'

describe('dashboard log state', () => {
  it('preserves stdout/stderr order and completion status', () => {
    const state = reduceEvents([
      { service: 'stm32', at: 1, type: 'start', action: 'build' },
      { service: 'stm32', at: 2, type: 'line', stream: 'stdout', text: 'configure' },
      { service: 'stm32', at: 3, type: 'line', stream: 'stderr', text: 'warning' },
      { service: 'stm32', at: 4, type: 'end', exitCode: 0, status: 'stopped' },
    ])
    expect(state.entries.map(entry => [entry.stream, entry.text])).toEqual([['stdout', 'configure'], ['stderr', 'warning']])
    expect(state.status).toBe('success')
    expect(state.exitCode).toBe(0)
  })

  it('releases failed action state and clears logs', () => {
    const running = reduceModuleLog(emptyModuleLog(), { service: 'can', at: 1, type: 'start', action: 'start' })
    const failed = reduceModuleLog(running, { service: 'can', at: 2, type: 'end', exitCode: 1, status: 'failed' })
    expect(failed.running).toBe(false)
    expect(failed.status).toBe('failed')
    expect(reduceModuleLog(failed, { service: 'can', at: 3, type: 'clear' })).toEqual(emptyModuleLog())
  })
})
