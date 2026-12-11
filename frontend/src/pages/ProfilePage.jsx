import { useEffect, useState } from 'react'
import { NavLink, useNavigate } from 'react-router-dom'
import {
  Cloud,
  FileCode2,
  LayoutDashboard,
  LogOut,
  ScanText,
  UserRound,
} from 'lucide-react'

import { getApiErrorMessage } from '../api/errors'
import { getMyProfile, updateMyProfile } from '../api/profile'
import { useAuth } from '../hooks/useAuth'

const EMPTY_PROFILE = {
  fullName: '',
  phoneNumber: '',
  organization: '',
}

export default function ProfilePage() {
  const { user, logout } = useAuth()
  const navigate = useNavigate()
  const [profile, setProfile] = useState(null)
  const [form, setForm] = useState(EMPTY_PROFILE)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')

  useEffect(() => {
    let cancelled = false

    async function loadProfile() {
      try {
        const { data } = await getMyProfile()
        if (cancelled) return
        setProfile(data)
        setForm({
          fullName: data.fullName || '',
          phoneNumber: data.phoneNumber || '',
          organization: data.organization || '',
        })
      } catch (err) {
        if (!cancelled) setError(getApiErrorMessage(err))
      } finally {
        if (!cancelled) setLoading(false)
      }
    }

    loadProfile()
    return () => {
      cancelled = true
    }
  }, [])

  function handleLogout() {
    logout()
    navigate('/login', { replace: true })
  }

  function updateField(event) {
    const { name, value } = event.target
    setForm((current) => ({ ...current, [name]: value }))
  }

  async function handleSubmit(event) {
    event.preventDefault()
    setSaving(true)
    setError('')
    setNotice('')

    try {
      const { data } = await updateMyProfile(form)
      setProfile(data)
      setForm({
        fullName: data.fullName || '',
        phoneNumber: data.phoneNumber || '',
        organization: data.organization || '',
      })
      setNotice('Your profile details were updated.')
    } catch (err) {
      setError(getApiErrorMessage(err))
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="dashboard-shell">
      <aside className="sidebar">
        <div className="sidebar-brand">
          <Cloud size={22} strokeWidth={1.75} />
          <span>Mini Cloud</span>
        </div>

        <nav aria-label="Primary">
          <NavLink to="/dashboard" end className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <LayoutDashboard size={18} />
            Overview
          </NavLink>
          <NavLink to="/dashboard/file-editor" className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <FileCode2 size={18} />
            File Editor
          </NavLink>
          <NavLink to="/dashboard/image-to-text" className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <ScanText size={18} />
            Image to Text
          </NavLink>
          <NavLink to="/dashboard/profile" className={({ isActive }) => `nav-item${isActive ? ' is-active' : ''}`}>
            <UserRound size={18} />
            My profile
          </NavLink>
        </nav>

        <p className="sidebar-note">
          Your private workspace for uploading, managing, and downloading files.
        </p>
      </aside>

      <div className="dashboard-main">
        <header className="topbar">
          <div>
            <p className="eyebrow">Account</p>
            <h1>My profile</h1>
          </div>
          <div className="topbar-actions">
            <div className="user-chip" title={user?.email}>
              <span className="avatar" aria-hidden="true">
                {(user?.username || '?').slice(0, 2).toUpperCase()}
              </span>
              <span>
                <strong>{user?.username}</strong>
                <small>{user?.role}</small>
              </span>
            </div>
            <button type="button" className="ghost-button" onClick={handleLogout}>
              <LogOut size={16} />
              Log out
            </button>
          </div>
        </header>

        <main className="dashboard-content">
          <section className="welcome-card profile-card">
            <div className="file-section-heading">
              <div>
                <h2>Personal details</h2>
                <p>View your account information and keep your contact details up to date.</p>
              </div>
            </div>

            {error && <div className="alert alert-error" role="alert">{error}</div>}
            {notice && <div className="file-notice" role="status">{notice}</div>}

            {loading ? (
              <p className="file-state">Loading your profile…</p>
            ) : profile ? (
              <>
                <dl className="profile-account-details">
                  <div><dt>Username</dt><dd>{profile.username}</dd></div>
                  <div><dt>Email</dt><dd>{profile.email}</dd></div>
                  <div><dt>Mini Cloud ID</dt><dd>{profile.uniqueUserId || 'Not assigned'}</dd></div>
                  <div><dt>Account status</dt><dd>{profile.status}</dd></div>
                </dl>

                <form className="profile-form" onSubmit={handleSubmit}>
                  <div className="field">
                    <label htmlFor="fullName">Full name</label>
                    <input
                      id="fullName"
                      name="fullName"
                      value={form.fullName}
                      onChange={updateField}
                      maxLength={100}
                      required
                    />
                  </div>
                  <div className="field">
                    <label htmlFor="phoneNumber">Phone number</label>
                    <input
                      id="phoneNumber"
                      name="phoneNumber"
                      type="tel"
                      value={form.phoneNumber}
                      onChange={updateField}
                      maxLength={30}
                      required
                    />
                  </div>
                  <div className="field">
                    <label htmlFor="organization">Organization</label>
                    <input
                      id="organization"
                      name="organization"
                      value={form.organization}
                      onChange={updateField}
                      maxLength={100}
                      required
                    />
                  </div>
                  <p className="field-hint">
                    Username and email cannot be changed here.
                  </p>
                  <button type="submit" className="primary-button" disabled={saving}>
                    {saving ? 'Saving…' : 'Save changes'}
                  </button>
                </form>
              </>
            ) : null}
          </section>
        </main>
      </div>
    </div>
  )
}
