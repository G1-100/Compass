// Workload and alerts UI. Owner: Liv.
import { useCallback, useEffect, useState, type Dispatch, type FormEvent, type SetStateAction } from 'react';
import { Link } from 'react-router';
import { useNumberParam } from '../../App';
import { ApiError } from '../../api/client';
import type { Alert, AlertStatus, AlertType, Availability, MemberWorkload, Severity, WorkloadFlag, WorkloadResult } from '../../api/types';
import { workloadApi } from '../../api/workload';
import './workload.css';

// ---- shared helpers ---------------------------------------------------------

type LoadState<T> = { status: 'loading' } | { status: 'error'; message: string } | { status: 'ready'; data: T };

function messageFor(err: unknown): string {
  if (err instanceof ApiError) {
    return err.code === 'NOT_IMPLEMENTED' ? 'This feature is not available yet.' : err.message;
  }
  return 'Something went wrong. Please try again.';
}

/** Runs `load` on mount and whenever it changes (memoize it with useCallback). `reload` runs it again. */
function useLoad<T>(load: () => Promise<T>): {
  state: LoadState<T>;
  setState: Dispatch<SetStateAction<LoadState<T>>>;
  reload: () => void;
} {
  const [state, setState] = useState<LoadState<T>>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false; // ignore answers that arrive after the inputs changed or the page closed
    setState({ status: 'loading' });
    load().then(
      (data) => {
        if (!cancelled) setState({ status: 'ready', data });
      },
      (err: unknown) => {
        if (!cancelled) setState({ status: 'error', message: messageFor(err) });
      },
    );
    return () => {
      cancelled = true;
    };
  }, [load, attempt]);

  const reload = useCallback(() => setAttempt((n) => n + 1), []);
  return { state, setState, reload };
}

function ErrorBanner({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div className="error-banner wl-banner-space" role="alert">
      <span>{message}</span>
      {onRetry && (
        <button type="button" className="wl-button" onClick={onRetry}>
          Try again
        </button>
      )}
    </div>
  );
}

const percent = (share: number) => `${Math.round(share * 100)}%`;
const clampPercent = (share: number) => Math.min(100, Math.max(0, share * 100));
const points = (value: number) => String(Number(value.toFixed(1)));

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { month: 'short', day: 'numeric', year: 'numeric', hour: 'numeric', minute: '2-digit' });
}

// ---- Workload panel (embedded in the dashboard for leads) -------------------

const FLAG_LABEL: Record<WorkloadFlag, string> = {
  OVERLOAD: 'Overloaded',
  AVAILABLE_CAPACITY: 'Has capacity',
  BALANCED: 'Balanced',
};
const FLAG_CLASS: Record<WorkloadFlag, string> = {
  OVERLOAD: 'overload',
  AVAILABLE_CAPACITY: 'capacity',
  BALANCED: 'balanced',
};

/**
 * Embedded in the dashboard. Leads see the whole team (scope "team"); members see only their own row
 * (scope "mine"), which reconciles the HLR (members see their workload) with the Detailed Design
 * (only leads see the team's workload and alerts).
 */
export function WorkloadPanel({ projectId, scope = 'team' }: { projectId: number; scope?: 'team' | 'mine' }) {
  const mine = scope === 'mine';
  const load = useCallback(() => (mine ? workloadApi.mine(projectId) : workloadApi.get(projectId)), [projectId, mine]);
  const { state, reload } = useLoad<WorkloadResult>(load);

  return (
    <section className="wl-panel" aria-labelledby="wl-panel-title">
      <div className="wl-header">
        <div>
          <h2 id="wl-panel-title">{mine ? 'My workload' : 'Workload'}</h2>
          <p className="muted wl-lead">
            {mine
              ? "Your share of the team's open effort, compared with your share of the team's available hours."
              : "Each person's share of the open effort, compared with their share of the team's available hours."}
          </p>
        </div>
        <div className="wl-actions">
          {mine ? (
            <Link className="wl-link" to={`/projects/${projectId}/availability`}>
              Update availability
            </Link>
          ) : (
            <Link className="wl-link" to={`/projects/${projectId}/alerts`}>
              View alerts
            </Link>
          )}
          <button type="button" className="wl-button" onClick={reload} disabled={state.status === 'loading'}>
            Refresh
          </button>
        </div>
      </div>

      {state.status === 'loading' && <p className="muted">Loading workload…</p>}
      {state.status === 'error' && <ErrorBanner message={state.message} onRetry={reload} />}
      {state.status === 'ready' && <WorkloadBody result={state.data} projectId={projectId} mine={mine} />}
    </section>
  );
}

function WorkloadBody({ result, projectId, mine }: { result: WorkloadResult; projectId: number; mine: boolean }) {
  if (result.insufficientData) {
    return (
      <div className="wl-empty">
        <strong>Not enough information to compare workloads yet.</strong>
        <p className="muted">
          This needs at least one open task with an assignee, and hours per week reported by at least one team member.{' '}
          <Link className="wl-link" to={`/projects/${projectId}/availability`}>
            Report your availability
          </Link>
        </p>
      </div>
    );
  }

  if (result.members.length === 0) {
    return (
      <div className="wl-empty">
        <strong>{mine ? 'Nothing to show for you yet.' : 'No team members to show.'}</strong>
        <p className="muted">
          {mine
            ? 'You appear here once you have assigned tasks or have reported your availability.'
            : 'Members appear here once they have assigned tasks or reported their availability.'}
        </p>
      </div>
    );
  }

  // Most over-assigned first, so the people who need attention are at the top.
  const members = [...result.members].sort((a, b) => b.assignedShare - b.expectedShare - (a.assignedShare - a.expectedShare));

  return (
    <>
      <div className="wl-scroll">
        <table className="wl-table">
          <thead>
            <tr>
              <th scope="col">Member</th>
              <th scope="col">Effort compared with hours</th>
              <th scope="col">Assigned</th>
              <th scope="col">Expected</th>
              <th scope="col">Status</th>
            </tr>
          </thead>
          <tbody>
            {members.map((m) => (
              <MemberRow key={m.userId} member={m} />
            ))}
          </tbody>
        </table>
      </div>
      <p className="wl-legend muted">
        <span>
          <i className="wl-swatch-fill" aria-hidden="true" /> Share of open effort assigned
        </span>
        <span>
          <i className="wl-swatch-tick" aria-hidden="true" /> Share of available hours
        </span>
      </p>
    </>
  );
}

function MemberRow({ member }: { member: MemberWorkload }) {
  const fillClass = member.flag === 'OVERLOAD' ? ' wl-fill--overload' : member.flag === 'AVAILABLE_CAPACITY' ? ' wl-fill--capacity' : '';
  const name = member.displayName ?? `User ${member.userId}`;

  return (
    <tr>
      <th scope="row">{name}</th>
      <td>
        <div
          className="wl-track"
          role="img"
          aria-label={`${name}: ${percent(member.assignedShare)} of open effort assigned, ${percent(member.expectedShare)} of available hours`}
        >
          <div className={`wl-fill${fillClass}`} style={{ width: `${clampPercent(member.assignedShare)}%` }} />
          <div className="wl-tick" style={{ left: `${clampPercent(member.expectedShare)}%` }} />
        </div>
      </td>
      <td className="wl-num">
        {percent(member.assignedShare)} ({points(member.assignedPoints)} pts)
      </td>
      <td className="wl-num">{percent(member.expectedShare)}</td>
      <td>
        <span className={`wl-badge wl-badge--${FLAG_CLASS[member.flag]}`}>{FLAG_LABEL[member.flag]}</span>
      </td>
    </tr>
  );
}

// ---- My availability --------------------------------------------------------

const MAX_HOURS = 80;

function validateHours(raw: string): string | null {
  const trimmed = raw.trim();
  if (trimmed === '') return 'Enter your hours per week.';
  const value = Number(trimmed);
  if (!Number.isFinite(value)) return 'Enter a number.';
  if (value < 0 || value > MAX_HOURS) return `Hours per week must be between 0 and ${MAX_HOURS}.`;
  return null;
}

export function AvailabilityPage() {
  const projectId = useNumberParam('projectId');
  const [hours, setHours] = useState('');
  const [overloaded, setOverloaded] = useState(false);
  const [hoursError, setHoursError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState<Availability | null>(null);

  async function onSubmit(event: FormEvent) {
    event.preventDefault();
    setSaved(null);
    setFormError(null);

    const problem = validateHours(hours);
    setHoursError(problem);
    if (problem) return;

    setSaving(true);
    try {
      setSaved(await workloadApi.reportAvailability(projectId, Number(hours.trim()), overloaded));
    } catch (err) {
      if (err instanceof ApiError && err.fields.hoursPerWeek) {
        setHoursError(err.fields.hoursPerWeek);
      } else {
        setFormError(messageFor(err));
      }
    } finally {
      setSaving(false);
    }
  }

  return (
    <section className="wl-page" aria-labelledby="wl-availability-title">
      <h1 id="wl-availability-title">My availability</h1>
      <p className="muted wl-lead">
        Tell your lead how many hours a week you can give this project. Leads compare these hours with the work assigned to each person.
      </p>

      {formError && <ErrorBanner message={formError} />}

      <form className="wl-form" onSubmit={onSubmit} noValidate>
        <div className="wl-field">
          <label htmlFor="wl-hours">Hours per week</label>
          <input
            id="wl-hours"
            className="wl-input"
            type="number"
            inputMode="decimal"
            min={0}
            max={MAX_HOURS}
            step="0.5"
            value={hours}
            onChange={(e) => setHours(e.target.value)}
            aria-invalid={hoursError ? true : undefined}
            aria-describedby={hoursError ? 'wl-hours-error' : 'wl-hours-hint'}
            disabled={saving}
          />
          {hoursError ? (
            <span id="wl-hours-error" className="field-error">
              {hoursError}
            </span>
          ) : (
            <span id="wl-hours-hint" className="muted wl-hint">
              Between 0 and {MAX_HOURS}, rounded to one decimal place.
            </span>
          )}
        </div>

        <div className="wl-checkbox">
          <input id="wl-overloaded" type="checkbox" checked={overloaded} onChange={(e) => setOverloaded(e.target.checked)} disabled={saving} />
          <label htmlFor="wl-overloaded">I am overloaded</label>
          <span className="muted wl-hint">Your lead sees you flagged as overloaded in the workload view.</span>
        </div>

        <div>
          <button type="submit" className="wl-button wl-button--primary" disabled={saving}>
            {saving ? 'Saving…' : 'Save availability'}
          </button>
          <p className="muted wl-hint">Saving replaces your earlier answer for this project.</p>
        </div>
      </form>

      {saved && (
        <p className="wl-success" role="status">
          Availability saved: {points(saved.hoursPerWeek)} hours per week{saved.reportsOverload ? ', marked as overloaded' : ''}.
        </p>
      )}
    </section>
  );
}

// ---- Workload alerts --------------------------------------------------------

type StatusFilter = AlertStatus | 'ALL';

const FILTERS: { value: StatusFilter; label: string }[] = [
  { value: 'OPEN', label: 'Open' },
  { value: 'ACKNOWLEDGED', label: 'Acknowledged' },
  { value: 'RESOLVED', label: 'Resolved' },
  { value: 'ALL', label: 'All' },
];

const TYPE_LABEL: Record<AlertType, string> = {
  OVERLOAD: 'Overload',
  AVAILABLE_CAPACITY: 'Available capacity',
  WORKLOAD_DRIFT: 'Workload drift',
  LATE_RISK: 'Late risk',
};

const SEVERITY_LABEL: Record<Severity, string> = { LOW: 'Low', MEDIUM: 'Medium', HIGH: 'High' };

export function AlertsPage() {
  const projectId = useNumberParam('projectId');
  const [filter, setFilter] = useState<StatusFilter>('OPEN');
  const [notice, setNotice] = useState<string | null>(null);

  const load = useCallback(() => workloadApi.alerts(projectId, filter === 'ALL' ? undefined : filter), [projectId, filter]);
  const { state, setState, reload } = useLoad<Alert[]>(load);

  function chooseFilter(next: StatusFilter) {
    setNotice(null);
    setFilter(next);
  }

  /** Swap in the updated alert, or drop it if it no longer matches the selected status. */
  function onUpdated(updated: Alert) {
    setState((prev) => {
      if (prev.status !== 'ready') return prev;
      const stillMatches = filter === 'ALL' || updated.status === filter;
      const data = stillMatches ? prev.data.map((a) => (a.alertId === updated.alertId ? updated : a)) : prev.data.filter((a) => a.alertId !== updated.alertId);
      return { status: 'ready', data };
    });
  }

  function onStale() {
    setNotice('That alert was already resolved or removed. The list has been refreshed.');
    reload();
  }

  const filterLabel = FILTERS.find((f) => f.value === filter)?.label.toLowerCase() ?? '';

  return (
    <section className="wl-page" aria-labelledby="wl-alerts-title">
      <h1 id="wl-alerts-title">Workload alerts</h1>
      <p className="muted wl-lead">Overloaded or underused teammates, drifting work, and tasks at risk of running late.</p>

      <div className="wl-filters" role="group" aria-label="Filter alerts by status">
        {FILTERS.map((f) => (
          <button key={f.value} type="button" className="wl-button" aria-pressed={filter === f.value} onClick={() => chooseFilter(f.value)}>
            {f.label}
          </button>
        ))}
      </div>

      {notice && (
        <p className="wl-notice" role="status">
          {notice}
        </p>
      )}

      {state.status === 'loading' && <p className="muted">Loading alerts…</p>}
      {state.status === 'error' && <ErrorBanner message={state.message} onRetry={reload} />}

      {state.status === 'ready' && state.data.length === 0 && (
        <div className="wl-empty">
          <strong>{filter === 'ALL' ? 'No alerts yet.' : `No ${filterLabel} alerts.`}</strong>
          <p className="muted">Alerts appear here when someone is overloaded or has spare capacity, goes quiet while work is due, or a task is at risk of running late.</p>
        </div>
      )}

      {state.status === 'ready' && state.data.length > 0 && (
        <ul className="wl-alerts">
          {state.data.map((alert) => (
            <AlertRow key={alert.alertId} alert={alert} projectId={projectId} onUpdated={onUpdated} onStale={onStale} />
          ))}
        </ul>
      )}
    </section>
  );
}

function AlertRow({
  alert,
  projectId,
  onUpdated,
  onStale,
}: {
  alert: Alert;
  projectId: number;
  onUpdated: (updated: Alert) => void;
  onStale: () => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function change(status: 'ACKNOWLEDGED' | 'RESOLVED') {
    setBusy(true);
    setError(null);
    try {
      onUpdated(await workloadApi.updateAlert(projectId, alert.alertId, status));
    } catch (err) {
      // Someone else resolved it first (409) or it is gone (404): refresh instead of showing a stale row.
      if (err instanceof ApiError && (err.code === 'INVALID_STATE' || err.code === 'NOT_FOUND')) {
        onStale();
      } else {
        setError(messageFor(err));
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <li className="wl-alert">
      <div className="wl-alert-head">
        <span className="wl-alert-type">{TYPE_LABEL[alert.alertType]}</span>
        <span className={`wl-badge wl-badge--${alert.severity.toLowerCase()}`}>{SEVERITY_LABEL[alert.severity]} severity</span>
      </div>

      <p className="wl-alert-reason">{alert.reason}</p>

      <div className="wl-alert-meta muted">
        <span>Raised {formatTime(alert.createdAt)}</span>
        {alert.status === 'ACKNOWLEDGED' && alert.acknowledgedAt && <span>Acknowledged {formatTime(alert.acknowledgedAt)}</span>}
        {alert.status === 'RESOLVED' && alert.resolvedAt && <span>Resolved {formatTime(alert.resolvedAt)}</span>}
        <span>Rule version {alert.ruleVersion}</span>
        {alert.taskId !== null && (
          <Link className="wl-link" to={`/tasks/${alert.taskId}`}>
            View task
          </Link>
        )}
      </div>

      {error && (
        <div className="error-banner" role="alert">
          {error}
        </div>
      )}

      {alert.status !== 'RESOLVED' && (
        <div className="wl-alert-actions">
          {alert.status === 'OPEN' && (
            <button type="button" className="wl-button" onClick={() => change('ACKNOWLEDGED')} disabled={busy}>
              Acknowledge
            </button>
          )}
          <button type="button" className="wl-button" onClick={() => change('RESOLVED')} disabled={busy}>
            Resolve
          </button>
        </div>
      )}
    </li>
  );
}