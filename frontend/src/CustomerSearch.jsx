import { useEffect, useState } from 'react'
import { countries, earliestDeparture } from './finderSearch'
import { calculateQuote, estimateLabel, requestBooking, searchListings } from './providerListings'
import { DocumentationForm } from './CargoDocumentation'
import { Safety } from './Operations'
import { Icon } from './Interface'

const dimensionFields = [
  { name: 'lengthCm', label: 'Package length (cm)', type: 'number', min: 0, step: 'any' },
  { name: 'widthCm', label: 'Package width (cm)', type: 'number', min: 0, step: 'any' },
  { name: 'heightCm', label: 'Package height (cm)', type: 'number', min: 0, step: 'any' },
  { name: 'quantity', label: 'Number of packages', type: 'number', min: 1, step: 1 },
  { name: 'grossWeightKg', label: 'Total gross weight (kg)', type: 'number', min: 0, step: 'any' },
]

function MatchingListing({ listing, cargo, onBooking, onContact }) {
  const [quote, setQuote] = useState(null)
  const [pending, setPending] = useState(false)
  const [bookingPending, setBookingPending] = useState(false)
  const [booking, setBooking] = useState(null)
  const [error, setError] = useState('')

  async function requestQuote() {
    setPending(true)
    setError('')
    setQuote(null)
    setBooking(null)
    try {
      setQuote(await calculateQuote(listing.id, cargo))
    } catch (error) {
      setError(error.message)
    } finally {
      setPending(false)
    }
  }

  async function book(documents) {
    setBookingPending(true)
    setError('')
    try {
      const created = await requestBooking(listing.id, quote.quoteId, documents)
      setBooking(created)
      onBooking(created)
    } catch (error) {
      setError(error.message)
    } finally {
      setBookingPending(false)
    }
  }

  return <article className="route-card">
    <div className="card-meta"><span className="metric-icon"><Icon name="ship" /></span>
      {listing.demo && <span className="status-tag" data-status="demo">Demo listing</span>}
    </div>
    <h3>{listing.originPort} <span className="route-arrow" aria-label="to">→</span> {listing.destinationPort}</h3>
    <p>{listing.providerName} · IMO {listing.imoNumber}</p>
    <p>Container {listing.containerId}</p>
    <dl className="card-data">
      <div><dt>Departure</dt><dd><time dateTime={listing.departureDate}>{listing.departureDate}</time></dd></div>
      <div><dt>Listed tariff</dt><dd>{listing.currency} {listing.freightRatePerWm} per W/M</dd></div>
      <div><dt>Available volume</dt><dd>{listing.availableCbm} CBM</dd></div>
      <div><dt>Available weight</dt><dd>{listing.availableWeightKg} kg</dd></div>
    </dl>
    <details><summary>View details</summary><p>Listing {listing.id}</p><p>Minimum freight {listing.currency} {listing.minimumFreightCharge} · Handling {listing.handlingFee} · Surcharge {listing.surcharge} · Tax {listing.taxPercent}%</p></details>
    <a href="#enquiries" onClick={()=>onContact(listing.providerName)}>Contact provider</a>
    <p className="mt-3">{estimateLabel}</p>
    <div className="provider-actions">
      <button type="button" className="button primary" disabled={pending || bookingPending} onClick={requestQuote}>
        {pending ? 'Calculating…' : 'Get price estimate'}
      </button>
    </div>
    {error && <p className="provider-error" role="alert">{error}</p>}
    {quote && <div className="quote-details" aria-live="polite">
      <h3>Estimated quotation</h3>
      <p>{estimateLabel}</p>
      <p>Valid until <time dateTime={quote.expiresAt}>{new Date(quote.expiresAt).toLocaleString()}</time>.</p>
      <dl className="card-data">
        <div><dt>Cargo volume</dt><dd>{quote.cargoCbm} CBM</dd></div>
        <div><dt>Cargo weight</dt><dd>{quote.metricTons} metric tons</dd></div>
        <div><dt>Chargeable W/M</dt><dd>{quote.chargeableWm}</dd></div>
        <div><dt>Freight</dt><dd>{quote.currency} {quote.freight}</dd></div>
        <div><dt>Handling fee</dt><dd>{quote.currency} {quote.handlingFee}</dd></div>
        <div><dt>Surcharge</dt><dd>{quote.currency} {quote.surcharge}</dd></div>
        <div><dt>Tax ({quote.taxPercent}%)</dt><dd>{quote.currency} {quote.tax}</dd></div>
        <div className="quote-total"><dt>Estimated total</dt><dd>{quote.currency} {quote.total}</dd></div>
      </dl>
      <div className="provider-actions">
        {booking
          ? <p className="success-state" role="status">{booking.status === 'DOCUMENTATION_PENDING' ? 'Documentation pending.' : 'Submitted for provider review.'} <a href="#booking-history">View booking history</a></p>
          : <DocumentationForm cargo={cargo} disabled={bookingPending} onSubmit={book} onSaveDraft={() => book(null)}/>}
      </div>
    </div>}
  </article>
}

function groupVoyages(matches) {
  const groups = new Map()
  for (const listing of matches) {
    const key = listing.imoNumber + '/' + listing.voyageNumber
    if (!groups.has(key)) groups.set(key, [])
    groups.get(key).push(listing)
  }
  return [...groups]
}

export default function CustomerSearch({ onContact, onBooking }) {
  const [pending, setPending] = useState(false)
  const [result, setResult] = useState(null)
  const [error, setError] = useState('')
  const [dimensions, setDimensions] = useState(null)
  const [sameCountry, setSameCountry] = useState(false)
  const [minimumDate, setMinimumDate] = useState(earliestDeparture)
  useEffect(() => {
    let timer
    function tick() {
      setMinimumDate(earliestDeparture())
      timer = setTimeout(tick, 60_000 - Date.now() % 60_000)
    }
    tick()
    return () => clearTimeout(timer)
  }, [])
  const [length, width, height, quantity] = dimensions ?? []
  const canPreview = [length, width, height].every(value => Number.isFinite(value) && value > 0)
    && Number.isInteger(quantity) && quantity > 0
  const previewCbm = canPreview ? length * width * height * quantity / 1_000_000 : null

  function renderFields(group) {
    return group.map(({ label, name, type = 'text', ...attributes }) => <label key={name}>
      {label}
      <input name={name} type={type} required {...attributes} />
    </label>)
  }

  async function submit(event) {
    event.preventDefault()
    const form = event.currentTarget
    const cargo = Object.fromEntries(new FormData(form))
    if (cargo.originPort === cargo.destinationPort) {
      setSameCountry(true)
      return
    }
    const minimum = earliestDeparture()
    setMinimumDate(minimum)
    form.elements.departureDate.min = minimum
    if (!form.reportValidity()) return
    setError('')
    setResult(null)
    setPending(true)
    try {
      setResult({ ...await searchListings(cargo), cargo })
    } catch (error) {
      setError(error.message)
    } finally {
      setPending(false)
    }
  }

  return <section id="cargo-search" className="provider" aria-labelledby="cargo-search-title">
    <div className="section-wrap">
      <div className="provider-heading"><h2 id="cargo-search-title">Find container space</h2></div>
      <form className="route-card search-form" onSubmit={submit} onChange={event => {
        const data = new FormData(event.currentTarget)
        setSameCountry(Boolean(data.get('originPort')) && data.get('originPort') === data.get('destinationPort'))
        setResult(null)
        setDimensions(['lengthCm', 'widthCm', 'heightCm', 'quantity'].map(name => Number(data.get(name))))
      }}>
        <fieldset disabled={pending}>
          <legend><Icon name="route" /> Route and departure</legend>
          <div className="provider-details">
            {['originPort', 'destinationPort'].map(name => <label key={name}>
              {name === 'originPort' ? 'Origin country' : 'Destination country'}
              <select name={name} required defaultValue="" aria-invalid={sameCountry || undefined}
                aria-describedby={sameCountry ? 'route-error' : undefined}>
                <option value="" disabled>Select country</option>
                {countries.map(country => <option key={country}>{country}</option>)}
              </select>
            </label>)}
            <label>Preferred departure date
              <input name="departureDate" type="date" required min={minimumDate} aria-describedby="earliest-departure" />
              <small id="earliest-departure">Bookings must be made at least two days in advance.</small>
            </label>
          </div>
          {sameCountry && <p id="route-error" className="provider-error" role="alert">Choose different origin and destination countries.</p>}
        </fieldset>
        <fieldset disabled={pending}>
          <legend><Icon name="box" /> Cargo dimensions</legend>
          <div className="provider-details">{renderFields(dimensionFields)}</div>
        </fieldset>
        <fieldset disabled={pending}><Safety declaration /></fieldset><p>Availability: available container space only.</p>
        <div className="search-submit">
          <div className="volume-preview">
            <span>Estimated cargo volume</span>
            <output>{Number.isFinite(previewCbm) ? previewCbm.toLocaleString(undefined, { maximumFractionDigits: 6 }) + ' CBM' : '—'}</output>
          </div>
          <button className="button primary" disabled={pending || sameCountry}><Icon name="search" /> {pending ? 'Searching…' : 'Search listings'}</button>
        </div>
      </form>
      <h2 id="results">Search results</h2>
      {!result && !pending && !error && <p className="empty-state">Search for a route to see matching sailings.</p>}
      {pending && <p className="loading-state" role="status">Searching available listings…</p>}
      {error && <p className="provider-error" role="alert">{error}</p>}
      {result && <>
        <p className={result.matches.length ? 'result-summary' : 'empty-state'} role="status">Cargo volume: {result.cargoCbm} CBM. {result.matches.length
          ? `${result.matches.length} matching ${result.matches.length === 1 ? 'listing' : 'listings'}.`
          : 'No available listings match your route, departure date, and cargo capacity.'}</p>
        {groupVoyages(result.matches).map(([key, containers]) => <section key={key}>
          <h3>{containers[0].shipName} · Voyage {containers[0].voyageNumber}</h3>
          <div className="provider-grid">{containers.map(listing => <MatchingListing key={listing.id} listing={listing}
            cargo={result.cargo} onContact={onContact} onBooking={onBooking} />)}</div>
        </section>)}
      </>}
    </div>
  </section>
}
