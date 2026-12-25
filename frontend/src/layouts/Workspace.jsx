import Operation from '../components/Operation'
import { useSession } from '../context/Session'
import { useEffect, useRef, useState } from 'react'
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom'
import {
  ArrowLeftRight, ChevronRight, CreditCard, FlaskConical, KeyRound, LayoutDashboard,
  Menu, ReceiptText, RotateCcw, Settings, Wallet, X,
} from 'lucide-react'

export const sections = [
  { path: 'dashboard', label: 'Dashboard', icon: LayoutDashboard },
  { path: 'payments', label: 'Payments', icon: CreditCard },
  { path: 'wallets', label: 'Wallets', icon: Wallet },
  { path: 'refunds', label: 'Refunds', icon: RotateCcw },
  { path: 'transfers', label: 'Transfers', icon: ArrowLeftRight },
  { path: 'transactions', label: 'Transactions', icon: ReceiptText },
]

function Sidebar({ close, live }) {
  const prefix = live ? '' : '/preview'
  return (
    <div className="sidebar">
      <div className="flex items-center justify-between">
        <Link className="brand" to={prefix + '/dashboard'} onClick={close}>
          <img src="/mark.svg" alt="" width="36" />PayFlow
        </Link>
        {close && <button aria-label="Close navigation" onClick={close}><X /></button>}
      </div>
      <nav aria-label="Workspace">
        <small>Overview</small>
        {sections.filter(item => !live || ['dashboard', 'wallets', 'payments'].includes(item.path)).map(({ path, label, icon: Icon }) =>
          <NavLink to={prefix + '/' + path} key={path} onClick={close}>
            <Icon />{label}
          </NavLink>
        )}
        <small>Account</small>
        <NavLink to={prefix + '/settings'} onClick={close}><Settings />Settings</NavLink>
        {!live && <Link to="/access" onClick={close}><KeyRound />Merchant access</Link>}
      </nav>
      <div className="sidebar-note">
        <strong><span className="dot" /> {live ? 'Live workspace' : 'Preview workspace'}</strong>
        <p>{live ? 'Simulated ledger.' : 'Sample data only.'} No real money moves here.</p>
      </div>
    </div>
  )
}

export default function Workspace({ live = false }) {
  const [intent, setIntent] = useState(null)
  const [notice, setNotice] = useState(null)
  const { logout } = useSession()
  const dialog = useRef(null)
  const main = useRef(null)
  const { pathname } = useLocation()
  const path = pathname.split('/')[live ? 1 : 2]?.toLowerCase()
  const label = sections.find(item => item.path === path)?.label ?? 'Settings'

  useEffect(() => {
    if (!notice || notice.path !== pathname) return
    return () => setNotice(current => current === notice ? null : current)
  }, [notice, pathname])

  useEffect(() => {
    dialog.current.close()
    if (document.activeElement !== document.body) main.current.focus()
    window.scrollTo(0, 0)
  }, [pathname])

  return (
    <>
      <title>{label + (live ? ' | PayFlow' : ' | PayFlow preview')}</title>
      <a href="#main" className="skip">Skip to content</a>
      <aside><Sidebar live={live} /></aside>
      <dialog ref={dialog} aria-label="Navigation" onClick={event => {
        if (event.target === dialog.current) dialog.current.close()
      }}>
        <Sidebar live={live} close={() => dialog.current.close()} />
      </dialog>
      <div className="workspace">
        <header>
          <button className="mobile-menu" aria-label="Open navigation" aria-haspopup="dialog"
            onClick={() => dialog.current.showModal()}><Menu /></button>
          <strong className="sm:hidden">PayFlow</strong>
          <div className="crumb"><span>Workspace</span><ChevronRight size={15} />{label}</div>
          <span className="simulation"><FlaskConical size={15} />Simulation mode</span>
          {live ? <button className="text-link" onClick={logout}>Log out</button> :
          <Link to="/access" aria-label="Merchant access" className="profile">
            <span className="avatar">PM</span>
            <span className="profile-name">Preview merchant</span>
          </Link>}
        </header>
        <main tabIndex="-1" id="main" ref={main}>
          {live && notice?.path === pathname && <div className="notice-box" role="status">{notice.message}
            <button aria-label="Dismiss message" onClick={() => setNotice(null)}><X size={16} /></button>
          </div>}
          <Outlet context={live ? setIntent : null} />
          {live && intent && <Operation intent={intent} close={message => {
            setIntent(null)
            setNotice(message)
          }} />}
        </main>
      </div>
    </>
  )
}
