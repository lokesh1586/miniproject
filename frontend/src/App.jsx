import { useCallback, useEffect, useState } from 'react'
import ProviderDashboard from './ProviderDashboard'
import CustomerSearch from './CustomerSearch'
import { Safety, Monitor, Enquiries } from './Operations'
import BookingList from './BookingList'
import { changeBooking, listBookings, pendingBooking } from './providerListings'
import Account, { ProviderApprovals } from './Account'
import MetricValue from './MetricValue'
import { Workspace } from './Interface'

const homeByRole = { CUSTOMER: '/finder', PROVIDER: '/provider', ADMIN: '/admin' }

function currentPage(user) {
  if (user) return homeByRole[user.role]
  const pathname = window.location.pathname
  if (pathname === '/admin' || pathname === '/admin/login') return '/admin/login'
  return pathname === '/register' ? '/register' : '/'
}

export default function App() {
  const [user, setUser] = useState(null)
  const [path, setPath] = useState(() => currentPage(null))
  const [bookings, setBookings] = useState([])
  const [revision, setRevision] = useState(0)
  const [loading, setLoading] = useState(true)
  const [busy, setBusy] = useState(false)
  const [loadError, setLoadError] = useState('')
  const [actionError, setActionError] = useState('')
  const [notice, setNotice] = useState('')
  const [contact, setContact] = useState('')
  const [pendingProviders, setPendingProviders] = useState(null)
  const finder = user?.role === 'CUSTOMER'
  const admin = user?.role === 'ADMIN'

  const navigate = useCallback((next, replace = false) => {
    if (window.location.pathname !== next) {
      window.history[replace ? 'replaceState' : 'pushState'](null, '', next)
      window.scrollTo(0, 0)
    }
    setPath(next)
  }, [])

  useEffect(() => {
    function syncPage() { navigate(currentPage(user), true) }
    syncPage()
    window.addEventListener('popstate', syncPage)
    return () => window.removeEventListener('popstate', syncPage)
  }, [navigate, user])

  useEffect(() => {
    const pageTitles = {
      '/': 'Sign in',
      '/register': 'Create an account',
      '/admin/login': 'Admin Login',
      '/finder': 'Finder dashboard',
      '/provider': 'Provider dashboard',
      '/admin': 'Admin dashboard',
    }
    document.title = pageTitles[path] + ' | CargoShare'
  }, [path])

  useEffect(() => {
    if (!user) return
    const controller = new AbortController()
    listBookings(controller.signal)
      .then(data => { if (!controller.signal.aborted) setBookings(data) })
      .catch(error => { if (!controller.signal.aborted) setLoadError(error.message) })
      .finally(() => { if (!controller.signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [revision, user])

  const refresh = useCallback(() => {
    setLoading(true)
    setLoadError('')
    setRevision(current => current + 1)
  }, [])

  const changeUser = useCallback(next => {
    setContact('')
    setPendingProviders(null)
    setBookings([])
    setActionError('')
    setNotice('')
    setBusy(false)
    setUser(next)
    navigate(next ? homeByRole[next.role] : '/', true)
    refresh()
  }, [navigate, refresh])

  async function updateBooking(id, action, body) {
    setBusy(true)
    setActionError('')
    setNotice('')
    try {
      const saved = await changeBooking(id, action, body)
      setBookings(rows => rows.map(row => row.id === id ? saved : row))
      if (['confirm', 'cancel'].includes(action)) refresh()
      setNotice({ handovers: 'Handover recorded.', confirm: 'Booking confirmed.', reject: 'Booking rejected.', cancel: 'Booking cancelled.' }[action] || 'Review saved.')
      return true
    } catch (error) {
      setActionError(error.message)
      if (error.status === 409) refresh()
      return false
    } finally {
      setBusy(false)
    }
  }

  const bookingProps = {
    bookings, loading, busy, notice, loadError, actionError, onAction: updateBooking,
    onRefresh: () => {
      setActionError('')
      setNotice('')
      refresh()
    },
  }

  return <Account user={user} onChange={changeUser} path={path} navigate={navigate}>
    {account => <Workspace user={user} account={account}>
      {finder ? <>
        <dl className="metrics-grid finder-metrics">
          {[[null,'Total bookings'],['OPEN','Open requests'],['CONFIRMED','Confirmed bookings']].map(([status,label]) =>
            <div className="metric" key={label}><div><dt>{label}</dt><dd><MetricValue value={loading ? '…' : loadError ? 'Unavailable' : bookings.filter(item => !status || (status === 'OPEN' ? pendingBooking(item.status) : status === item.status)).length} /></dd></div></div>)}
        </dl>
        <CustomerSearch onBooking={refresh} onContact={setContact} />
        <div className="section-wrap ops-panel" id="requests"><h2>Booking requests</h2><BookingList {...bookingProps} requestsOnly bookings={bookings.filter(b => pendingBooking(b.status))} /></div>
        <div className="section-wrap dashboard-stack"><Monitor {...bookingProps} title="My shipments" finder /><Enquiries finder provider={contact}/></div>
        <section id="booking-history" className="provider" aria-labelledby="booking-history-title">
          <div className="section-wrap"><BookingList {...bookingProps} /></div>
        </section>
      </> : <ProviderDashboard flaggedBookings={admin ? bookings.filter(b => b.cargoReview?.safety === 'REQUIRED' && pendingBooking(b.status)) : []} pendingProviders={pendingProviders} awaiting={loading || loadError ? null : bookings.filter(b => pendingBooking(b.status)).length} capacityRevision={revision} admin={admin}>
        {admin && <ProviderApprovals onCount={setPendingProviders} onAccessChange={refresh} />}
        <section id="booking-requests" aria-labelledby="booking-requests-title">
          <BookingList {...bookingProps} provider admin={admin} />
        </section>
        {!admin && <><Safety /><Enquiries /></>}
        <Monitor {...bookingProps} title={admin ? 'Shipment monitoring' : 'Shipment status'} />
        {admin && <section id="shipment-history" className="ops-panel"><h2>Shipment history</h2><p>Tracking data unavailable. Shipment history requires verified shipment events.</p></section>}
      </ProviderDashboard>}
    </Workspace>}
  </Account>
}
