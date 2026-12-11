const icons = {
  ship: <><path d="M5 13V7l7-3 7 3v6M12 4V2m0 6v10M3 14l9-4 9 4-3 5H6l-3-5ZM2 21c2 0 2-1 4-1s2 1 4 1 2-1 4-1 2 1 4 1 2-1 4-1" /></>,
  container: <><rect x="3" y="6" width="18" height="12" rx="2" /><path d="M8 9v6m4-6v6m4-6v6" /></>,
  search: <><circle cx="10.5" cy="10.5" r="5.5" /><path d="m15 15 4.5 4.5" /></>,
  arrow: <path d="M4 12h15m-6-6 6 6-6 6" />,
  lock: <><rect x="5" y="10" width="14" height="11" rx="2" /><path d="M8 10V7a4 4 0 0 1 8 0v3m-4 5v2" /></>,
  grid: <><rect x="3" y="3" width="7" height="7" rx="1" /><rect x="14" y="3" width="7" height="7" rx="1" /><rect x="3" y="14" width="7" height="7" rx="1" /><rect x="14" y="14" width="7" height="7" rx="1" /></>,
  clipboard: <><path d="M9 5H6a2 2 0 0 0-2 2v13a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1V7a2 2 0 0 0-2-2h-3M8 12h8m-8 4h6" /><rect x="9" y="3" width="6" height="4" rx="1" /></>,
  shield: <path d="M12 22s7-3 7-10V5l-7-3-7 3v7c0 7 7 10 7 10Zm-3-10 2 2 4-4" />,
  logout: <><path d="M10 4H5a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h5m3-12 4 4-4 4m-5-4h12" /></>,
  route: <><circle cx="5" cy="17" r="2" /><circle cx="19" cy="7" r="2" /><path d="M7 17h8a3 3 0 0 0 0-6H9a2 2 0 0 1 0-4h8" /></>,
  box: <><path d="m12 3 8 4.5v9L12 21l-8-4.5v-9L12 3Zm0 9 8-4.5M12 12 4 7.5m8 4.5v9" /></>,
  plus: <path d="M12 5v14M5 12h14" />,
}

export function Icon({ name }) {
  return <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    {icons[name]}
  </svg>
}

export function PageLink({ to, onNavigate, children, ...props }) {
  return <a {...props} href={to} onClick={event => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
    event.preventDefault()
    onNavigate(to)
  }}>{children}</a>
}

export function Brand({ navigate }) {
  const mark = <><span className="brand-icon"><Icon name="ship" /></span><span>Cargo<span className="brand-accent">Share</span></span></>
  return navigate
    ? <PageLink className="brand" to="/" onNavigate={navigate}>{mark}</PageLink>
    : <a className="brand" href="#workspace">{mark}</a>
}

export function Workspace({ user, account, children }) {
  const finder = user.role === 'CUSTOMER'
  const admin = user.role === 'ADMIN'
  const title = finder ? 'Finder dashboard' : admin ? 'Admin dashboard' : 'Provider dashboard'
  const links = finder
    ? [['cargo-search', 'search', 'Find container space'], ['results','container','Search results'], ['requests','clipboard','Booking requests'], ['shipments','ship','My shipments'], ['enquiries','box','Contact provider'], ['tracking','route','Cargo tracking'], ['booking-history', 'clipboard', 'Booking history']]
    : [['listings-title', 'container', admin ? 'Container listings' : 'My container listings'], ...(admin ? [['provider-approvals', 'shield', 'Provider approvals'], ['container-verification','container','Container verification'], ['cargo-review','shield','Restricted cargo']] : [['add-space','plus','Add container space']]), ['booking-requests', 'clipboard', 'Booking requests'], ...(admin ? [['shipments','ship','Shipment monitoring'], ['shipment-history','clipboard','Shipment history']] : [['cargo-requirements','shield','Cargo requirements'], ['enquiries','box','Customer enquiries'], ['shipments','ship','Shipment status']])]

  return <div className="workspace">
    <a href="#workspace" className="skip-link">Skip to dashboard</a>
    <aside className="sidebar">
      <Brand />
      <nav aria-label="Workspace navigation">
        <a href="#workspace"><Icon name="grid" />Overview</a>
        {links.map(([id, icon, label]) => <a href={'#' + id} key={id} onClick={id === 'add-space' ? () => document.getElementById('add-space')?.click() : undefined}><Icon name={icon} />{label}</a>)}
      </nav>
      <div className="sidebar-account">
        <div className="account-identity">
          <span className="avatar" aria-hidden="true">{user.name?.trim().charAt(0).toUpperCase() || 'C'}</span>
          <div><strong>{user.name}</strong><small>{finder ? 'Finder' : admin ? 'Administrator' : 'Provider'}</small></div>
        </div>
        <button className="sign-out" onClick={account.logout} disabled={account.pending}><Icon name="logout" />{account.pending ? 'Signing out…' : 'Sign out'}</button>
        {account.error && <p className="provider-error" role="alert">{account.error}</p>}
      </div>
    </aside>
    <main className="workspace-main" id="workspace" tabIndex={-1}>
      <header className="workspace-banner">
        <div className="workspace-banner-content">
          <h1>{title}</h1>
          <p>{finder ? 'Find a sailing, estimate freight, and manage your bookings.'
            : admin ? 'Review provider applications and manage container listings and bookings.'
              : 'Manage your container capacity, tariffs, and incoming booking requests.'}</p>
        </div>
      </header>
      {children}
    </main>
  </div>
}
