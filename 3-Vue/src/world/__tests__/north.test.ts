import { expect, it } from 'vitest'
import { route, rehearsal, tick, release } from '../../north/dispatch'

it('路口按通行时间改道，两路关闭则停等', () => {
  expect(route('FORK','UNLOAD',[])).toMatchObject({seconds:14, path:['FORK','MAIN','UNLOAD']})
  expect(route('FORK','UNLOAD',['MAIN'])).toMatchObject({seconds:22, path:['FORK','BYPASS','UNLOAD']})
  expect(route('FORK','UNLOAD',['MAIN','BYPASS'])).toBeNull()
})

it('优先最早到达的车，司机复核前保留装料位，通过岔路后才释放卸料任务', () => {
  const s = rehearsal()
  s.pending = 2
  const [a,b] = s.trucks
  tick(s, 16)
  expect(a.phase).toBe('WAIT_DRIVER')
  expect(b.phase).toBe('IDLE')
  release(a)
  expect(a.phase).toBe('WAIT_DRIVER')
  a.clear = true
  release(a)
  s.closed = ['MAIN','BYPASS']
  tick(s, 12)
  expect(a.phase).toBe('WAIT_ROUTE')
  expect(b.phase).toBe('TO_LOAD')
  s.closed = ['MAIN']
  tick(s, 26)
  expect(a.phase).toBe('RETURN')
  expect(b.phase).toBe('WAIT_DRIVER')
  tick(s, 16)
  expect(a.phase).toBe('IDLE')
  expect(s.done).toBe(1)
})
