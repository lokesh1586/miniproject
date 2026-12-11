import assert from 'node:assert/strict'
import test from 'node:test'
import { calculateQuote, listingRequest, listingStatuses, prepareListing, searchListings } from '../src/providerListings.js'
import { request, setAccessToken, requestBooking, changeBooking, listBookings, uploadEvidence, evidenceBlob } from '../src/providerListings.js'

test('attaches the session only to authenticated requests and clears it on sign out', async t => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 204 }))
  t.after(() => setAccessToken(undefined))
  setAccessToken('test-token')
  await request('/api/auth/me')
  await request('/api/auth/login', { method: 'POST', body: {}, authenticated: false })
  await request('/api/auth/logout', { method: 'POST' })
  setAccessToken(undefined)
  await request('/api/auth/me')
  const sent = fetch.mock.calls.map(call => call.arguments[1].headers.Authorization)
  assert.deepEqual(sent, ['Bearer test-token', undefined, 'Bearer test-token', undefined])
})

test('shows verification statuses with readable labels', () => {
  assert.deepEqual(['DRAFT','PENDING_VERIFICATION','VERIFIED','ACTIVE','CLOSED'].map(s => listingStatuses[s]),
    ['Draft','Pending verification','Verified','Active','Closed'])
})

test('normalizes route and currency while preserving decimal inputs', () => {
  const values = { originPort: ' Chennai ', destinationPort: ' Singapore ', currency: 'usd', availableCbm: '8.500', containerId: 'bicu1234565', imoNumber: '9074729' }
  assert.deepEqual(prepareListing(values), {
    originPort: 'Chennai', destinationPort: 'Singapore', currency: 'USD', availableCbm: '8.500', containerId: 'BICU1234565', imoNumber: '9074729',
  })
  assert.throws(() => prepareListing({ ...values, destinationPort: 'CHENNAI' }), /must differ/)
  assert.throws(() => prepareListing({ ...values, containerId: 'BICU1234566' }), /check digit/)
  assert.throws(() => prepareListing({ ...values, imoNumber: '9074728' }), /IMO/)
  assert.throws(() => prepareListing({ ...values, currency: 'US' }), /currency code/)
})

test('sends update JSON and handles deletion and API validation errors', async t => {
  const listing = { status: 'UNAVAILABLE' }
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json({ id: 'abc', ...listing }))
  assert.deepEqual(await listingRequest({ id: 'abc', method: 'PUT', listing }), { id: 'abc', ...listing })
  assert.equal(fetch.mock.calls[0].arguments[0], '/api/provider/listings/abc')
  assert.equal(fetch.mock.calls[0].arguments[1].method, 'PUT')
  assert.deepEqual(JSON.parse(fetch.mock.calls[0].arguments[1].body), listing)

  fetch.mock.mockImplementationOnce(async () => new Response(null, { status: 204 }))
  assert.equal(await listingRequest({ id: 'abc', method: 'DELETE' }), undefined)

  fetch.mock.mockImplementationOnce(async () => Response.json({ detail: 'Invalid currency.' }, { status: 400 }))
  await assert.rejects(listingRequest({ method: 'POST', listing }), /Invalid currency/)
})

test('sends the Finder route, departure, category and dimensions and returns matching listings', async t => {
  const cargo = {
    originPort: 'India', destinationPort: 'Singapore', departureDate: '2030-01-03', cargoCategory: 'Furniture',
    lengthCm: '100', widthCm: '50', heightCm: '50', quantity: '6', grossWeightKg: '1800',
  }
  const result = { cargoCbm: 1.5, matches: [] }
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json(result))

  assert.deepEqual(await searchListings(cargo), result)
  const [url, options] = fetch.mock.calls[0].arguments
  assert.equal(url, '/api/provider/listings/search')
  assert.equal(options.method, 'POST')
  assert.deepEqual(JSON.parse(options.body), cargo)
})

test('requests a quote for the chosen listing and preserves decimal money strings', async t => {
  const cargo = { quantity: '6', grossWeightKg: '1800' }
  const quote = { currency: 'USD', freight: '100.00', total: '117.70' }
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json(quote))

  assert.deepEqual(await calculateQuote('listing-id', cargo), quote)
  const [url, options] = fetch.mock.calls[0].arguments
  assert.equal(url, '/api/provider/listings/listing-id/quote')
  assert.equal(options.method, 'POST')
  assert.deepEqual(JSON.parse(options.body), cargo)
})

test('submits cargo references and revision through the existing booking routes', async t => {
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json({}))
  const documents = { invoice: 'invoice-id', declared: true }
  await requestBooking('container', 'quote', documents)
  await changeBooking('booking', 'documents', { revision: 3, documents })
  const [[createUrl, create], [editUrl, edit]] = fetch.mock.calls.map(call => call.arguments)
  assert.equal(createUrl, '/api/provider/listings/container/bookings')
  assert.deepEqual(JSON.parse(create.body), { quoteId: 'quote', documents })
  assert.equal(editUrl, '/api/provider/listings/bookings/booking/documents')
  assert.deepEqual(JSON.parse(edit.body), { revision: 3, documents })
})

test('uploads multipart evidence and requests previews with the session', async t => {
  setAccessToken('fixture')
  t.after(() => setAccessToken(undefined))
  const fetch = t.mock.method(globalThis, 'fetch', async () => Response.json({ id: 'image' }))
  const file = new File(['photo'], 'photo.jpg', {type: 'image/jpeg'})
  assert.equal(await uploadEvidence('CARGO_PHOTO', file), 'image')
  const upload = fetch.mock.calls[0].arguments[1]
  assert.equal(upload.headers.Authorization, 'Bearer fixture')
  assert.equal(upload.body.get('kind'), 'CARGO_PHOTO')
  assert.equal(upload.body.get('file').name, 'photo.jpg')
  fetch.mock.mockImplementationOnce(async () => new Response(file))
  assert.equal((await evidenceBlob('image')).type, 'image/jpeg')
  assert.equal(fetch.mock.calls[1].arguments[1].headers.Authorization, 'Bearer fixture')
})

test('presents legacy requests and loaded handovers in their current workflow stage', async t => {
  t.mock.method(globalThis, 'fetch', async () => Response.json([
    {status:'REQUESTED'}, {status:'REQUESTED', cargoReview:{documents:{}}}, {status:'CONFIRMED', handovers:[{}]},
  ]))
  assert.deepEqual((await listBookings()).map(b => b.status), ['DOCUMENTATION_PENDING', 'REQUESTED', 'LOADED'])
})
