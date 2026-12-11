import { useEffect, useState } from 'react'
import { request } from './providerListings'
import { Checklist, EvidenceFile, sharingItems } from './CargoDocumentation'

function ProviderDetails({ listing }) {
  const [account, setAccount] = useState(null)
  const [error, setError] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    request('/api/admin/listings/' + listing.id + '/provider', { signal: controller.signal })
      .then(setAccount).catch(err => { if (!controller.signal.aborted) setError(err.message) })
    return () => controller.abort()
  }, [listing.id])
  return <div><strong>{account?.companyName || listing.providerName}</strong>
    {account && <p>{account.name} · {account.email}{account.registrationNumber && ' · ' + account.registrationNumber}</p>}
    {error && <p role="alert">{error}</p>}</div>
}


export default function ReviewQueue({ listings, restricted, pending, decide, check, flaggedBookings = [] }) {
  return <section className="dashboard-section" id={restricted ? 'cargo-review' : 'container-verification'}>
    <h3>{restricted ? 'Restricted-cargo review' : 'Container verification queue'}</h3>
    {flaggedBookings.map(booking => <p key={booking.id}><a href={'#booking-' + booking.id}>Review Finder cargo · {booking.customerName} · {booking.cargo.departureDate}</a></p>)}
    {!listings.length && !flaggedBookings.length && <p>No listings awaiting review.</p>}
    <div className="provider-grid">{listings.map(listing => <form className="route-card" key={listing.id}
      onSubmit={event => {
        event.preventDefault()
        decide(listing, event.nativeEvent.submitter.value, new FormData(event.currentTarget).get('reason'))
      }}>
      <h4>{listing.shipName} · {listing.voyageNumber}</h4>
      <ProviderDetails listing={listing}/>
      <p>{listing.availableCbm} CBM · {listing.availableWeightKg} kg available</p>
      <p>IMO {listing.imoNumber} · Container {listing.containerId}</p>
      <p>{listing.originPort} → {listing.destinationPort} · {listing.departureDate}</p>
      <p>{listing.declaration} · HS {listing.hsCode}</p>
      <EvidenceFile id={listing.proofRef} label="Carrier booking or slot confirmation"/>
      {listing.authorizationRef ? <EvidenceFile id={listing.authorizationRef} label="Carrier sharing authorization"/> : <p>Carrier sharing authorization is required.</p>}
      {!restricted && <Checklist items={sharingItems} checks={listing.sharingChecks} disabled={pending}
        onChange={(item, complete) => check(listing, item, complete)}/>}
      <label>Decision reason<input name="reason" required maxLength={500}/></label>
      <div className="provider-actions">
        {restricted ? <>
          <button className="button primary" value="clear" disabled={pending}>Clear restriction</button>
          <button className="button secondary" value="deny" disabled={pending}>Deny cargo</button>
        </> : <>
          <button className="button primary" value="verify" formNoValidate disabled={pending || !listing.authorizationRef || listing.sharingChecks?.length !== Object.keys(sharingItems).length || !['CLEAR','CLEARED'].includes(listing.review)}>Approve sharing</button>
          <button className="button secondary" value="correct" disabled={pending}>Request correction</button>
          <button className="button secondary" value="reject" disabled={pending}>Reject listing</button>
        </>}
      </div>
    </form>)}</div>
  </section>
}
