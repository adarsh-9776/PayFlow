import { Navigate, Route, Routes } from 'react-router-dom'
import Workspace, { sections } from './layouts/Workspace'
import { lazy, Suspense } from 'react'
import { Feedback } from './components/Records'
import Activity from './pages/Activity'
import Management from './pages/Management'
import Access from './pages/Access'
import { useSession } from './context/Session'
import { Collection, Settings, SessionInfo, NotFound } from './pages/Pages'

const Live = lazy(() => import('./pages/Live'))
const Dashboard = lazy(() => import('./pages/Dashboard'))

export default function App() {
  const { active } = useSession()
  const home = <Navigate to={active ? '/dashboard' : '/access'} replace />
  return (
    <Routes>
      {!active && <Route path="/" element={home} />}
      {!active && <Route path="/access" element={<Access />} />}
      {!active && <Route path="/preview" element={<Workspace />}>
        <Route index element={<Navigate to="dashboard" replace />} />
        <Route path="dashboard" element={
          <Suspense fallback={<Feedback state="loading" />}><Dashboard /></Suspense>
        } />
        {sections.slice(1).map(({ path, label }) =>
          <Route key={path} path={path} element={<Collection key={path} title={label} />} />
        )}
        <Route path="settings" element={<Settings />} />
      </Route>}
      <Route element={active ? <Workspace live /> : home}>
        <Route path="/dashboard" element={<Suspense fallback={<Feedback state="loading" />}><Live /></Suspense>} />
        <Route path="/settings" element={<SessionInfo />} />
        {['payments', 'wallets'].map(resource =>
          <Route key={resource} path={resource + '/:id?'} element={<Management key={resource} resource={resource} />} />
        )}
        {sections.slice(3).map(({ path }) =>
          <Route key={path} path={path + (path === 'transactions' ? '/:id?' : '/:id?/:entryId?')}
            element={<Activity key={path} resource={path} />} />
        )}
        {active && <Route path="*" element={home} />}
      </Route>
      {!active && <Route path="*" element={<NotFound />} />}
    </Routes>
  )
}
