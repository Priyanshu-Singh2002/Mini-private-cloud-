
import { Navigate, Route, Routes } from 'react-router-dom'

import AuthLayout from './components/AuthLayout'
import AdminRoute from './components/AdminRoute'
import GuestRoute from './components/GuestRoute'
import ProtectedRoute from './components/ProtectedRoute'

import AdminDashboardPage from './pages/AdminDashboardPage'
import AdminAuditHistoryPage from './pages/AdminAuditHistoryPage'
import DashboardPage from './pages/DashboardPage'
import FileEditorPage from './pages/FileEditorPage'
import OcrPage from './pages/OcrPage'
import ProfilePage from './pages/ProfilePage'
import LoginPage from './pages/LoginPage'
import RegisterPage from './pages/RegisterPage'
import { useAuth } from './hooks/useAuth'

function HomeRedirect() {
  const { user } = useAuth()

  if (!user) {
    return <Navigate to="/login" replace />
  }

  return (
    <Navigate
      to={user.role === 'ADMIN' ? '/admin' : '/dashboard'}
      replace
    />
  )
}

export default function App() {
  return (
    <Routes>
      <Route element={<GuestRoute />}>
        <Route element={<AuthLayout />}>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/register" element={<RegisterPage />} />
        </Route>
      </Route>

      <Route element={<ProtectedRoute />}>
        <Route path="/dashboard" element={<DashboardPage />} />
        <Route path="/dashboard/file-editor" element={<FileEditorPage />} />
        <Route path="/dashboard/image-to-text" element={<OcrPage />} />
        <Route path="/dashboard/profile" element={<ProfilePage />} />
      </Route>

      <Route element={<AdminRoute />}>
        <Route path="/admin" element={<AdminDashboardPage />} />
        <Route path="/admin/audit" element={<AdminAuditHistoryPage />} />
      </Route>

      <Route path="/" element={<HomeRedirect />} />

      <Route path="*" element={<HomeRedirect />} />
    </Routes>
  )
}
