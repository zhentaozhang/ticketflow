import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { createTsLoader } from './viteLoader.mjs'

describe('orderStatus', () => {
  let loader
  let mod

  before(async () => {
    loader = await createTsLoader()
    mod = await loader.load('/src/utils/orderStatus.ts')
  })

  after(async () => {
    await loader?.close()
  })

  it('maps all 5 OrderStatus codes to labels and tag types', () => {
    assert.equal(mod.getOrderStatus(1), '未支付')
    assert.equal(mod.getOrderStatus(2), '已取消')
    assert.equal(mod.getOrderStatus(3), '已支付')
    assert.equal(mod.getOrderStatus(4), '已退单')
    assert.equal(mod.getOrderStatus(5), '退款中')
    assert.equal(mod.getOrderStatus(99), '未知')

    assert.equal(mod.getOrderStatusTagType(1), 'warning')
    assert.equal(mod.getOrderStatusTagType(2), 'info')
    assert.equal(mod.getOrderStatusTagType(3), 'success')
    assert.equal(mod.getOrderStatusTagType(4), 'info')
    assert.equal(mod.getOrderStatusTagType(5), 'warning')
  })

  it('evaluates payable, paid, and cancellable guards accurately', () => {
    assert.equal(mod.isPayableStatus(1), true)
    assert.equal(mod.isPayableStatus(3), false)
    assert.equal(mod.isPaidStatus(3), true)
    assert.equal(mod.isPaidStatus(4), false)
    assert.equal(mod.canCancelStatus(1), true)
    assert.equal(mod.canCancelStatus(2), false)
  })
})
