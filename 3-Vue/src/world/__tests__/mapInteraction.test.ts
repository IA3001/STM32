import { describe, expect, it } from 'vitest'
import { tapGesture } from '../mapInteraction'

function pointer(x: number, overrides: Partial<PointerEvent> = {}) {
  return { pointerId: 1, isPrimary: true, button: 0, clientX: x, clientY: 10, ...overrides } as PointerEvent
}

describe('map selection alongside orbit controls', () => {
  it('accepts a primary tap with slight movement only once', () => {
    const gesture = tapGesture()
    gesture.down(pointer(10))
    expect(gesture.up(pointer(13))).toBe(true)
    expect(gesture.up(pointer(13))).toBe(false)
  })

  it('rejects a drag even if the pointer returns to the same vehicle', () => {
    const gesture = tapGesture()
    gesture.down(pointer(10))
    gesture.move(pointer(40))
    expect(gesture.up(pointer(10))).toBe(false)
    gesture.down(pointer(10))
    expect(gesture.up(pointer(40))).toBe(false)
  })

  it('ignores right pan, multi-touch zoom and cancelled taps', () => {
    const gesture = tapGesture()
    gesture.down(pointer(10, { button: 2 }))
    expect(gesture.up(pointer(10))).toBe(false)
    gesture.down(pointer(10))
    gesture.down(pointer(10, { pointerId: 2, isPrimary: false }))
    expect(gesture.up(pointer(10))).toBe(false)
    gesture.down(pointer(10))
    gesture.cancel()
    expect(gesture.up(pointer(10))).toBe(false)
  })
})
