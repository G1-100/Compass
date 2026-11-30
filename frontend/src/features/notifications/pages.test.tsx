import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { notificationsApi } from '../../api/notifications';
import { projectsApi } from '../../api/projects';
import type { Notification } from '../../api/types';
import { announceNotificationsChanged, IDLE_MS, NotificationBell, POLL_MS } from './NotificationBell';
import { durationToMinutes, NotificationPreferencesPage, NotificationsPage } from './pages';

vi.mock('../../api/notifications', () => ({
  notificationsApi: {
    list: vi.fn(),
    unreadCount: vi.fn(),
    markRead: vi.fn(),
    getPreferences: vi.fn(),
    updatePreferences: vi.fn(),
  },
}));
vi.mock('../../api/projects', () => ({ projectsApi: { search: vi.fn() } }));
const api = vi.mocked(notificationsApi);
const projects = vi.mocked(projectsApi);

const notification = (over: Partial<Notification> = {}): Notification => ({
  notifId: 1,
  userId: 3,
  notifType: 'TASK_ASSIGNED',
  projectId: 7,
  taskId: 9,
  message: 'You were assigned a task.',
  isRead: false,
  readAt: null,
  emailSentAt: null,
  createdAt: '2026-11-28T10:00:00Z',
  ...over,
});
const pageOf = (items: Notification[], total = items.length) => ({ items, page: 1, pageSize: 25, total });

const renderAt = (url: string, element: React.ReactNode) => render(<MemoryRouter initialEntries={[url]}>{element}</MemoryRouter>);

beforeEach(() => {
  vi.resetAllMocks();
  projects.search.mockResolvedValue([]);
});

describe('NotificationsPage', () => {
  it('links to the task and applies the filters from the URL', async () => {
    api.list.mockResolvedValue(pageOf([notification()]));
    renderAt('/notifications?read=false&taskId=9', <NotificationsPage />);

    expect(await screen.findByText('You were assigned a task.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open task' })).toHaveAttribute('href', '/tasks/9');
    expect(api.list).toHaveBeenCalledWith({ read: false, projectId: undefined, taskId: 9, page: 1 });
  });

  it('marks a notification read and reloads', async () => {
    api.list
      .mockResolvedValueOnce(pageOf([notification()]))
      .mockResolvedValueOnce(pageOf([notification({ isRead: true })]));
    api.markRead.mockResolvedValue(notification({ isRead: true }));
    renderAt('/notifications', <NotificationsPage />);

    fireEvent.click(await screen.findByRole('button', { name: 'Mark read' }));

    expect(await screen.findByRole('button', { name: 'Mark unread' })).toBeInTheDocument();
    expect(api.markRead).toHaveBeenCalledWith(1, true);
  });

  it('reloads with the chosen read filter', async () => {
    api.list.mockResolvedValue(pageOf([]));
    renderAt('/notifications', <NotificationsPage />);
    await screen.findByText('You have no notifications.');

    fireEvent.change(screen.getByLabelText('Show'), { target: { value: 'true' } });

    expect(await screen.findByText('No notifications match these filters.')).toBeInTheDocument();
    expect(api.list).toHaveBeenLastCalledWith({ read: true, projectId: undefined, taskId: undefined, page: 1 });
  });

  it('offers Retry on a connection problem', async () => {
    api.list
      .mockRejectedValueOnce(new ApiError(0, 'TIMEOUT', 'Connection problem, try again'))
      .mockResolvedValueOnce(pageOf([notification()]));
    renderAt('/notifications', <NotificationsPage />);

    fireEvent.click(await screen.findByRole('button', { name: 'Retry' }));

    expect(await screen.findByText('You were assigned a task.')).toBeInTheDocument();
  });
});

describe('NotificationPreferencesPage', () => {
  it('shows the saved preferences and sends changes', async () => {
    api.getPreferences.mockResolvedValue({ userId: 3, emailEnabled: true, inAppEnabled: true, earlyNotifTime: 'PT2H' });
    api.updatePreferences.mockResolvedValue({ userId: 3, emailEnabled: false, inAppEnabled: true, earlyNotifTime: 'PT2H' });
    renderAt('/settings/notifications', <NotificationPreferencesPage />);

    fireEvent.click(await screen.findByLabelText('Email notifications'));
    expect(screen.getByLabelText('Check-in reminder')).toHaveValue('120');
    fireEvent.click(screen.getByRole('button', { name: 'Save settings' }));

    expect(await screen.findByText('Settings saved.')).toBeInTheDocument();
    expect(api.updatePreferences).toHaveBeenCalledWith({ emailEnabled: false, inAppEnabled: true, earlyNotifMinutes: 120 });
  });

  it('keeps the form and shows the field message when saving fails', async () => {
    api.getPreferences.mockResolvedValue({ userId: 3, emailEnabled: true, inAppEnabled: true, earlyNotifTime: null });
    api.updatePreferences.mockRejectedValue(
      new ApiError(400, 'VALIDATION_FAILED', 'Some fields need attention.', { earlyNotifMinutes: 'Out of range.' }),
    );
    renderAt('/settings/notifications', <NotificationPreferencesPage />);

    fireEvent.click(await screen.findByLabelText('In-app notifications'));
    fireEvent.click(screen.getByRole('button', { name: 'Save settings' }));

    expect(await screen.findByText('Out of range.')).toBeInTheDocument();
    expect(screen.getByLabelText('In-app notifications')).not.toBeChecked();
  });

  it('reads Java durations', () => {
    expect(durationToMinutes('PT48H')).toBe(2880);
    expect(durationToMinutes('PT1H30M')).toBe(90);
    expect(durationToMinutes(null)).toBeNull();
  });
});

describe('NotificationBell', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('shows the unread count and refreshes when told to', async () => {
    api.unreadCount.mockResolvedValueOnce({ count: 120 }).mockResolvedValueOnce({ count: 0 });
    renderAt('/', <NotificationBell />);

    expect(await screen.findByText('99+')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Notifications, 120 unread' })).toBeInTheDocument();

    act(() => announceNotificationsChanged());

    await waitFor(() => expect(screen.queryByText('99+')).not.toBeInTheDocument());
  });

  it('stops polling while the user is idle, so the session can expire, and resumes on activity', async () => {
    vi.useFakeTimers();
    api.unreadCount.mockResolvedValue({ count: 1 });
    renderAt('/', <NotificationBell />);

    await act(() => vi.advanceTimersByTimeAsync(IDLE_MS + 10 * POLL_MS));
    const callsBeforeIdle = api.unreadCount.mock.calls.length;
    expect(callsBeforeIdle).toBe(2); // on mount, then one poll before the idle cutoff

    await act(async () => {
      fireEvent.keyDown(window, { key: 'a' });
    });
    expect(api.unreadCount).toHaveBeenCalledTimes(callsBeforeIdle + 1);
  });
});
