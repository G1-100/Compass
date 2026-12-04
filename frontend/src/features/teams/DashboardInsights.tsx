// Dashboard panels for check-in completion, alerts and notifications, project activity over time,
// and the lead's "Notify team" form (HLR dashboard and lead-notification requirements).
import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';
import { ApiError } from '../../api/client';
import { notificationsApi } from '../../api/notifications';
import type { ActivityItem, CheckinStatusSummary, DashboardView, MemberAssignment } from '../../api/types';
import styles from './DashboardPage.module.css';

const MESSAGE_LIMIT = 1000;

function formatDateTime(iso: string): string {
  return new Date(iso).toLocaleString(undefined, {
    weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit',
  });
}

function completion(c: CheckinStatusSummary): string {
  return `${c.updatesSubmitted} of ${c.memberCount} ${c.memberCount === 1 ? 'member' : 'members'} submitted an update`;
}

function CheckinLine({ label, checkin }: { label: string; checkin: CheckinStatusSummary }) {
  const percent = checkin.memberCount === 0 ? 0 : (100 * checkin.updatesSubmitted) / checkin.memberCount;
  return (
    <div className={styles.insightBlock}>
      <h3>{label}</h3>
      <p>
        <Link to={`/checkins/${checkin.checkinId}`}>
          <time dateTime={checkin.scheduledAt}>{formatDateTime(checkin.scheduledAt)}</time>
        </Link>
        {checkin.status === 'COMPLETED' && ' — Completed'}
      </p>
      <p>{completion(checkin)}</p>
      <progress aria-label={`${label} completion`} max={100} value={percent}>
        {Math.round(percent)}%
      </progress>
      <p className={styles.insightNote}>
        {checkin.submittedByMe ? 'You have submitted your update.' : 'You have not submitted an update yet.'}
      </p>
    </div>
  );
}

export function CheckinCompletionPanel({ dashboard }: { dashboard: DashboardView }) {
  const { nextCheckin, lastCheckin, project } = dashboard;
  return (
    <section className={styles.panel} aria-labelledby="dashboard-checkins-title">
      <h2 id="dashboard-checkins-title">Check-ins</h2>
      {!nextCheckin && !lastCheckin && <p>No check-ins scheduled yet.</p>}
      {nextCheckin && <CheckinLine label="Next check-in" checkin={nextCheckin} />}
      {lastCheckin && <CheckinLine label="Last check-in" checkin={lastCheckin} />}
      <Link to={`/teams/${project.teamId}/checkins`}>View check-ins</Link>
    </section>
  );
}

export function AlertsSummaryPanel({ dashboard }: { dashboard: DashboardView }) {
  const { unreadNotifications, openAlerts, project } = dashboard;
  return (
    <section className={styles.panel} aria-labelledby="dashboard-alerts-title">
      <h2 id="dashboard-alerts-title">Alerts and notifications</h2>
      <p>
        {unreadNotifications === 0
          ? 'No unread notifications for this project.'
          : `${unreadNotifications} unread ${unreadNotifications === 1 ? 'notification' : 'notifications'} for this project.`}{' '}
        <Link to={`/notifications?projectId=${project.projectId}`}>View notifications</Link>
      </p>
      {openAlerts !== null && (
        <p>
          {openAlerts === 0
            ? 'No open workload alerts.'
            : `${openAlerts} open workload ${openAlerts === 1 ? 'alert' : 'alerts'}.`}{' '}
          <Link to={`/projects/${project.projectId}/alerts`}>Review alerts</Link>
        </p>
      )}
    </section>
  );
}

const ACTIVITY_LABEL: Record<string, string> = {
  TASK_CREATED: 'created',
  TASK_EDITED: 'edited',
  STATUS_CHANGED: 'changed the status of',
  ASSIGNEES_CHANGED: 'changed the assignees of',
  COMMENT_ADDED: 'commented on',
  SUGGESTION_SUBMITTED: 'suggested',
  SUGGESTION_APPROVED: 'approved',
  SUGGESTION_REJECTED: 'rejected',
  TASK_MOVED_TO_SPRINT: 'moved into a sprint:',
  TASK_MOVED_TO_NEXT_SPRINT: 'carried over',
  TASK_RETURNED_TO_BACKLOG: 'returned to the backlog:',
  SPRINT_STARTED: 'started a sprint',
  SPRINT_COMPLETED: 'completed a sprint',
  TASK_DELETED: 'deleted a task',
};

function describe(item: ActivityItem): string {
  const verb = ACTIVITY_LABEL[item.activityType] ?? item.activityType.toLowerCase().replaceAll('_', ' ');
  return `${item.actorName ?? 'Someone'} ${verb}`;
}

function shortDate(localDate: string): string {
  const [y, m, d] = localDate.split('-').map(Number);
  return new Date(y, m - 1, d).toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
}

export function ActivityPanel({ dashboard }: { dashboard: DashboardView }) {
  const weeks = dashboard.activityByWeek;
  const max = Math.max(1, ...weeks.map((w) => w.entries));
  const total = weeks.reduce((sum, w) => sum + w.entries, 0);
  return (
    <section className={styles.panel} aria-labelledby="dashboard-activity-title">
      <h2 id="dashboard-activity-title">Activity</h2>
      <p>
        {total === 0
          ? `No activity in the last ${weeks.length} weeks.`
          : `${total} ${total === 1 ? 'change' : 'changes'} in the last ${weeks.length} weeks.`}
      </p>
      {weeks.length > 0 && (
        <table className={styles.activityChart} aria-label="Activity per week">
          <tbody>
            <tr>
              {weeks.map((w) => (
                <td key={w.weekStart} title={`Week of ${shortDate(w.weekStart)}: ${w.entries}`}>
                  <span className={styles.activityCount}>{w.entries}</span>
                  <span className={styles.activityBar} style={{ height: `${(w.entries / max) * 100}%` }} />
                </td>
              ))}
            </tr>
          </tbody>
          <tfoot>
            <tr>
              {weeks.map((w) => (
                <th key={w.weekStart} scope="col">{shortDate(w.weekStart)}</th>
              ))}
            </tr>
          </tfoot>
        </table>
      )}
      {dashboard.recentActivity.length > 0 && (
        <>
          <h3>Recent changes</h3>
          <ul>
            {dashboard.recentActivity.map((item) => (
              <li key={item.activityId}>
                {describe(item)}{' '}
                {item.taskId !== null && item.taskTitle && <Link to={`/tasks/${item.taskId}`}>{item.taskTitle}</Link>}
                {' — '}
                <time dateTime={item.at}>{formatDateTime(item.at)}</time>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}

/** Lead-only form: send a custom notification to the whole team or chosen members. */
export function NotifyTeamPanel({ projectId, members }: { projectId: number; members: MemberAssignment[] }) {
  const [message, setMessage] = useState('');
  const [everyone, setEveryone] = useState(true);
  const [chosen, setChosen] = useState<number[]>([]);
  const [alsoEmail, setAlsoEmail] = useState(false);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState('');
  const [sent, setSent] = useState('');

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (sending) return;
    const text = message.trim();
    setSent('');
    if (!text) return setError('Enter a message.');
    if (text.length > MESSAGE_LIMIT) return setError(`Messages can be at most ${MESSAGE_LIMIT} characters.`);
    if (!everyone && chosen.length === 0) return setError('Choose at least one member, or send to everyone.');
    setError('');
    setSending(true);
    try {
      await notificationsApi.sendCustom(projectId, { message: text, recipientUserIds: everyone ? [] : chosen, alsoEmail });
      setMessage('');
      setChosen([]);
      setSent(everyone ? 'Sent to the whole team.' : `Sent to ${chosen.length} ${chosen.length === 1 ? 'member' : 'members'}.`);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Something went wrong. Please try again.');
    } finally {
      setSending(false);
    }
  }

  function toggle(userId: number) {
    setChosen((current) => (current.includes(userId) ? current.filter((id) => id !== userId) : [...current, userId]));
  }

  return (
    <section className={styles.panel} aria-labelledby="dashboard-notify-title">
      <h2 id="dashboard-notify-title">Notify team</h2>
      <form onSubmit={submit} className={styles.notifyForm} noValidate>
        <label htmlFor="notify-message">Message</label>
        <textarea
          id="notify-message"
          rows={3}
          value={message}
          maxLength={MESSAGE_LIMIT}
          onChange={(e) => setMessage(e.target.value)}
        />
        <fieldset>
          <legend>Send to</legend>
          <label>
            <input type="radio" name="notify-to" checked={everyone} onChange={() => setEveryone(true)} /> Everyone on the team
          </label>
          <label>
            <input type="radio" name="notify-to" checked={!everyone} onChange={() => setEveryone(false)} /> Chosen members
          </label>
          {!everyone && (
            <div className={styles.notifyMembers}>
              {members.map((m) => (
                <label key={m.userId}>
                  <input type="checkbox" checked={chosen.includes(m.userId)} onChange={() => toggle(m.userId)} /> {m.displayName}
                </label>
              ))}
            </div>
          )}
        </fieldset>
        <label>
          <input type="checkbox" checked={alsoEmail} onChange={(e) => setAlsoEmail(e.target.checked)} /> Also send by email
        </label>
        {error && <p role="alert" className={styles.notifyError}>{error}</p>}
        {sent && <p role="status">{sent}</p>}
        <button type="submit" disabled={sending}>{sending ? 'Sending…' : 'Send notification'}</button>
      </form>
    </section>
  );
}
