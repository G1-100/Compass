import type { ReactNode } from 'react';
import { Link } from 'react-router';
import styles from './AuthShell.module.css';

/** Split-screen frame for the public account pages (sign in, register, activate, reset). Owner: Adam. */
export function AuthShell({ children }: { children: ReactNode }) {
  return (
    <div className={styles.shell}>
      <aside className={styles.brandPanel} aria-hidden="true">
        <Link to="/sign-in" className={styles.brand} tabIndex={-1}>
          <span className={styles.brandMark}>
            <svg viewBox="0 0 24 24">
              <circle cx="12" cy="12" r="8.5" />
              <path d="m14.8 9.2-1.7 3.9-3.9 1.7 1.7-3.9z" />
            </svg>
          </span>
          Compass
        </Link>

        <div className={styles.pitch}>
          <h2 className={styles.headline}>
            Plan the sprint.
            <br />
            Share the load.
            <br />
            <span>Ship together.</span>
          </h2>
          <p>Tasks, sprints, check-ins and workload for student teams, all in one place.</p>
        </div>

        <div className={styles.preview}>
          <div className={styles.previewTop}>
            <span>Sprint 3 · 9 days left</span>
            <span className={styles.previewPill}>On track</span>
          </div>
          <p className={styles.previewNumber}>
            72<span>%</span>
          </p>
          <div className={styles.previewBar}>
            <span />
          </div>
          <ul className={styles.previewRows}>
            <li>
              <i className={styles.dotDone} /> Sign-in flow <b>Done</b>
            </li>
            <li>
              <i className={styles.dotProgress} /> Task board filters <b>Fri</b>
            </li>
            <li>
              <i className={styles.dotTodo} /> Demo rehearsal <b>Mon</b>
            </li>
          </ul>
        </div>
      </aside>

      <main className={styles.formSide}>
        <div className={styles.formInner}>{children}</div>
      </main>
    </div>
  );
}

/** Any unknown URL. */
export function NotFoundPage() {
  return (
    <main className={styles.notFound}>
      <p className={styles.notFoundCode}>404</p>
      <h1>Page not found.</h1>
      <p>The link may be old, or the page moved. Let's get you back on course.</p>
      <Link to="/" className="btn btn-primary">
        Go to my teams
      </Link>
    </main>
  );
}
