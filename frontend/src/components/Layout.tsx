import { NavLink, Outlet } from 'react-router';
import { useAuth } from '../auth/AuthContext';
import { NotificationBell } from '../features/notifications/NotificationBell';
import { ProjectSearchBox } from '../features/projects/ProjectSearch';
import styles from './Layout.module.css';

/** "Lena Lead" -> "LL", "Priya" -> "PR". */
function initialsOf(name: string): string {
  const parts = name.trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) return '?';
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}

/** App shell for signed-in pages: top nav + page content. Owner: Adam (frontend lead). */
export function Layout() {
  const { me, signOut } = useAuth();
  const name = me?.user.displayName ?? 'Profile';
  return (
    <div className="app">
      <a href="#main" className={styles.skip}>
        Skip to content
      </a>
      <header className={styles.topbar}>
        <div className={styles.inner}>
          <NavLink to="/" className={styles.brand} aria-label="Compass home">
            <span className={styles.brandMark} aria-hidden="true">
              <svg viewBox="0 0 24 24">
                <circle cx="12" cy="12" r="8.5" />
                <path d="m14.8 9.2-1.7 3.9-3.9 1.7 1.7-3.9z" />
              </svg>
            </span>
            <span className={styles.brandName}>Compass</span>
          </NavLink>
          <nav className={styles.primaryNav} aria-label="Primary navigation">
            <NavLink to="/teams">Teams</NavLink>
            <NavLink to="/my-tasks">My tasks</NavLink>
            <NavLink to="/invitations">Invitations</NavLink>
          </nav>
          <div className={styles.topbarRight}>
            <ProjectSearchBox />
            <NotificationBell />
            <NavLink to="/profile" className={styles.profile} title={name}>
              <span className={styles.avatar} aria-hidden="true">
                {initialsOf(name)}
              </span>
              <span className={styles.profileName}>{name}</span>
            </NavLink>
            <button type="button" className={styles.signOut} onClick={() => void signOut()}>
              Sign out
            </button>
          </div>
        </div>
      </header>
      <main id="main" className="page-shell">
        <Outlet />
      </main>
      <footer className={styles.footer}>
        <span>Compass · CSCI 201</span>
        <span>Plan sprints, share the load, ship together.</span>
      </footer>
    </div>
  );
}
