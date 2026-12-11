import { useEffect, useRef, useState } from 'react'
import { estimateLabel, listingRequest, listingStatuses, prepareListing, uploadEvidence, request } from './providerListings'
import ReviewQueue from './ReviewQueue'
import MetricValue from './MetricValue'
import { Icon } from './Interface'

const fields = [
  { name: 'providerName', label: 'Provider name (optional)', maxLength: 100, required: false },
  { name: 'shipName', label: 'Vessel name', maxLength: 100 },
  { name: 'imoNumber', label: 'IMO number', pattern: '[0-9]{7}', maxLength: 7 },
  { name: 'voyageNumber', label: 'Voyage number', maxLength: 60 },
  { name: 'containerId', label: 'ISO 6346 container ID', pattern: '[A-Za-z]{3}[UuJjZz][0-9]{7}', maxLength: 11 },
  { name: 'declaration', label: 'Declared cargo description', maxLength: 500 },
  { name: 'hsCode', label: 'HS code', pattern: '[0-9]{6}([0-9]{2}){0,2}' },
  { name: 'originPort', label: 'Origin port', maxLength: 100 },
  { name: 'destinationPort', label: 'Destination port', maxLength: 100 },
  { name: 'departureDate', label: 'Departure date', type: 'date' },
  { name: 'availableCbm', label: 'Available CBM', type: 'number' },
  { name: 'availableWeightKg', label: 'Available weight (kg)', type: 'number' },
  { name: 'currency', label: 'Currency', maxLength: 3, placeholder: 'USD' },
  { name: 'freightRatePerWm', label: 'Freight rate per W/M', type: 'number' },
  { name: 'minimumFreightCharge', label: 'Minimum freight charge', type: 'number', required: false },
  { name: 'handlingFee', label: 'Handling fee', type: 'number', required: false },
  { name: 'surcharge', label: 'Surcharge', type: 'number', required: false },
  { name: 'taxPercent', label: 'Tax on freight and fees (%)', type: 'number', required: false, max: 100 },
]

function ListingDetails({ listing }) {
  return <dl className="provider-details">
    {fields.map(({ name, label }) => <div key={name}><dt>{label}</dt><dd>{listing[name]}</dd></div>)}
    <div><dt>Status</dt><dd>{listingStatuses[listing.status]}</dd></div>
  </dl>
}

function ListingForm({ listing, admin, pending, save, close, headingRef }) {
  function submit(event) {
    event.preventDefault()
    const values = Object.fromEntries(new FormData(event.currentTarget))
    save(values, listing)
  }

  return <form className="route-card" onSubmit={submit}>
    <h3 ref={headingRef} tabIndex={-1}>{listing ? 'Edit listing' : 'Create listing'}</h3>
    {listing?.demo && <p className="eyebrow">Demo listing</p>}
    <fieldset className="provider-details" disabled={pending}>
      {fields.map(({ name, label, type = 'text', required = true, ...attributes }) =>
        <label key={name}>{label}
          <input readOnly={admin && ['currency','freightRatePerWm','minimumFreightCharge','handlingFee','surcharge','taxPercent'].includes(name)} name={name} type={type} required={required} defaultValue={listing?.[name] ?? ''}
            {...(type === 'number' && { min: 0, step: 'any' })} {...attributes} />
        </label>
      )}
      <label>Carrier booking or slot confirmation {listing?.proofRef && '(replace existing proof)'}
        <input type="file" name="proof" accept="application/pdf,image/jpeg,image/png" required={!listing?.proofRef}/>
      </label>
      <label>Carrier authorization to share unused space
        <input type="file" name="authorization" accept="application/pdf,image/jpeg,image/png" required={!listing?.authorizationRef}/>
      </label>
      <label>Status
        <select name="status" defaultValue={['VERIFIED','ACTIVE','PENDING_VERIFICATION'].includes(listing?.status) ? listing.status : 'DRAFT'}>
          {Object.entries(listingStatuses).filter(([status]) =>
            ['DRAFT','PENDING_VERIFICATION'].includes(status) || status === listing?.status && status === 'VERIFIED' ||
            status === 'ACTIVE' && ['VERIFIED','ACTIVE'].includes(listing?.status) ||
            status === 'CLOSED' && listing?.status === 'ACTIVE').map(([status, label]) => <option key={status} value={status}>{label}</option>)}
        </select>
      </label>
    </fieldset>
<label><input type="checkbox" required /> I confirm the cargo declaration and voyage details.</label>
    <p>Providers determine freight rates and applicable charges.</p>
    <p>{estimateLabel} Optional tariff charges default to zero.</p>
    <div className="provider-actions">
      <button className="button primary" disabled={pending}>{pending ? 'Saving…' : listing ? 'Save changes' : 'Create listing'}</button>
      <button className="button secondary" type="button" disabled={pending} onClick={close}>Cancel</button>
    </div>
  </form>
}

export default function ProviderDashboard({ capacityRevision, awaiting, pendingProviders, flaggedBookings, children, admin }) {
  const [listings, setListings] = useState([])
  const [loading, setLoading] = useState(true)
  const [loadFailed, setLoadFailed] = useState(false)
  const [attempt, setAttempt] = useState(0)
  const [pending, setPending] = useState(false)
  const [panel, setPanel] = useState(null)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const panelHeading = useRef(null)

  useEffect(() => {
    if (panel) panelHeading.current?.focus()
  }, [panel])

  useEffect(() => {
    const controller = new AbortController()
    setLoading(true)
    setLoadFailed(false)
    listingRequest({ signal: controller.signal })
      .then(data => { if (!controller.signal.aborted) setListings(data) })
      .catch(error => {
        if (!controller.signal.aborted) {
          setError(error.message)
          setLoadFailed(true)
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false)
      })
    return () => controller.abort()
  }, [attempt, capacityRevision])

  function open(nextPanel) {
    setError('')
    setNotice('')
    setPanel(nextPanel)
  }

  async function run(action) {
    setPending(true)
    setError('')
    setNotice('')
    try {
      await action()
    } catch (error) {
      setError(error.message)
    } finally {
      setPending(false)
    }
  }

  function save(values, existing) {
    return run(async () => {
      const { proof, authorization, ...fields } = values
      const id = existing?.id
      const listing = prepareListing(fields)
      listing.proofRef = proof?.size ? await uploadEvidence('PROOF', proof) : existing?.proofRef
      listing.authorizationRef = authorization?.size ? await uploadEvidence('PROOF', authorization) : existing?.authorizationRef
      const saved = await listingRequest({ id, method: id ? 'PUT' : 'POST', listing })
      setListings(current => [...current.filter(item => item.id !== saved.id), saved])
      setPanel(null)
      setNotice(id ? 'Listing updated.' : 'Listing created.')
    })
  }

  function check(listing, item, complete) {
    return run(async () => {
      const saved = await request('/api/admin/listings/' + listing.id + '/checklist/' + item, {
        method: 'PUT', body: { version: listing.version, complete },
      })
      setListings(current => current.map(row => row.id === saved.id ? saved : row))
    })
  }

  function decide(listing, action, reason) {
    return run(async () => {
      try {
        const saved = await request('/api/admin/listings/' + listing.id + '/' + action, {
          method: 'POST', body: { version: listing.version, reason },
        })
        setListings(current => current.map(item => item.id === saved.id ? saved : item))
        setNotice('Review saved.')
      } finally {
        setAttempt(n => n + 1)
      }
    })
  }

  function remove(listing) {
    if (!window.confirm('Delete the listing from ' + listing.originPort + ' to ' + listing.destinationPort + '?')) return
    return run(async () => {
      await listingRequest({ id: listing.id, method: 'DELETE' })
      setListings(current => current.filter(item => item.id !== listing.id))
      setPanel(current => current?.listing?.id === listing.id ? null : current)
      setNotice('Listing deleted.')
    })
  }

  function view(id) {
    return run(async () => {
      const listing = await listingRequest({ id })
      setPanel({ mode: 'view', listing })
    })
  }

  function retry() {
    setError('')
    setLoadFailed(false)
    setLoading(true)
    setAttempt(current => current + 1)
  }

  const sortedListings = [...listings].sort((first, second) =>
    first.departureDate.localeCompare(second.departureDate) || first.id.localeCompare(second.id))
  const liveListings = listings.filter(listing => !listing.demo)
  const available = liveListings.filter(listing => ['VERIFIED', 'ACTIVE'].includes(listing.status))
  const totalCbm = available.reduce((sum, listing) => sum + Number(listing.availableCbm), 0)
  const totalKg = available.reduce((sum, listing) => sum + Number(listing.availableWeightKg), 0)
  const metrics = [
    ['container', 'Container listings', liveListings.length],
    ['box', 'Available volume', totalCbm, 'CBM'],
    ['ship', 'Available weight', totalKg, 'kg'],
  ]

  return <section id="provider" className="provider" aria-labelledby="listings-title">
    <div className="section-wrap">
      <dl className="metrics-grid">
        {metrics.map(([icon, label, value, unit]) => <div className="metric" key={label}>
          <span className="metric-icon"><Icon name={icon} /></span>
          <div><dt>{label}</dt><dd>{loading || loadFailed ? '—' : <MetricValue value={value} />}
            {unit && <small>{unit}</small>}</dd></div>
        </div>)}
        {(admin ? [['Active providers','Provider directory unavailable'],['Pending provider approvals',pendingProviders ?? 'Unavailable'],['Open booking requests', awaiting ?? 'Unavailable'], ...['Ready to Ship','In Transit','Reached Destination','Completed Shipments'].map(label => [label,'Tracking data unavailable'])] : [['Open booking requests', awaiting ?? 'Unavailable']]).map(([label,value]) => <div className="metric" key={label}><div><dt>{label}</dt><dd className={typeof value === 'string' ? 'metric-note' : ''}><MetricValue value={value} /></dd></div></div>)}
      </dl>
      <div className="provider-heading">
        <h2 id="listings-title">{admin ? 'All container listings' : 'Your container listings'}</h2>
        {!admin && <button id="add-space" className="button primary" disabled={loading || loadFailed || pending || panel?.mode === 'create'}
          onClick={() => open({ mode: 'create' })}><Icon name="plus" /> New listing</button>}
      </div>
      {error && <p className="provider-error" role="alert">{error}</p>}
      {notice && <p className="success-state" role="status">{notice}</p>}
      {loading && <p className="loading-state" role="status">Loading listings…</p>}
      {loadFailed && <button className="button secondary" onClick={retry}>Retry loading listings</button>}
      {panel?.mode === 'view' && <article className="route-card">
        <h3 ref={panelHeading} tabIndex={-1}>Listing details</h3>
        {panel.listing.demo && <p className="eyebrow">Demo listing</p>}
        <ListingDetails listing={panel.listing} />
        <p>{estimateLabel}</p>
        <div className="provider-actions">
          <button className="button secondary" disabled={pending} onClick={() => open(null)}>Close details</button>
        </div>
      </article>}
      {panel && panel.mode !== 'view' && <ListingForm admin={admin} key={panel.listing?.id ?? 'new'}
        listing={panel.listing} pending={pending} save={save} close={() => open(null)} headingRef={panelHeading} />}
      {!loading && !loadFailed && !listings.length && <p className="empty-state">No container listings yet. Add a listing to publish your next sailing.</p>}
      {admin && !loading && !loadFailed && <>
        <ReviewQueue listings={listings.filter(l => l.status === 'PENDING_VERIFICATION')}
          pending={pending} decide={decide} check={check} />
        <ReviewQueue restricted flaggedBookings={flaggedBookings} listings={listings.filter(l => l.review === 'REQUIRED')}
          pending={pending} decide={decide} check={check} />
      </>}
      <div className="provider-grid">
        {sortedListings.map(listing => <article className="route-card" key={listing.id}>
          <div className="card-meta"><span className="metric-icon"><Icon name="container" /></span>
            {listing.demo && <span className="status-tag" data-status="demo">Demo listing</span>}
            <span className="status-tag" data-status={listing.status}>{listingStatuses[listing.status]}</span>
          </div>
          <h3>{listing.originPort} <span className="route-arrow" aria-label="to">→</span> {listing.destinationPort}</h3>
          {listing.decisionReason && <p>Admin decision: {listing.decisionReason}</p>}
          <p>{listing.providerName} &middot; Listing {listing.id.slice(0, 8)}</p>
          <dl className="card-data">
            <div><dt>Departure</dt><dd><time dateTime={listing.departureDate}>{listing.departureDate}</time></dd></div>
            <div><dt>Tariff per W/M</dt><dd>{listing.currency} {listing.freightRatePerWm}</dd></div>
            <div><dt>Available volume</dt><dd>{listing.availableCbm} CBM</dd></div>
            <div><dt>Available weight</dt><dd>{listing.availableWeightKg} kg</dd></div>
          </dl>
          <div className="provider-actions">
            <button className="button secondary" disabled={pending} onClick={() => view(listing.id)}>View</button>
            <button className="button secondary" disabled={pending || listing.status === 'CLOSED'} onClick={() => open({ mode: 'edit', listing })}>Edit</button>
            <button className="button secondary provider-danger" disabled={pending} onClick={() => remove(listing)}>Delete</button>
          </div>
        </article>)}
      </div>
      <div className="dashboard-stack">{children}</div>
    </div>
  </section>
}
