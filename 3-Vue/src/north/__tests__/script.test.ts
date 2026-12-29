import { describe, expect, it } from 'vitest'
import { startNorthScript, stepNorthScript } from '../script'

describe('north preset', () => {
  it('replays the full sequence on the same local clock at different speeds', () => {
    function runPreset(dt: number) {
      const run = startNorthScript()
      for (let seconds = 0; seconds < 90 && run.stage !== '演练完成'; seconds += dt) stepNorthScript(run, dt)
      return run
    }
    const first = runPreset(0.016)
    const second = runPreset(1.9)
    expect(first.events.map(event => event.stage)).toEqual([
      '派车', '前往装料', '装料', '等待模拟司机放行', '运输 · 主路与绕行封闭',
      '岔路口等待', '绕行运输', '卸料', '空车返场', '演练完成',
    ])
    expect(first.events).toEqual(second.events)
    expect(first.mine.done).toBe(1)
    expect(first.mine.closed).toEqual(['MAIN'])
    expect(first.mine.trucks[0]).toMatchObject({ id: 'DEMO-01', phase: 'IDLE', home: 'PARK', node: 'PARK' })
    expect(first.mine.trucks[1]).toMatchObject({ phase: 'IDLE', job: 0 })
  })

  it('waits under dual closure and opens only the bypass on schedule', () => {
    const run = startNorthScript()
    for (let index = 0; index < 600 && run.stage !== '岔路口等待'; index++) stepNorthScript(run, 0.05)
    expect(run.stage).toBe('岔路口等待')
    expect(run.mine.closed).toEqual(['MAIN', 'BYPASS'])
    expect(run.mine.trucks[0]).toMatchObject({ node: 'FORK', next: null, phase: 'WAIT_ROUTE' })
    stepNorthScript(run, 2.95)
    expect(run.stage).toBe('岔路口等待')
    stepNorthScript(run, 0.05)
    expect(run.stage).toBe('绕行运输')
    stepNorthScript(run, 0.05)
    expect(run.mine.trucks[0]?.next).toBe('BYPASS')
    expect(startNorthScript().mine.closed).toEqual([])
  })
})
