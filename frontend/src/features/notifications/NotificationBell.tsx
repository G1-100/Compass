// "Notifications" link in the top bar with the unread badge. Owner: Raegen.
import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { notificationsApi } from '../../api/notifications';
import styles from './Notifications.module.css';

export const POLL_MS = 60_000;
/**
 * Every API call renews the 30-minute session, so polling stops once the user goes idle.
 * Otherwise an open tab would never sign out.
 */
export const IDLE_MS = 2 * 60_000;

const CHANGED_EVENT = 'compass:notifications-changed';
const ACTIVITY_EVENTS = ['pointerdown', 'keydown', 'scroll'] as const;

/** Call after marking something read or unread so the badge updates immediately. */
export function announceNotificationsChanged() {
  window.dispatchEvent(new Event(CHANGED_EVENT));
}

export function NotificationBell() {
  const [count, setCount] = useState(0);

  useEffect(() => {
    let cancelled = false;
    let lastActivity = Date.now();
    let paused = false;

    async function refresh() {
      try {
        const result = await notificationsApi.unreadCount();
        if (!cancelled) setCount(result.count);
      } catch {
        // Keep the last known count; the Notifications page reports errors.
      }
    }

    function onActivity() {
      lastActivity = Date.now();
      if (paused && !document.hidden) {
        paused = false;
        void refresh();
      }
    }

    function onVisibilityChange() {
      if (!document.hidden) onActivity();
    }

    void refresh();
    const timer = window.setInterval(() => {
      if (document.hidden || Date.now() - lastActivity >= IDLE_MS) {
        paused = true;
        return;
      }
      void refresh();
    }, POLL_MS);

    ACTIVITY_EVENTS.forEach((name) => window.addEventListener(name, onActivity, true));
    document.addEventListener('visibilitychange', onVisibilityChange);
    window.addEventListener(CHANGED_EVENT, refresh);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
      ACTIVITY_EVENTS.forEach((name) => window.removeEventListener(name, onActivity, true));
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener(CHANGED_EVENT, refresh);
    };
  }, []);

  return (
    <Link to="/notifications" className={styles.bell} aria-label={count > 0 ? `Notifications, ${count} unread` : 'Notifications'}>
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="M6 16.5V11a6 6 0 0 1 12 0v5.5l1.5 1.5h-15z" />
        <path d="M10 20a2 2 0 0 0 4 0" />
      </svg>
      {count > 0 && (
        <span className={styles.bellBadge} aria-hidden="true">
          {count > 99 ? '99+' : count}
        </span>
      )}
    </Link>
  );
}
