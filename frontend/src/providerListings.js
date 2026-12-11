const baseUrl = '/api/provider/listings'

let accessToken

export function setAccessToken(token) {
  accessToken = token
}

export async function request(path, { method = 'GET', body, signal, authenticated = true, download = false } = {}) {
  const token = authenticated ? accessToken : undefined
  const headers = {}
  if (token) headers.Authorization = 'Bearer ' + token
  const multipart = body instanceof FormData
  if (body && !multipart) headers['Content-Type'] = 'application/json'
  const response = await fetch(path, {
    method,
    signal,
    headers,
    ...(body && { body: multipart ? body : JSON.stringify(body) }),
  })

  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    const error = new Error(problem?.detail || 'Request failed (HTTP ' + response.status + ').')
    error.status = response.status
    throw error
  }

  if (download) return response.blob()
  if (response.status !== 204) return response.json()
}

export function listingRequest({ id, method, listing, signal } = {}) {
  return request(id ? baseUrl + '/' + encodeURIComponent(id) : baseUrl, { method, body: listing, signal })
}

export function searchListings(cargo) {
  return request(baseUrl + '/search', { method: 'POST', body: cargo })
}

export function calculateQuote(id, cargo) {
  return request(baseUrl + '/' + encodeURIComponent(id) + '/quote', { method: 'POST', body: cargo })
}

export function requestBooking(listingId, quoteId, documents) {
  return request(baseUrl + '/' + encodeURIComponent(listingId) + '/bookings', { method: 'POST', body: { quoteId, documents } })
}

export async function listBookings(signal) {
  const bookings = await request(baseUrl + '/bookings', { signal })
  return bookings.map(booking => {
    if (booking.status === 'REQUESTED' && !booking.cargoReview?.documents) return { ...booking, status: 'DOCUMENTATION_PENDING' }
    if (booking.status === 'CONFIRMED' && booking.handovers?.length) return { ...booking, status: 'LOADED' }
    return booking
  })
}

export function changeBooking(id, action, body) {
  return request(baseUrl + '/bookings/' + encodeURIComponent(id) + '/' + action, { method: 'POST', body })
}

export const estimateLabel = 'Estimated — subject to provider confirmation.'

export async function uploadEvidence(kind, file) {
  if (!file.size || file.size > 5 * 1024 * 1024) throw new Error('Choose a file between 1 byte and 5 MB.')
  const body = new FormData()
  body.set('file', file)
  body.set('kind', kind)
  return (await request(baseUrl + '/evidence', { method: 'POST', body })).id
}

export function evidenceBlob(id, signal) {
  return request(baseUrl + '/evidence/' + encodeURIComponent(id), { download: true, signal })
}

export async function downloadEvidence(id) {
  const file = await evidenceBlob(id)
  const url = URL.createObjectURL(file)
  const link = document.createElement('a')
  link.href = url
  const extension = { 'application/pdf': 'pdf', 'image/jpeg': 'jpg', 'image/png': 'png', 'video/mp4': 'mp4' }[file.type]
  link.download = 'evidence-' + id + '.' + extension
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export const listingStatuses = {
  DRAFT: 'Draft', PENDING_VERIFICATION: 'Pending verification', VERIFIED: 'Verified',
  ACTIVE: 'Active', CLOSED: 'Closed', AVAILABLE: 'Legacy · requires verification', UNAVAILABLE: 'Legacy · requires verification',
}

export function prepareListing(values) {
  const originPort = values.originPort.trim()
  const destinationPort = values.destinationPort.trim()
  const currency = values.currency.trim().toUpperCase()

  if (!originPort || !destinationPort) throw new Error('Both ports are required.')
  if (originPort.toLowerCase() === destinationPort.toLowerCase()) {
    throw new Error('Origin and destination ports must differ.')
  }
  if (!/^[A-Z]{3}$/.test(currency)) throw new Error('Enter a three-letter currency code.')

  const imoNumber = values.imoNumber?.trim()
  if (!/^[1-9][0-9]{6}$/.test(imoNumber) || [...imoNumber.slice(0, 6)]
    .reduce((sum, digit, i) => sum + Number(digit) * (7 - i), 0) % 10 !== Number(imoNumber[6]))
    throw new Error('Check the seven-digit IMO number against the vessel documents.')

  const containerId = values.containerId?.trim().toUpperCase()
  if (!/^[A-Z]{3}[UJZ][0-9]{7}$/.test(containerId)) throw new Error('Enter an ISO 6346 container ID.')
  const sum = [...containerId.slice(0, 10)].reduce((total, ch, index) => {
    const offset = ch.charCodeAt(0) - 65 + 10
    const value = index < 4 ? offset + Math.floor((offset - 1) / 10) : Number(ch)
    return total + value * 2 ** index
  }, 0)
  if (sum % 11 % 10 !== Number(containerId[10])) throw new Error('Check the ISO 6346 container check digit.')
  return { ...values, originPort, destinationPort, currency, containerId, imoNumber }
}

export const bookingLabels = {
  DOCUMENTATION_PENDING: 'Documentation Pending', REQUESTED: 'Under Provider Review',
  CORRECTION_REQUIRED: 'Correction Required', CARGO_APPROVED: 'Cargo Approved',
  CONFIRMED: 'Booking Confirmed', LOADING_AUTHORIZED: 'Loading Authorized', LOADED: 'Loaded',
  REJECTED: 'Rejected', CANCELLED: 'Cancelled',
}
export const pendingBooking = status => ['DOCUMENTATION_PENDING', 'REQUESTED', 'CORRECTION_REQUIRED', 'CARGO_APPROVED'].includes(status)
