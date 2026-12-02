// Notification pages. Owner: Raegen.
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router';
import { notificationsApi } from '../../api/notifications';
import { projectsApi } from '../../api/projects';
import type { Notification, Page, Project } from '../../api/types';
import { ErrorBanner, FieldError, SubmitButton } from '../../components/shared';
import { announceNotificationsChanged } from './NotificationBell';
import styles from './Notifications.module.css';

function formatWhen(value: string): string {
  return new Date(value).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

/** "CHECKIN_REMINDER" -> "Checkin reminder". */
function typeLabel(type: string): string {
  const words = type.toLowerCase().replace(/_/g, ' ').replace('checkin', 'check-in');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** Where clicking a notification goes, or null when there is nothing specific to open. */
export function targetOf(n: Notification): { to: string; label: string } | null {
  if (n.taskId !== null) return { to: `/tasks/${n.taskId}`, label: 'Open task' };
  if (n.projectId !== null) return { to: `/projects/${n.projectId}`, label: 'Open project' };
  if (n.notifType === 'INVITATION_RECEIVED') return { to: '/invitations', label: 'Open invitations' };
  return null;
}

// ---------------------------------------------------------------------------
// List (/notifications)
// ---------------------------------------------------------------------------

/** Filters live in the URL (?read=false&projectId=1&taskId=2&page=2) so they survive navigation. */
export function NotificationsPage() {
  const [params, setParams] = useSearchParams();
  const read = params.get('read') ?? '';
  const projectId = params.get('projectId') ?? '';
  const taskId = params.get('taskId') ?? '';
  const page = Math.max(1, Number(params.get('page')) || 1);

  const [result, setResult] = useState<Page<Notification> | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [saveError, setSaveError] = useState<unknown>(null);
  const [savingId, setSavingId] = useState<number | null>(null);
  const [projects, setProjects] = useState<Project[]>([]);
  const latestRequest = useRef(0);

  const load = useCallback(async () => {
    const request = ++latestRequest.current;
    setLoadError(null);
    try {
      const next = await notificationsApi.list({
        read: read === '' ? undefined : read === 'true',
        projectId: projectId ? Number(projectId) : undefined,
        taskId: taskId ? Number(taskId) : undefined,
        page,
      });
      // A slower response for an earlier filter must not replace the current one.
      if (request === latestRequest.current) setResult(next);
    } catch (e) {
      if (request === latestRequest.current) setLoadError(e);
    }
  }, [read, projectId, taskId, page]);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    // The project filter and names are extras; the list still works if this fails.
    projectsApi
      .search('')
      .then(setProjects)
      .catch(() => setProjects([]));
  }, []);

  function setFilter(name: 'read' | 'projectId' | 'taskId' | 'page', value: string) {
    const next = new URLSearchParams(params);
    if (value) next.set(name, value);
    else next.delete(name);
    if (name !== 'page') next.delete('page');
    setResult(null);
    setParams(next);
  }

  async function markRead(n: Notification, isRead: boolean) {
    setSavingId(n.notifId);
    setSaveError(null);
    try {
      await notificationsApi.markRead(n.notifId, isRead);
      announceNotificationsChanged();
      await load();
    } catch (e) {
      setSaveError(e);
    } finally {
      setSavingId(null);
    }
  }

  /** Opening a notification marks it read without delaying the navigation. */
  function handleOpen(n: Notification) {
    if (n.isRead) return;
    notificationsApi
      .markRead(n.notifId, true)
      .then(announceNotificationsChanged)
      .catch(() => {
        // It stays unread and can be marked by hand.
      });
  }

  const pageCount = result ? Math.max(1, Math.ceil(result.total / result.pageSize)) : 1;
  const filtered = read !== '' || projectId !== '' || taskId !== '';

  // Marking the only item on the last page can leave that page empty.
  useEffect(() => {
    if (result && result.items.length === 0 && result.total > 0 && result.page > pageCount) {
      const next = new URLSearchParams(params);
      next.set('page', String(pageCount));
      setParams(next, { replace: true });
    }
  }, [result, pageCount, params, setParams]);

  return (
    <section className={styles.page} aria-labelledby="notifications-heading">
      <div className={styles.header}>
        <h1 id="notifications-heading" className={styles.title}>
          Notifications
        </h1>
        <Link to="/settings/notifications" className={styles.headerLink}>
          Notification settings
        </Link>
      </div>

      <div className={styles.filters}>
        <label className={styles.filter}>
          <span>Show</span>
          <select value={read} onChange={(e) => setFilter('read', e.target.value)}>
            <option value="">All</option>
            <option value="false">Unread</option>
            <option value="true">Read</option>
          </select>
        </label>
        {projects.length > 0 && (
          <label className={styles.filter}>
            <span>Project</span>
            <select value={projectId} onChange={(e) => setFilter('projectId', e.target.value)}>
              <option value="">All projects</option>
              {projects.map((p) => (
                <option key={p.projectId} value={p.projectId}>
                  {p.name}
                </option>
              ))}
            </select>
          </label>
        )}
        {taskId && (
          <button type="button" className={styles.chip} onClick={() => setFilter('taskId', '')}>
            Task #{taskId} only ✕
          </button>
        )}
      </div>

      <ErrorBanner error={loadError} onRetry={load} />
      <ErrorBanner error={saveError} />

      {result === null ? (
        !loadError && <p className="muted">Loading notifications…</p>
      ) : result.items.length === 0 ? (
        <p className={styles.empty}>{filtered ? 'No notifications match these filters.' : 'You have no notifications.'}</p>
      ) : (
        <ul className={styles.list}>
          {result.items.map((n) => {
            const target = targetOf(n);
            const projectName = projects.find((p) => p.projectId === n.projectId)?.name;
            return (
              <li key={n.notifId} className={n.isRead ? styles.item : `${styles.item} ${styles.unread}`}>
                <div className={styles.body}>
                  <p className={styles.message}>{n.message}</p>
                  <p className={styles.meta}>
                    {!n.isRead && <span className={styles.newBadge}>Unread</span>}
                    <span>{typeLabel(n.notifType)}</span>
                    {projectName && <span>{projectName}</span>}
                    <time dateTime={n.createdAt}>{formatWhen(n.createdAt)}</time>
                  </p>
                </div>
                <div className={styles.actions}>
                  {target && (
                    <Link to={target.to} className={styles.openLink} onClick={() => handleOpen(n)}>
                      {target.label}
                    </Link>
                  )}
                  {n.taskId !== null && !taskId && (
                    <button type="button" className={styles.textButton} onClick={() => setFilter('taskId', String(n.taskId))}>
                      Only this task
                    </button>
                  )}
                  <button
                    type="button"
                    className={styles.textButton}
                    disabled={savingId === n.notifId}
                    onClick={() => markRead(n, !n.isRead)}
                  >
                    {n.isRead ? 'Mark unread' : 'Mark read'}
                  </button>
                </div>
              </li>
            );
          })}
        </ul>
      )}

      {result && pageCount > 1 && (
        <nav className={styles.pager} aria-label="Pages">
          <button type="button" className={styles.textButton} disabled={page <= 1} onClick={() => setFilter('page', String(page - 1))}>
            Previous
          </button>
          <span className="muted">
            Page {page} of {pageCount}
          </span>
          <button
            type="button"
            className={styles.textButton}
            disabled={page >= pageCount}
            onClick={() => setFilter('page', String(page + 1))}
          >
            Next
          </button>
        </nav>
      )}
    </section>
  );
}

// ---------------------------------------------------------------------------
// Settings (/settings/notifications)
// ---------------------------------------------------------------------------

const LEAD_TIMES: { minutes: number; label: string }[] = [
  { minutes: 30, label: '30 minutes before' },
  { minutes: 60, label: '1 hour before' },
  { minutes: 120, label: '2 hours before' },
  { minutes: 720, label: '12 hours before' },
  { minutes: 2880, label: '2 days before' },
  { minutes: 10080, label: '1 week before' },
];

/** The server sends a Java Duration such as "PT48H" or "PT1H30M"; null means the default. */
export function durationToMinutes(value: string | null): number | null {
  const match = value?.match(/^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$/);
  if (!match) return null;
  return Number(match[1] ?? 0) * 60 + Number(match[2] ?? 0) + Math.floor(Number(match[3] ?? 0) / 60);
}

export function NotificationPreferencesPage() {
  const [loaded, setLoaded] = useState(false);
  const [emailEnabled, setEmailEnabled] = useState(true);
  const [inAppEnabled, setInAppEnabled] = useState(true);
  const [leadMinutes, setLeadMinutes] = useState(''); // '' = default (24 hours)
  const [loadError, setLoadError] = useState<unknown>(null);
  const [saveError, setSaveError] = useState<unknown>(null);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);

  const load = useCallback(async () => {
    setLoadError(null);
    try {
      const prefs = await notificationsApi.getPreferences();
      setEmailEnabled(prefs.emailEnabled);
      setInAppEnabled(prefs.inAppEnabled);
      setLeadMinutes(String(durationToMinutes(prefs.earlyNotifTime) ?? ''));
      setLoaded(true);
    } catch (e) {
      setLoadError(e);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    setSaving(true);
    setSaved(false);
    setSaveError(null);
    try {
      await notificationsApi.updatePreferences({
        emailEnabled,
        inAppEnabled,
        earlyNotifMinutes: leadMinutes ? Number(leadMinutes) : null,
      });
      setSaved(true);
    } catch (e) {
      setSaveError(e);
    } finally {
      setSaving(false);
    }
  }

  function edit<T>(setter: (value: T) => void, value: T) {
    setter(value);
    setSaved(false);
  }

  // A value saved some other way still shows up instead of silently becoming the default.
  const isCustom = leadMinutes !== '' && !LEAD_TIMES.some((t) => String(t.minutes) === leadMinutes);

  return (
    <section className={styles.page} aria-labelledby="settings-heading">
      <div className={styles.header}>
        <h1 id="settings-heading" className={styles.title}>
          Notification settings
        </h1>
        <Link to="/notifications" className={styles.headerLink}>
          Back to notifications
        </Link>
      </div>

      <ErrorBanner error={loadError} onRetry={load} />
      {!loaded ? (
        !loadError && <p className="muted">Loading settings…</p>
      ) : (
        <form className={styles.form} onSubmit={handleSubmit} noValidate>
          <label className={styles.check}>
            <input type="checkbox" checked={inAppEnabled} onChange={(e) => edit(setInAppEnabled, e.target.checked)} />
            <span>In-app notifications</span>
          </label>
          <label className={styles.check}>
            <input type="checkbox" checked={emailEnabled} onChange={(e) => edit(setEmailEnabled, e.target.checked)} />
            <span>Email notifications</span>
          </label>
          <p className={styles.hint}>Account emails (activation, password reset and team invitations) are always sent.</p>

          <label className={styles.filter}>
            <span>Check-in reminder</span>
            <select value={leadMinutes} onChange={(e) => edit(setLeadMinutes, e.target.value)}>
              <option value="">24 hours before (default)</option>
              {LEAD_TIMES.map((t) => (
                <option key={t.minutes} value={t.minutes}>
                  {t.label}
                </option>
              ))}
              {isCustom && <option value={leadMinutes}>{leadMinutes} minutes before</option>}
            </select>
            <FieldError error={saveError} field="earlyNotifMinutes" />
          </label>

          <ErrorBanner error={saveError} />
          <div className={styles.submitRow}>
            <SubmitButton pending={saving} className={styles.primaryButton}>
              Save settings
            </SubmitButton>
            {saved && (
              <span role="status" className="muted">
                Settings saved.
              </span>
            )}
          </div>
        </form>
      )}
    </section>
  );
}
