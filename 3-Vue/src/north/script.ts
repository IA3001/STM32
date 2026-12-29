import { rehearsal, release, tick } from './dispatch'

const STEP_SECONDS = 0.05
const DRIVER_WAIT_TICKS = 20
const BLOCKED_WAIT_TICKS = 60

const stages = [
  '派车', '前往装料', '装料', '等待模拟司机放行', '运输 · 主路与绕行封闭',
  '岔路口等待', '绕行运输', '卸料', '空车返场', '演练完成',
] as const
type Stage = typeof stages[number]

export function startNorthScript() {
  const mine = rehearsal()
  mine.pending = 1
  return {
    mine,
    ticks: 0,
    enteredAt: 0,
    remainder: 0,
    stage: '派车' as Stage,
    truckId: mine.trucks[0]!.id,
    events: [{ stage: '派车' as Stage, at: 0 }],
  }
}

type NorthScript = ReturnType<typeof startNorthScript>

function enter(run: NorthScript, stage: Stage) {
  run.stage = stage
  run.enteredAt = run.ticks
  run.events.push({ stage, at: run.ticks * STEP_SECONDS })
}

function advance(run: NorthScript) {
  run.ticks++
  tick(run.mine, STEP_SECONDS)
  const truck = run.mine.trucks[0]!
  const stageTicks = run.ticks - run.enteredAt
  switch (run.stage) {
    case '派车':
      if (truck.phase === 'TO_LOAD') enter(run, '前往装料')
      break
    case '前往装料':
      if (truck.phase === 'LOADING') enter(run, '装料')
      break
    case '装料':
      if (truck.phase === 'WAIT_DRIVER') enter(run, '等待模拟司机放行')
      break
    case '等待模拟司机放行':
      if (stageTicks >= DRIVER_WAIT_TICKS) {
        truck.clear = true
        release(truck)
        run.mine.closed = ['MAIN', 'BYPASS']
        enter(run, '运输 · 主路与绕行封闭')
      }
      break
    case '运输 · 主路与绕行封闭':
      if (truck.phase === 'WAIT_ROUTE') enter(run, '岔路口等待')
      break
    case '岔路口等待':
      if (stageTicks >= BLOCKED_WAIT_TICKS) {
        run.mine.closed = ['MAIN']
        enter(run, '绕行运输')
      }
      break
    case '绕行运输':
      if (truck.phase === 'DUMPING') enter(run, '卸料')
      break
    case '卸料':
      if (truck.phase === 'RETURN') enter(run, '空车返场')
      break
    case '空车返场':
      if (truck.phase === 'IDLE' && truck.node === truck.home) enter(run, '演练完成')
      break
  }
}

export function stepNorthScript(run: NorthScript, seconds: number) {
  run.remainder += seconds
  while (run.remainder + 1e-8 >= STEP_SECONDS && run.stage !== '演练完成') {
    run.remainder -= STEP_SECONDS
    advance(run)
  }
  return run.ticks * STEP_SECONDS
}
