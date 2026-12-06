import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { recordActivity, logoutRequest } from '../api/auth'
import SessionTimeoutWarning from '../components/SessionTimeoutWarning'
import { AuthContext } from './auth-context'

const STORAGE_KEY = 'minicloud.user'
const TOKEN_KEY = 'minicloud.token'
const SESSION_KEY = 'minicloud.session'
const LOGOUT_EVENT_KEY = 'minicloud.session.logout-event'
const ACTIVITY_PING_INTERVAL_MS = 30_000
const CROSS_TAB_ACTIVITY_INTERVAL_MS = 1_000
const WARNING_LEAD_TIME_MS = 2 * 60_000

function normalizeUser(candidate) {
  if (!candidate || typeof candidate !== 'object') return null

  const { id, username, email, role } = candidate
  if (id == null || !username || !email || !role) return null

  return { id, username, email, role }
}

function readStoredUser() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    return raw ? normalizeUser(JSON.parse(raw)) : null
  } catch {
    return null
  }
}

function normalizeSession(candidate) {
  if (!candidate || typeof candidate !== 'object') return null

  const idleTimeoutSeconds = Number(candidate.idleTimeoutSeconds)
  const maxExpiresAt = Number(candidate.maxExpiresAt)
  const lastActivityAt = Number(candidate.lastActivityAt)
  if (
    !Number.isFinite(idleTimeoutSeconds) ||
    idleTimeoutSeconds <= 0 ||
    !Number.isFinite(maxExpiresAt) ||
    !Number.isFinite(lastActivityAt)
  ) {
    return null
  }
  return { idleTimeoutSeconds, maxExpiresAt, lastActivityAt }
}

function readStoredSession() {
  try {
    const raw = localStorage.getItem(SESSION_KEY)
    return raw ? normalizeSession(JSON.parse(raw)) : null
  } catch {
    return null
  }
}

function sessionFromResponse(data, lastActivityAt = Date.now()) {
  const session = normalizeSession({
    idleTimeoutSeconds: data?.idleTimeoutSeconds,
    maxExpiresAt: new Date(data?.maxExpiresAt).getTime(),
    lastActivityAt,
  })
  if (!session) {
    throw new Error('The server did not return valid session timing data.')
  }
  return session
}

export function AuthProvider({ children }) {
  const navigate = useNavigate()
  const [user, setUser] = useState(readStoredUser)
  const [session, setSession] = useState(readStoredSession)
  const sessionRef = useRef(session)
  const [warningOpen, setWarningOpen] = useState(false)
  const [continuing, setContinuing] = useState(false)
  const [continueError, setContinueError] = useState('')
  const endingSession = useRef(false)
  const lastActivityPing = useRef(0)
  const lastCrossTabActivity = useRef(0)

  const persistSession = useCallback((data) => {
    const nextUser = normalizeUser(data)
    if (!nextUser) {
      throw new Error('The server response did not include a complete user profile.')
    }
    if (typeof data?.token !== 'string' || !data.token.trim()) {
      throw new Error('The server did not return a valid login token.')
    }

    const now = Date.now()
    const nextSession = sessionFromResponse(data, now)
    localStorage.setItem(STORAGE_KEY, JSON.stringify(nextUser))
    localStorage.setItem(TOKEN_KEY, data.token)
    localStorage.setItem(SESSION_KEY, JSON.stringify(nextSession))
    setUser(nextUser)
    setSession(nextSession)
    sessionRef.current = nextSession
    setWarningOpen(false)
    setContinueError('')
    lastActivityPing.current = now
    endingSession.current = false
  }, [])

  const clearLocalAuthentication = useCallback(() => {
    try {
      localStorage.removeItem(STORAGE_KEY)
      localStorage.removeItem(TOKEN_KEY)
      localStorage.removeItem(SESSION_KEY)
    } catch (error) {
      console.error('Could not clear stored authentication data:', error)
    }
    setUser(null)
    setSession(null)
    sessionRef.current = null
    setWarningOpen(false)
    setContinueError('')
  }, [])

  const finishSession = useCallback(async (reason, requestLogout) => {
    if (endingSession.current) return
    endingSession.current = true

    if (requestLogout) {
      try {
        await logoutRequest()
      } catch (error) {
        console.error('Backend logout request failed:', error)
      }
    }

    try {
      localStorage.setItem(
        LOGOUT_EVENT_KEY,
        JSON.stringify({ reason, at: Date.now() }),
      )
    } catch (error) {
      console.error('Could not synchronize logout with other tabs:', error)
    }
    clearLocalAuthentication()
    navigate('/login', {
      replace: true,
      state: reason === 'expired' ? { sessionExpired: true } : null,
    })
    endingSession.current = false
  }, [clearLocalAuthentication, navigate])

  const applyActivity = useCallback((activityAt) => {
    const current = sessionRef.current
    if (!current || activityAt <= current.lastActivityAt) return
    const next = { ...current, lastActivityAt: activityAt }
    sessionRef.current = next
    setSession(next)
    if (activityAt - lastCrossTabActivity.current >= CROSS_TAB_ACTIVITY_INTERVAL_MS) {
      lastCrossTabActivity.current = activityAt
      try {
        localStorage.setItem(SESSION_KEY, JSON.stringify(next))
      } catch (error) {
        console.error('Could not persist session activity:', error)
      }
    }
  }, [])

  const refreshServerSession = useCallback(async (activityAt) => {
    try {
      const { data } = await recordActivity()
      const current = sessionRef.current
      if (!current) return
      const lastActivityAt = Math.max(activityAt, current.lastActivityAt)
      const next = {
        ...sessionFromResponse(data, lastActivityAt),
        lastActivityAt,
      }
      sessionRef.current = next
      setSession(next)
      try {
        localStorage.setItem(SESSION_KEY, JSON.stringify(next))
      } catch (error) {
        console.error('Could not persist session timing data:', error)
      }
    } catch (error) {
      console.error('Session activity could not be confirmed by the server:', error)
    }
  }, [])

  const handleUserActivity = useCallback((event) => {
    if (!user || !session) return
    if (
      warningOpen &&
      event.target instanceof Element &&
      event.target.closest('.session-timeout-dialog')
    ) {
      return
    }
    const now = Date.now()
    const deadline = Math.min(
      session.lastActivityAt + session.idleTimeoutSeconds * 1000,
      session.maxExpiresAt,
    )
    if (now >= deadline) {
      void finishSession('expired', true)
      return
    }

    setWarningOpen(false)
    setContinueError('')
    applyActivity(now)
    if (now - lastActivityPing.current >= ACTIVITY_PING_INTERVAL_MS) {
      lastActivityPing.current = now
      void refreshServerSession(now)
    }
  }, [applyActivity, finishSession, refreshServerSession, session, user, warningOpen])

  const continueSession = useCallback(async () => {
    if (!user || !session || continuing) return
    setContinuing(true)
    setContinueError('')
    const now = Date.now()
    try {
      const { data } = await recordActivity()
      const nextSession = sessionFromResponse(data, now)
      sessionRef.current = nextSession
      setSession(nextSession)
      try {
        localStorage.setItem(SESSION_KEY, JSON.stringify(nextSession))
      } catch (error) {
        console.error('Could not persist session timing data:', error)
      }
      setWarningOpen(false)
      lastActivityPing.current = now
      lastCrossTabActivity.current = now
    } catch (error) {
      console.error('Could not continue the session:', error)
      setContinueError('Your session could not be extended. Please sign in again if it has expired.')
    } finally {
      setContinuing(false)
    }
  }, [continuing, session, user])

  useEffect(() => {
    if (user && (!session || !localStorage.getItem(TOKEN_KEY))) {
      void finishSession('expired', false)
    }
  }, [finishSession, session, user])

  useEffect(() => {
    if (!user || !session) return undefined

    const timeoutMs = session.idleTimeoutSeconds * 1000
    const deadline = Math.min(session.lastActivityAt + timeoutMs, session.maxExpiresAt)
    const now = Date.now()
    if (now >= deadline) {
      void finishSession('expired', true)
      return undefined
    }

    const warningTimer = window.setTimeout(
      () => setWarningOpen(true),
      Math.max(0, deadline - WARNING_LEAD_TIME_MS - now),
    )
    const expirationTimer = window.setTimeout(
      () => void finishSession('expired', true),
      deadline - now,
    )

    const checkDeadline = () => {
      const currentTime = Date.now()
      if (currentTime >= deadline) {
        void finishSession('expired', true)
      } else if (currentTime >= deadline - WARNING_LEAD_TIME_MS) {
        setWarningOpen(true)
      }
    }
    document.addEventListener('visibilitychange', checkDeadline)
    return () => {
      window.clearTimeout(warningTimer)
      window.clearTimeout(expirationTimer)
      document.removeEventListener('visibilitychange', checkDeadline)
    }
  }, [finishSession, session, user])

  useEffect(() => {
    if (!user) return undefined
    const events = ['pointerdown', 'keydown', 'touchstart', 'wheel']
    events.forEach((eventName) =>
      window.addEventListener(eventName, handleUserActivity, { passive: true }),
    )
    return () => {
      events.forEach((eventName) =>
        window.removeEventListener(eventName, handleUserActivity),
      )
    }
  }, [handleUserActivity, user])

  useEffect(() => {
    function handleStorage(event) {
      if (event.key === LOGOUT_EVENT_KEY && event.newValue) {
        let reason = 'logout'
        try {
          reason = JSON.parse(event.newValue).reason ?? reason
        } catch {
          reason = 'logout'
        }
        clearLocalAuthentication()
        navigate('/login', {
          replace: true,
          state: reason === 'expired' ? { sessionExpired: true } : null,
        })
      } else if (event.key === SESSION_KEY && event.newValue) {
        try {
          const nextSession = normalizeSession(JSON.parse(event.newValue))
          if (nextSession) {
            sessionRef.current = nextSession
            setSession(nextSession)
          }
        } catch (error) {
          console.error('Could not synchronize session activity:', error)
        }
      }
    }

    function handleServerExpiry() {
      void finishSession('expired', false)
    }

    window.addEventListener('storage', handleStorage)
    window.addEventListener('minicloud:session-expired', handleServerExpiry)
    return () => {
      window.removeEventListener('storage', handleStorage)
      window.removeEventListener('minicloud:session-expired', handleServerExpiry)
    }
  }, [clearLocalAuthentication, finishSession, navigate])

  const value = useMemo(() => ({
    user,
    persistSession,
    logout: () => finishSession('logout', true),
  }), [finishSession, persistSession, user])

  return (
    <AuthContext.Provider value={value}>
      {children}
      <SessionTimeoutWarning
        open={warningOpen && Boolean(user)}
        continuing={continuing}
        onContinue={continueSession}
        onLogout={() => finishSession('logout', true)}
        error={continueError}
      />
    </AuthContext.Provider>
  )
}
