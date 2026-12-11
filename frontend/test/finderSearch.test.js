import assert from 'node:assert/strict'
import test from 'node:test'
import { earliestDeparture } from '../src/finderSearch.js'

test('the earliest departure advances at midnight in Asia/Calcutta across a year boundary', () => {
  assert.equal(earliestDeparture(new Date('2029-12-31T18:29:59.999Z')), '2030-01-02')
  assert.equal(earliestDeparture(new Date('2029-12-31T18:30:00.000Z')), '2030-01-03')
})

test('the two-day lead time counts leap day', () => {
  assert.equal(earliestDeparture(new Date('2028-02-27T00:00:00Z')), '2028-02-29')
})
