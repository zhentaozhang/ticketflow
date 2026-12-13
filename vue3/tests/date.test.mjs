import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { createTsLoader } from './viteLoader.mjs'

describe('date utils', () => {
  let loader
  let mod

  before(async () => {
    loader = await createTsLoader()
    mod = await loader.load('/src/utils/date.ts')
  })

  after(async () => {
    await loader?.close()
  })

  it('formats yyyy-MM-dd from backend datetime strings and Date objects', () => {
    assert.equal(mod.getCurrentDate('2026-12-20 19:30:00'), '2026-12-20')
    assert.equal(mod.getCurrentDate(new Date(2026, 0, 5, 9, 5)), '2026-01-05')
    assert.equal(mod.getCurrentDate(''), '')
    assert.equal(mod.getCurrentDate(undefined), '')
  })

  it('formats date with explicit or derived weekday', () => {
    assert.equal(
      mod.formatDateWithWeekday('2026-12-20 19:30:00', '星期日'),
      '2026.12.20  星期日 19:30',
    )
    // 2026-12-20 is Sunday -> derived weekday should be 星期日
    assert.equal(
      mod.formatDateWithWeekday('2026-12-20 19:30:00'),
      '2026.12.20  星期日 19:30',
    )
    assert.equal(mod.formatDateWithWeekday('invalid-date'), '')
  })
})
