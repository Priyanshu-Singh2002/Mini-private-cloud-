export default function SessionTimeoutWarning({
  open,
  continuing,
  error,
  onContinue,
  onLogout,
}) {
  if (!open) return null

  return (
    <div className="session-timeout-backdrop">
      <section
        className="session-timeout-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="session-timeout-title"
        aria-describedby="session-timeout-description"
      >
        <h2 id="session-timeout-title">Session expiring soon</h2>
        <p id="session-timeout-description">
          You will be signed out in 2 minutes due to inactivity.
        </p>
        {error && (
          <p className="session-timeout-error" role="alert">
            {error}
          </p>
        )}
        <div className="session-timeout-actions">
          <button
            type="button"
            className="primary-button"
            onClick={onContinue}
            disabled={continuing}
          >
            {continuing ? 'Continuing…' : 'Continue Session'}
          </button>
          <button
            type="button"
            className="secondary-button"
            onClick={onLogout}
            disabled={continuing}
          >
            Logout Now
          </button>
        </div>
      </section>
    </div>
  )
}
