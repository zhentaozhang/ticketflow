import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { createTsLoader } from './viteLoader.mjs'

describe('useSeatMap', () => {
  let loader
  let normalizePriceKey
  let useSeatMap

  before(async () => {
    loader = await createTsLoader()
    const mod = await loader.load('/src/views/order/useSeatMap.ts')
    normalizePriceKey = mod.normalizePriceKey
    useSeatMap = mod.useSeatMap
  })

  after(async () => {
    await loader?.close()
  })

  it('normalizes numeric and string prices to fixed 2-decimal keys', () => {
    assert.equal(normalizePriceKey(199), '199.00')
    assert.equal(normalizePriceKey('199'), '199.00')
    assert.equal(normalizePriceKey('199.00'), '199.00')
    assert.equal(normalizePriceKey(1280.5), '1280.50')
    assert.equal(normalizePriceKey(''), '')
  })

  it('sorts priceList numerically ascending and matches seat.price colors & filters', () => {
    const source = {
      priceList: ['1280.00', '380.00', '680.00'],
      seatVoMap: {
        '380.00': [
          { id: '1-1', rowCode: 1, colCode: 1, price: 380, sellStatus: 1 },
        ],
        '1280.00': [
          { id: '1-2', rowCode: 1, colCode: 2, price: 1280, sellStatus: 1 },
          { id: '1-3', rowCode: 1, colCode: 3, price: 1280, sellStatus: 3 },
        ],
      },
    }

    const map = useSeatMap(() => source, () => 2)
    assert.deepEqual(map.sortedPriceList.value, ['380.00', '680.00', '1280.00'])

    // Numeric 380 matches string "380.00"
    assert.equal(map.colorOf(380), map.colorOf('380.00'))
    assert.notEqual(map.colorOf(380), '#ccc')
    assert.notEqual(map.colorOf(380), map.colorOf(1280))

    // Filtering by string "380.00" highlights numeric price 380 and dims 1280
    map.selectedPrice.value = '380.00'
    const rowSeats = map.rows.value[0].centerSeats
    const seat380 = rowSeats.find((s) => s.id === '1-1')
    const seat1280 = rowSeats.find((s) => s.id === '1-2')
    assert.equal(seat380.visualOpacity, 1)
    assert.equal(seat1280.visualOpacity, 0.22)

    // Selection, sold guard, limit guard, and totalPrice
    assert.equal(map.toggleSeat(source.seatVoMap['1280.00'][1]), 'sold')
    assert.equal(map.toggleSeat(source.seatVoMap['380.00'][0]), 'ok')
    assert.equal(map.toggleSeat(source.seatVoMap['1280.00'][0]), 'ok')
    assert.equal(map.totalPrice.value, 1660)
    assert.equal(map.toggleSeat({ id: '2-1', rowCode: 2, colCode: 1, price: 680, sellStatus: 1 }), 'limit')
  })
})
