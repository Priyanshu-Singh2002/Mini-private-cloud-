import { BookOpenCheck, Cloud, ShieldCheck } from 'lucide-react'
import { Link, Outlet } from 'react-router-dom'

export default function AuthLayout() {
  return (
    <div className="auth-shell">
      <aside className="auth-brand" aria-hidden="false">
        <div className="auth-brand-inner">
          <div className="auth-brand-topline">
            <div className="brand-mark">
              <Cloud size={25} strokeWidth={1.75} />
            </div>
            <span>Mini Private Cloud</span>
          </div>
          <p className="eyebrow">Your student workspace</p>
          <h1>Make space for your next big idea.</h1>
          <p className="lede">
            Keep your study files, notes, and everyday cloud tools together in
            one calm, private workspace.
          </p>
          <div className="auth-feature-list" aria-label="Workspace highlights">
            <div className="auth-feature">
              <span className="auth-feature-icon"><BookOpenCheck size={18} /></span>
              <span>
                <strong>Tools for study time</strong>
                <small>Turn class notes into summaries and flashcards.</small>
              </span>
            </div>
            <div className="auth-feature">
              <span className="auth-feature-icon"><ShieldCheck size={18} /></span>
              <span>
                <strong>Private by design</strong>
                <small>Your files stay in your personal cloud storage.</small>
              </span>
            </div>
          </div>
        </div>
      </aside>
      <main className="auth-panel">
        <div className="auth-panel-inner">
          <Link to="/login" className="mobile-brand">
            <Cloud size={22} strokeWidth={1.75} />
            Mini Cloud
          </Link>
          <Outlet />
        </div>
      </main>
    </div>
  )
}
