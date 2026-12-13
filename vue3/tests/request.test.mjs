import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { createTsLoader } from './viteLoader.mjs'

describe('isSessionInvalidCode', () => {
  let loader
  let isSessionInvalidCode

  before(async () => {
    loader = await createTsLoader()
    const mod = await loader.load('/src/utils/sessionError.ts')
    isSessionInvalidCode = mod.isSessionInvalidCode
  })

  after(async () => {
    await loader?.close()
  })

  it('matches real session-invalid codes (number and string)', () => {
    assert.equal(isSessionInvalidCode(100402), true)
    assert.equal(isSessionInvalidCode('100402'), true)
    assert.equal(isSessionInvalidCode(120401), true)
    assert.equal(isSessionInvalidCode('120401'), true)
    assert.equal(isSessionInvalidCode(120402), true)
    assert.equal(isSessionInvalidCode('120402'), true)
  })

  it('matches known session-invalid reasons', () => {
    assert.equal(isSessionInvalidCode(999999, 'gateway.session.absent'), true)
    assert.equal(isSessionInvalidCode(undefined, 'common.identity.token_expired'), true)
    assert.equal(isSessionInvalidCode(null, 'common.identity.required'), true)
  })

  it('rejects non-session auth/business errors and HTTP 4xx codes', () => {
    for (const code of [
      0,
      '0',
      200,
      400,
      401,
      403,
      404,
      429,
      499,
      100401,
      200401,
      200402,
      200403,
      200404,
      200405,
      '',
      null,
      undefined,
      'abc',
    ]) {
      assert.equal(isSessionInvalidCode(code), false, `expected ${String(code)} to be false`)
    }
  })
})
