import { useEffect, useState } from 'react'
import { request, setAccessToken } from './providerListings'
import { Brand, Icon, PageLink } from './Interface'

const roles = [
  { value: 'PROVIDER', label: 'Provider', icon: 'container' },
  { value: 'CUSTOMER', label: 'Finder', icon: 'search' },
]

export default function Account({ user, onChange, path, navigate, children }) {
  const registering = path === '/register'
  const adminLogin = path === '/admin/login'
  const [role, setRole] = useState('CUSTOMER')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [expiresAt, setExpiresAt] = useState(null)
  const [showPassword, setShowPassword] = useState(false)

  useEffect(() => {
    setError('')
    setShowPassword(false)
  }, [path])

  useEffect(() => {
    if (!expiresAt || !user) return
    const timer = window.setTimeout(() => {
      setAccessToken(undefined)
      setExpiresAt(null)
      setNotice('Your session expired. Sign in again.')
      onChange(null)
    }, Math.max(0, Date.parse(expiresAt) - Date.now()))
    return () => window.clearTimeout(timer)
  }, [expiresAt, onChange, user])

  async function submit(event) {
    event.preventDefault()
    const form = event.currentTarget
    const body = Object.fromEntries(new FormData(form))
    setPending(true)
    setError('')
    setNotice('')
    try {
      if (registering) {
        const profile = await request('/api/auth/register', { method: 'POST', body, authenticated: false })
        setNotice(profile.approved ? 'Account created. Sign in to continue.' : 'Provider account created. An administrator must approve it before you can sign in.')
        navigate('/', true)
      } else {
        const { email, password } = body
        const session = await request('/api/auth/login', { method: 'POST', body: { email, password }, authenticated: false })
        if (adminLogin && session.user.role !== 'ADMIN') {
          setError('Use an administrator account to sign in here.')
          return
        }
        setAccessToken(session.token)
        setExpiresAt(session.expiresAt)
        onChange(session.user)
      }
      form.reset()
    } catch (failure) {
      setError(failure.message)
    } finally {
      setPending(false)
    }
  }

  async function logout() {
    setPending(true)
    setError('')
    try {
      await request('/api/auth/logout', { method: 'POST' })
      clearSession()
    } catch (failure) {
      if (failure.status === 401) clearSession()
      else setError(failure.message)
    } finally {
      setPending(false)
    }
  }

  function clearSession() {
    setAccessToken(undefined)
    setExpiresAt(null)
    setNotice('')
    onChange(null)
  }

  if (user) return children({ logout, pending, error })

  return <div className="auth-shell">
    <img className="auth-background" src="/cargo-at-sea.jpg" alt="" fetchPriority="high" width="1672" height="941" />
    <header className="auth-header">
      <Brand navigate={navigate} />
      <PageLink className="auth-header-link" to={registering || adminLogin ? '/' : '/register'} onNavigate={navigate}>
        {registering || adminLogin ? 'Back to sign in' : 'Create account'} <Icon name="arrow" />
      </PageLink>
    </header>
    <main className="auth-layout">
      <div className="auth-story">
        <p className="eyebrow"><span />Shared container shipping</p>
        <h1>Make room <br />for <em>more.</em></h1>
        <p>Find space for your next shipment or put unused container capacity to work.</p>
      </div>
      <section className="auth-card" key={path} aria-labelledby="auth-title">
        <div className="auth-card-heading">
          <span className="auth-card-icon"><Icon name={registering ? 'ship' : 'lock'} /></span>
          <h2 id="auth-title">{adminLogin ? 'Admin Login' : registering ? 'Create your account' : 'Welcome aboard'}</h2>
          <p>{adminLogin ? 'Sign in to review provider applications.'
            : registering ? 'Choose how you’ll use CargoShare.' : role === 'PROVIDER'
            ? 'Sign in to manage listings and booking requests.'
            : 'Sign in to find cargo space and manage bookings.'}</p>
        </div>
        <form className="auth-form" onSubmit={submit}>
          {!adminLogin && <fieldset className="role-tabs" disabled={pending}>
            <legend className="sr-only">{registering ? 'Account type' : 'Login workspace'}</legend>
            {roles.map(option => <label className="role-tab" key={option.value}>
              <input className="sr-only" type="radio" name={registering ? 'role' : 'login-role'} value={option.value}
                checked={option.value === role} onChange={() => { setRole(option.value); setError('') }} />
              <span><Icon name={option.icon} />{option.label}{registering ? '' : ' Login'}</span>
            </label>)}
          </fieldset>}
          {error && <p className="provider-error" role="alert">{error}</p>}
          {notice && <p className="success-state" role="status">{notice}</p>}
          <fieldset className="auth-fields" disabled={pending}>
            {registering && <>
              <label>Full name <input name="name" placeholder="Your full name" autoComplete="name" maxLength={100} required /></label>
              {role === 'PROVIDER' && <>
                <label>Company name <input name="companyName" placeholder="Your company name" autoComplete="organization" maxLength={120} required /></label>
                <label>Company registration number <small>(optional)</small><input name="registrationNumber" maxLength={80} /></label>
              </>}
            </>}
            <label>Email address <input name="email" type="email" placeholder="name@company.com" autoComplete="username" maxLength={254} required /></label>
            <div className="password-field">
              <label htmlFor="account-password">Password</label>
              <div>
                <input id="account-password" name="password" type={showPassword ? 'text' : 'password'}
                  placeholder={registering ? 'At least 12 characters' : 'Enter your password'}
                  autoComplete={registering ? 'new-password' : 'current-password'} minLength={registering ? 12 : undefined} maxLength={72} required />
                <button type="button" onClick={() => setShowPassword(current => !current)} aria-controls="account-password">
                  {showPassword ? 'Hide' : 'Show'}
                </button>
              </div>
            </div>
          </fieldset>
          {registering && role === 'PROVIDER' && <p className="auth-note">Provider accounts require administrator approval.</p>}
          <button className="button primary auth-submit" disabled={pending}>
            {registering ? pending ? 'Creating account…' : 'Create account' : pending ? 'Signing in…' : 'Sign in'}
            <Icon name="arrow" />
          </button>
        </form>
        {!adminLogin && <div className="auth-card-footer">
          <span>{registering ? 'Already have an account?' : 'New to CargoShare?'}</span>
          <PageLink to={registering ? '/' : '/register'} onNavigate={navigate}>{registering ? 'Sign in' : 'Create account'}</PageLink>
          {!registering && <PageLink className="admin-login-link" to="/admin/login" onNavigate={navigate}>Admin Login</PageLink>}
        </div>}
      </section>
    </main>
    <footer className="auth-footer"><Icon name="shield" /> Secure account access</footer>
  </div>
}

const checklistLabels = {
  COMPANY: 'Company registration verified',
  TAX_ID: 'Tax / business identifier verified (IEC)',
  EMAIL_DOMAIN: 'Business email domain matches company or website',
  IDENTITY_CALL: 'Identity verified by phone or video call',
  STARTING_LIMITS: 'Limited starting permissions set',
}

export function ProviderApprovals({ onCount, onAccessChange }) {
  const [providers, setProviders] = useState([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [busy, setBusy] = useState(false)
  const [revision, setRevision] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    request('/api/admin/providers/pending?includeApproved=true', { signal: controller.signal })
      .then(setProviders)
      .catch(failure => { if (!controller.signal.aborted) setError(failure.message) })
      .finally(() => { if (!controller.signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [revision])

  useEffect(() => { onCount(loading || error ? null : providers.filter(p => p.status === 'PENDING').length) }, [providers, loading, error, onCount])

  async function decide(provider, decision) {
    setBusy(true)
    setError('')
    setNotice('')
    try {
      const result = await request('/api/admin/providers/' + encodeURIComponent(provider.id) + '/' + decision, { method: 'POST' })
      setProviders(current => decision === 'reject' ? current.filter(item => item.id !== provider.id)
        : current.map(item => item.id === result.id ? result : item))
      setNotice(`${provider.companyName || provider.name} was ${decision === 'approve' ? 'approved' : 'rejected'}.`)
    } catch (failure) {
      setError(failure.message)
      if (failure.status === 409) reload()
    } finally {
      setBusy(false)
    }
  }

  async function check(provider, item, complete) {
    setNotice('')
    setBusy(true)
    setError('')
    try {
      const result = await request('/api/admin/providers/' + provider.id + '/checklist/' + item,
        { method: 'PUT', body: { complete } })
      setProviders(current => current.map(p => p.id === result.id ? result : p))
      if (provider.status !== result.status) onAccessChange()
    } catch (failure) {
      setError(failure.message)
    } finally {
      setBusy(false)
    }
  }

  function reload() {
    setLoading(true)
    setRevision(current => current + 1)
  }

  return <section id="provider-approvals" className="dashboard-section" aria-labelledby="approvals-title">
    <h3 id="approvals-title">Provider approvals</h3>
    {error && <p className="provider-error" role="alert">{error}</p>}
    {notice && <p className="success-state" role="status">{notice}</p>}
    {loading ? <p className="loading-state" role="status">Loading pending providers…</p> : !error && providers.length === 0 && <p className="empty-state">No providers awaiting approval.</p>}
    <ul className="provider-grid my-3">{providers.map(provider => <li key={provider.id} className="route-card">
      <h4>{provider.companyName || 'Company details unavailable'}</h4>
      <dl className="grid gap-2">
        <div><dt>Contact</dt><dd>{provider.name}</dd></div>
        <div><dt>Email</dt><dd>{provider.email}</dd></div>
        <div><dt>Company registration number</dt><dd>{provider.registrationNumber || 'Not provided'}</dd></div>
        <div><dt>Applied</dt><dd>{provider.registeredAt
          ? <time dateTime={provider.registeredAt}>{new Date(provider.registeredAt).toLocaleString()}</time>
          : 'Date unavailable'}</dd></div>
      </dl>
      <details><summary>Verification checklist <span className="status-tag" data-status={provider.complete ? 'CONFIRMED' : 'REQUESTED'}>
        {provider.complete && '✓ '}{provider.status.toLowerCase()}</span></summary>
        {Object.entries(checklistLabels).map(([item, label]) => {
          const checked = provider.checklist?.[item]?.complete === true
          return <label className="check-row" key={item}><input type="checkbox" checked={checked}
            disabled={busy || loading} onChange={e => check(provider, item, e.target.checked)} />{label}
            {checked && <span className="status-tag" data-status="CONFIRMED" aria-label="Complete">✓</span>}</label>
        })}
      </details>
      {provider.status === 'PENDING' && <div className="provider-actions">
        <button className="button primary" disabled={busy || loading || !provider.complete} onClick={() => decide(provider, 'approve')}>Approve</button>
        <button className="button secondary provider-danger" disabled={busy || loading} onClick={() => decide(provider, 'reject')}>Reject</button>
      </div>}
    </li>)}</ul>
    <button className="button secondary" disabled={busy || loading} onClick={() => { setError(''); reload() }}>Refresh applications</button>
  </section>
}
