import { useState } from 'react'
import { uploadEvidence, downloadEvidence, bookingLabels, pendingBooking } from './providerListings'
import { Icon } from './Interface'
import { requiresAdminReview } from './finderSearch'

import { Checklist, cargoItems, DocumentList, DocumentationForm } from './CargoDocumentation'

function CargoVerification({ booking, provider, admin, busy, onAction }) {
  const { id, cargo, status, cargoReview: review } = booking
  const docs = review?.documents
  const revision = review?.revision || 0
  const [reason, setReason] = useState('')
  const [extra, setExtra] = useState(false)
  const act = (action, body = {}) => onAction(id, action, { revision, ...body })
  const reviewing = status === 'REQUESTED' && !!docs
  const ready = review?.inspection && review.checks?.length === Object.keys(cargoItems).length && ['CLEAR','CLEARED'].includes(review.safety)
  function recordInspection(event) {
    event.preventDefault()
    const data = Object.fromEntries(new FormData(event.currentTarget))
    act('inspection', { ...data, inspectedAt: new Date(data.inspectedAt).toISOString() })
  }
  return <div className="cargo-review">
    {provider && review?.finderEmail && <p>{review.finderEmail}</p>}
    {docs && <><p>{docs.description}</p><p>HS {docs.hsCode}{docs.stockCode && ' · Stock ' + docs.stockCode}</p>
      <DocumentList docs={docs}/></>}
    {review?.reason && <p className="review-reason">{review.reason}</p>}
    {review?.safety === 'REQUIRED' && <p className="status-tag">Admin safety review required</p>}
    {!provider && pendingBooking(status) && <details open={!docs || status === 'CORRECTION_REQUIRED'}>
      <summary>{docs ? 'Revise documentation' : 'Complete documentation'}</summary>
      <DocumentationForm cargo={cargo} existing={docs} additionalRequired={review?.additionalRequired}
        disabled={busy} onSubmit={documents => act('documents', { documents })}/></details>}
    {provider && docs && <Checklist items={cargoItems} checks={review.checks} disabled={busy || !reviewing || admin}
      inspectionRequired={!review.inspection} onChange={(item, complete) => act('check', { item, complete })}/>}
    {review?.inspection && <p>Inspection clearance {review.inspection.clearanceReference} · {review.inspection.authority} · {review.inspection.inspector} · {new Date(review.inspection.inspectedAt).toLocaleString()}</p>}
    {provider && !admin && (reviewing || status === 'CONFIRMED') && <details><summary>Record physical inspection and clearance</summary>
      <form className="cargo-form" onSubmit={recordInspection}><fieldset disabled={busy}>
        <label>Authorized inspector<input name="inspector" maxLength={120} required/></label>
        <label>Authorizing organization<input name="authority" maxLength={160} required/></label>
        <label>Clearance reference<input name="clearanceReference" maxLength={160} required/></label>
        <label>Inspection completed at (local time)<input type="datetime-local" name="inspectedAt" required/></label>
        <button className="button secondary">Record clearance</button></fieldset></form></details>}
    {provider && docs && pendingBooking(status) && <div>
      <label>Decision reason<textarea maxLength={500} value={reason} onChange={e => setReason(e.target.value)}/></label>
      <label className="check-row"><input type="checkbox" checked={extra} onChange={e => setExtra(e.target.checked)}/>Require shipment-specific documents with correction</label>
      <div className="provider-actions">
        {!admin && reviewing && <button className="button primary" disabled={busy || !ready} onClick={() => act('approve')}>Approve cargo</button>}
        <button className="button secondary" disabled={busy || !reason.trim()} onClick={() => act('correct', { reason, additionalRequired: extra })}>Request corrections</button>
        <button className="button secondary" disabled={busy || !reason.trim()} onClick={() => act('reject', { reason })}>Reject cargo</button>
        {review.safety !== 'REQUIRED' && <button className="button secondary" disabled={busy || !reason.trim()} onClick={() => act('flag', { reason })}>Flag for Admin</button>}
        {admin && review.safety === 'REQUIRED' && <><button className="button primary" disabled={busy || !reason.trim()} onClick={() => act('clear', { reason })}>Clear restriction</button>
          <button className="button secondary" disabled={busy || !reason.trim()} onClick={() => act('deny', { reason })}>Deny clearance</button></>}
      </div></div>}
    {provider && status === 'CARGO_APPROVED' && <button className="button primary" disabled={busy || !admin && requiresAdminReview(cargo.cargoCategory)} onClick={() => act('confirm')}>Confirm booking</button>}
    {provider && status === 'CONFIRMED' && <button className="button primary" disabled={busy || !review?.inspection || booking.adminReview} onClick={() => act('authorize')}>Authorize loading</button>}
  </div>
}

function LoadingRecord({ id, handovers = [], adminReview, provider, editable, busy, onAction }) {
  const [error, setError] = useState('')
  const [uploading, setUploading] = useState(false)
  async function submit(event) {
    event.preventDefault()
    const form = event.currentTarget
    const data = new FormData(form)
    setError('')
    setUploading(true)
    try {
      const photoRefs = []
      const photos = data.getAll('photos').filter(file => file.size)
      if (photos.length > 10) throw new Error('Choose up to ten photos for one handover.')
      for (const file of photos)
        photoRefs.push(await uploadEvidence('PHOTO', file))
      const saved = await onAction(id, 'handovers', { sealNumber: data.get('seal'), status: data.get('status'), photoRefs })
      if (saved) form.elements.photos.value = ''
    } catch (failure) {
      setError(failure.message)
    } finally {
      setUploading(false)
    }
  }
  return <details><summary>Loading and seal handovers {adminReview && <span className="status-tag" data-status="REJECTED">Admin review required</span>}</summary>
    {(handovers || []).map((entry, i) => <div key={i}><strong>{entry.status}</strong> · Seal {entry.sealNumber} · {new Date(entry.timestamp).toLocaleString()}
      {entry.photoRefs.map((photo, j) => <button className="button secondary" key={j} type="button"
        onClick={() => downloadEvidence(photo).catch(e => setError(e.message))}>Download photo {j + 1}</button>)}</div>)}
    {provider && editable && <form onSubmit={submit}><fieldset disabled={busy || uploading}>
      <label>Seal number<input name="seal" maxLength={80} defaultValue={handovers?.at(-1)?.sealNumber} required/></label>
      <label>Seal status<select name="status">{['SEALED','BROKEN','MISMATCH'].map(v => <option key={v}>{v}</option>)}</select></label>
      <label>Loading photos<input type="file" name="photos" multiple required={!handovers?.length} accept="image/jpeg,image/png"/></label>
      <button className="button primary">{uploading ? 'Uploading…' : 'Record handover'}</button>
    </fieldset></form>}
    {error && <p role="alert">{error}</p>}
  </details>
}

export default function BookingList({ requestsOnly, bookings, provider = false, admin = false, loading, loadError, actionError, notice, busy, onAction, onRefresh }) {
  return <>
    <div className="provider-heading">
      {!requestsOnly && <h2 id={provider ? 'booking-requests-title' : 'booking-history-title'}>{provider ? 'Booking requests' : 'Your booking history'}</h2>}
      <button className="button secondary" disabled={loading || busy} onClick={onRefresh}>Refresh bookings</button>
    </div>
    {loading && <p className="loading-state" role="status">Loading bookings…</p>}
    {loadError && <p className="provider-error" role="alert">{loadError}</p>}
    {actionError && <p className="provider-error" role="alert">{actionError}</p>}
    {notice && <p className="success-state" role="status">{notice}</p>}
    {!loading && !loadError && !bookings.length && <p className="empty-state">{provider || requestsOnly
      ? 'No booking requests yet.' : 'No bookings yet. Your requests will appear here.'}</p>}
    <div className="provider-grid">
      {bookings.map(booking => {
        const { id, listingId, customerName, providerName, cargo, totalCbm, estimatedQuote, status, allocation, handovers, adminReview } = booking
        return <article className="route-card" key={id} id={requestsOnly ? undefined : 'booking-' + id}>
        <div className="card-meta"><span className="metric-icon"><Icon name="clipboard" /></span>
          <span className="status-tag" data-status={status}>{bookingLabels[status]}</span>
        </div>
        <h3>{cargo.originPort} <span className="route-arrow" aria-label="to">→</span> {cargo.destinationPort}</h3>
        <p><time dateTime={cargo.departureDate}>{cargo.departureDate}</time></p>
        <p>{providerName} &middot; Listing {listingId.slice(0, 8)}</p>
        {provider && <p>{customerName}</p>}
        <p>Booking {id.slice(0, 8)}</p>
        {allocation && <p>{allocation.shipName} · Voyage {allocation.voyageNumber} · Container {allocation.containerId}</p>}
        {allocation && (['CONFIRMED','LOADING_AUTHORIZED','LOADED'].includes(status) || handovers?.length > 0) && <LoadingRecord {...{id, handovers, adminReview, provider, onAction}} busy={busy || loading} editable={['LOADING_AUTHORIZED','LOADED'].includes(status) || status === 'CONFIRMED' && !!handovers?.length} />}
        <dl className="card-data">
          {cargo.cargoCategory && <div><dt>Cargo category</dt><dd>{cargo.cargoCategory}</dd></div>}
          <div><dt>Packages</dt><dd>{cargo.quantity} at {cargo.lengthCm} × {cargo.widthCm} × {cargo.heightCm} cm each</dd></div>
          <div><dt>Total volume</dt><dd>{totalCbm} CBM</dd></div>
          <div><dt>Total weight</dt><dd>{cargo.grossWeightKg} kg</dd></div>
          <div><dt>Estimated quote</dt><dd>{estimatedQuote.currency} {estimatedQuote.total}</dd></div>
        </dl>
        <details><summary>Quotation breakdown</summary>
          <dl className="card-data">{[['Freight','freight'],['Handling','handlingFee'],['Surcharge','surcharge'],['Tax','tax']].filter(([,key]) => estimatedQuote[key] != null).map(([label,key]) =>
            <div key={key}><dt>{label}</dt><dd>{estimatedQuote.currency} {estimatedQuote[key]}</dd></div>)}</dl>
          <p>Estimated quotation subject to provider confirmation.</p>
        </details>
        <CargoVerification booking={booking} {...{provider, admin, onAction}} busy={busy || loading}/>
        <div className="provider-actions">
          {(pendingBooking(status) || ['CONFIRMED','LOADING_AUTHORIZED'].includes(status) && !handovers?.length) &&
            <button className="button secondary" disabled={busy || loading} onClick={() => onAction(id, 'cancel')}>Cancel booking</button>}
        </div>
      </article>})}
    </div>
  </>
}
