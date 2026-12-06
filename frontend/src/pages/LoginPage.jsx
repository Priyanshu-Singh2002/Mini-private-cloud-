
import {
  AlertCircle,
  CheckCircle,
  Eye,
  EyeOff,
  Loader2,
  Lock,
  User,
  X,
} from 'lucide-react'

import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'

import { login } from '../api/auth'
import { getApiErrorMessage } from '../api/errors'
import { useAuth } from '../hooks/useAuth'

export default function LoginPage() {
  const navigate = useNavigate()
  const location = useLocation()

  const { persistSession } = useAuth()

  const [uniqueUserId, setUniqueUserId] = useState('')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [fieldErrors, setFieldErrors] = useState({})
  const [formError, setFormError] = useState('')
  const [submitting, setSubmitting] = useState(false)

  const [showRegistrationToast, setShowRegistrationToast] = useState(
    location.state?.registered === true
  )

  useEffect(() => {
    if (!location.state?.registered) return

    const timer = window.setTimeout(() => {
      setShowRegistrationToast(false)

      navigate(location.pathname, {
        replace: true,
        state: null,
      })
    }, 4500)

    return () => window.clearTimeout(timer)
  }, [location.key, location.pathname, location.state, navigate])

  function validate() {
    const next = {}

    if (!uniqueUserId.trim()) {
      next.uniqueUserId = 'Unique User ID is required.'
    } else if (!/^MC-[A-Z0-9]{8}$/i.test(uniqueUserId.trim())) {
      next.uniqueUserId = 'Enter a valid ID, e.g. MC-ABCD2345.'
    }

    if (!password) {
      next.password = 'Password is required.'
    }

    setFieldErrors(next)
    return Object.keys(next).length === 0
  }

  async function handleSubmit(event) {
    event.preventDefault()
    setFormError('')

    if (!validate()) return

    setSubmitting(true)

    try {
      const { data } = await login({
        uniqueUserId: uniqueUserId.trim().toUpperCase(),
        password,
      })

      persistSession(data)

      navigate(data.role === 'ADMIN' ? '/admin' : '/dashboard', {
        replace: true,
      })
    } catch (error) {
      setFormError(getApiErrorMessage(error))
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <section className="login-page">
      {showRegistrationToast && (
        <div className="toast toast-success" role="status">
          <CheckCircle size={21} aria-hidden="true" />

          <div className="toast-content">
            <strong>Registration submitted!</strong>
            <p>
              Your request is waiting for administrator approval.
            </p>
          </div>

          <button
            type="button"
            className="toast-close"
            onClick={() => {
              setShowRegistrationToast(false)
              navigate(location.pathname, {
                replace: true,
                state: null,
              })
            }}
            aria-label="Dismiss notification"
          >
            <X size={18} />
          </button>
        </div>
      )}

      <h2>Welcome back</h2>

      <p className="form-intro">
        Sign in using your Unique User ID and password.
      </p>

      {formError && (
        <div className="alert alert-error" role="alert">
          <AlertCircle size={18} aria-hidden="true" />
          <span>{formError}</span>
        </div>
      )}
      {location.state?.sessionExpired && (
        <div className="alert alert-error" role="alert">
          Your session has expired due to inactivity. Please log in again.
        </div>
      )}

      <form onSubmit={handleSubmit} noValidate>
        <div className="field">
          <label htmlFor="uniqueUserId">Unique User ID</label>

          <div className="input-wrap">
            <User size={16} aria-hidden="true" />

            <input
              id="uniqueUserId"
              name="uniqueUserId"
              type="text"
              placeholder="e.g. MC-ABCD2345"
              autoComplete="username"
              value={uniqueUserId}
              onChange={(event) => setUniqueUserId(event.target.value)}
              aria-invalid={Boolean(fieldErrors.uniqueUserId)}
              aria-describedby={
                fieldErrors.uniqueUserId ? 'uniqueUserId-error' : undefined
              }
              disabled={submitting}
            />
          </div>

          {fieldErrors.uniqueUserId && (
            <p id="uniqueUserId-error" className="field-error">
              {fieldErrors.uniqueUserId}
            </p>
          )}
        </div>

        <div className="field">
          <label htmlFor="password">Password</label>

          <div className="input-wrap">
            <Lock size={16} aria-hidden="true" />

            <input
              id="password"
              name="password"
              type={showPassword ? 'text' : 'password'}
              autoComplete="current-password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              aria-invalid={Boolean(fieldErrors.password)}
              aria-describedby={
                fieldErrors.password ? 'password-error' : undefined
              }
              disabled={submitting}
            />

            <button
              type="button"
              className="icon-button"
              onClick={() => setShowPassword((open) => !open)}
              aria-label={showPassword ? 'Hide password' : 'Show password'}
            >
              {showPassword ? <EyeOff size={16} /> : <Eye size={16} />}
            </button>
          </div>

          {fieldErrors.password && (
            <p id="password-error" className="field-error">
              {fieldErrors.password}
            </p>
          )}
        </div>

        <button
          className="primary-button"
          type="submit"
          disabled={submitting}
        >
          {submitting ? (
            <>
              <Loader2 size={18} className="spin" aria-hidden="true" />
              Signing in…
            </>
          ) : (
            'Sign in'
          )}
        </button>
      </form>

      <p className="switch-auth">
        New here? <Link to="/register">Create an account</Link>
      </p>
    </section>
  )
}
