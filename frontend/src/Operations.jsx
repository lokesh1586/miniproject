import { useState } from 'react'

import { cargoCategories } from './finderSearch'

import { bookingLabels as labels } from './providerListings'

export function Safety({ declaration = false }) {
  return <section className="ops-panel" id={declaration ? undefined : 'cargo-requirements'}>
    <h3>Cargo requirements</h3>
    <p>Providers must declare cargo and its HS code. Flagged declarations require Admin review before the container can be verified.</p>
    <p>Acceptance depends on documentation, weight limits, carrier restrictions, compatibility and provider approval.</p>
    {declaration && <><label>Cargo category<select name="cargoCategory" required defaultValue="">
      <option value="" disabled>Select cargo category</option>
      {cargoCategories.map(({ label }) => <option key={label}>{label}</option>)}
    </select></label><label><input type="checkbox" required /> I confirm the cargo information and declaration.</label></>}
    {declaration && <small>The Finder declaration applies to this search. The carrier must confirm compatibility before loading.</small>}
  </section>
}

function ConversationList({ conversations, select }) {
  return <aside><h3>Conversations</h3>{conversations.length ? conversations.map(item =>
    <button className="button secondary" key={item.id} onClick={()=>select(item.id)}>
      {item.displayName} {item.unreadCount > 0 && <span>{item.unreadCount} unread</span>}
    </button>) : <p>Messaging integration required</p>}</aside>
}

function MessageThread({ messages }) {
  return <ol>{messages.map(message => <li key={message.id}><strong>{message.senderName}</strong>{' '}
    <time dateTime={message.sentAt}>{new Date(message.sentAt).toLocaleString()}</time>
    <p>{message.body}</p></li>)}</ol>
}

export function Enquiries({ finder, provider, conversations = [] }) {
  const [conversationId, select] = useState(null)
  const conversation = conversations.find(item => item.id === conversationId)
  return <section id="enquiries" className="ops-panel"><h2>{finder ? 'Contact provider' : 'Customer enquiries'}</h2>
    <div className="enquiry-grid"><ConversationList conversations={conversations} select={select} /><div>
    <h3>{conversation?.displayName || provider || 'Conversation details'}</h3><p>Space availability, cargo compatibility, schedules, quotations and shipment updates.</p>
    <MessageThread messages={conversation?.messages ?? []} /><label>Message<textarea disabled placeholder="Messaging integration required" /></label></div></div></section>
}

export function Monitor({ bookings, loading, loadError, title, finder }) {
  const [query, search] = useState('')
  const [status, filter] = useState('')
  const [sort, order] = useState('asc')
  const [reference, select] = useState('')
  const source = loading || loadError ? [] : bookings
  const selected = source.find(b => b.id === reference)
  const rows = source.filter(b => (!status || status === b.status) && [b.id,b.providerName,b.cargo.originPort,b.cargo.destinationPort].join(' ').toLowerCase().includes(query.trim().toLowerCase()))
    .sort((a,b) => a.cargo.departureDate.localeCompare(b.cargo.departureDate) * (sort === 'asc' ? 1 : -1))
  return <section id="shipments" className="ops-panel"><h2>{title}</h2>
    <p>Booking records and requested capacity. Shipment-status integration is required for verified milestones.</p>
    <div className="ops-controls"><label>Search shipments<input value={query} onChange={e=>search(e.target.value)} placeholder="Reference, provider or port" /></label>
    <label>Booking status<select value={status} onChange={e=>filter(e.target.value)}><option value="">All statuses</option>{Object.entries(labels).map(([v,l])=><option key={v} value={v}>{l}</option>)}</select></label>
    <label>Departure order<select value={sort} onChange={e=>order(e.target.value)}><option value="asc">Earliest first</option><option value="desc">Latest first</option></select></label></div>
    {loading ? <p className="loading-state">Loading bookings…</p> : loadError ? <p role="alert">{loadError}</p> : rows.length ? <div className="table-scroll"><table><thead><tr>{['Booking reference','Provider','Route','Departure','Cargo weight','Requested space','Booking status'].map(h=><th key={h}>{h}</th>)}</tr></thead><tbody>{rows.map(b=><tr key={b.id}><td><button className="button secondary" aria-label={'View booking '+b.id} onClick={()=>{select(b.id); document.getElementById('tracking').scrollIntoView()}}>{b.id.slice(0,8)}</button></td><td>{b.providerName}</td><td>{b.cargo.originPort} → {b.cargo.destinationPort}</td><td>{b.cargo.departureDate}</td><td>{b.cargo.grossWeightKg} kg</td><td>{b.totalCbm} CBM</td><td><span className="status-tag" data-status={b.status}>{labels[b.status]}</span></td></tr>)}</tbody></table></div> : <p className="empty-state">No matching booking records.</p>}
    <section id="tracking"><h3>{finder ? 'Cargo tracking' : 'Shipment details'}</h3>{selected ? <><strong>{selected.cargo.originPort} → {selected.cargo.destinationPort}</strong><p>Booking {selected.id} · {selected.providerName} · Departure {selected.cargo.departureDate}</p><ol className="milestones"><li>{labels[selected.status]}</li><li>Tracking data unavailable</li></ol></> : <p>Select a booking reference to inspect its progress.</p>}
    <small>Live vessel tracking is not yet connected.</small></section></section>
}
