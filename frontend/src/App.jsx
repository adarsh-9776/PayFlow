import { Navigate, Route, Routes } from 'react-router-dom'
import Workspace, { sections } from './layouts/Workspace'
import { lazy, Suspense } from 'react'
import { Feedback } from './components/Records'
import { Access, Collection, Settings, NotFound } from './pages/Pages'

const Dashboard = lazy(() => import('./pages/Dashboard'))

// Live routes remain closed until merchant authentication is implemented.
function ProtectedRoute() {
  return <Navigate to="/access" replace />
}

export default function App() {
  return (
    <Routes>
      <Route path="/" element={<Navigate to="/preview/dashboard" replace />} />
      <Route path="/access" element={<Access />} />
      <Route path="/preview" element={<Workspace />}>
        <Route index element={<Navigate to="dashboard" replace />} />
        <Route path="dashboard" element={
          <Suspense fallback={<Feedback state="loading" />}><Dashboard /></Suspense>
        } />
        {sections.slice(1).map(({ path, label }) =>
          <Route key={path} path={path} element={<Collection key={path} title={label} />} />
        )}
        <Route path="settings" element={<Settings />} />
      </Route>
      {[...sections.map(item => item.path), 'settings'].map(path =>
        <Route key={path} path={path + '/*'} element={<ProtectedRoute />} />
      )}
      <Route path="*" element={<NotFound />} />
    </Routes>
  )
}
