import assert from 'node:assert/strict'
import test from 'node:test'
import { exampleRoutes } from '../src/exampleRoutes.js'

test('the landing page has distinct sample routes with positive capacity', () => {
  assert.ok(exampleRoutes.length > 0)
  const routeKeys = new Set()
  for (const { origin, destination, volume, weight } of exampleRoutes) {
    assert.ok(origin && destination && origin !== destination)
    assert.ok(Number.isFinite(volume) && volume > 0)
    assert.ok(Number.isFinite(weight) && weight > 0)
    routeKeys.add(JSON.stringify([origin, destination]))
  }
  assert.equal(routeKeys.size, exampleRoutes.length)
})
