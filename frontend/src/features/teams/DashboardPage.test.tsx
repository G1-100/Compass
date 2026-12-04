import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router';

import { ApiError } from '../../api/client';
import { projectsApi } from '../../api/projects';
import type { DashboardView, Task } from '../../api/types';
import { DashboardPage } from './pages';

// The lead-only panels have their own API calls and tests; stub them here.
vi.mock('../workload/pages', () => ({
  WorkloadPanel: ({ scope }: { scope?: string }) => (
    <section aria-label={scope === 'mine' ? 'My workload panel' : 'Workload panel'} />
  ),
}));
vi.mock('../guest/pages', () => ({
  GuestLinksPanel: () => <section aria-label="Guest links panel" />,
}));

vi.mock('../../api/projects', () => ({
  projectsApi: {
    dashboard: vi.fn(),
  },
}));

const auth = vi.hoisted(() => ({
  me: { user: { userId: 2 } } as Record<string, unknown>,
}));

vi.mock('../../auth/AuthContext', () => ({
  useAuth: () => ({ me: auth.me }),
}));

const dashboardMock = vi.mocked(projectsApi.dashboard);

function makeTask(overrides: Partial<Task> = {}): Task {
  return {
    taskId: 101,
    projectId: 12,
    sprintId: null,
    title: 'Build login form',
    description: null,
    dueDate: '2026-12-10',
    effort: 'MODERATE',
    status: 'IN_PROGRESS',
    suggestionStatus: null,
    suggestedBy: null,
    createdBy: 2,
    createdAt: '2026-12-01T12:00:00Z',
    updatedAt: '2026-12-01T12:00:00Z',
    version: 1,
    assignees: [
      {
        userId: 2,
        displayName: 'Solomon',
        allocationPercent: null,
      },
    ],
    overdue: false,
    lateRisk: 'UNKNOWN',
    ...overrides,
  };
}

function makeDashboard(): DashboardView {
  return {
    project: {
      projectId: 12,
      teamId: 5,
      name: 'Compass',
      description: 'Student team project management.',
      targetDate: '2026-12-15',
      status: 'ACTIVE',
      archivedAt: null,
      createdBy: 2,
      createdAt: '2026-12-01T12:00:00Z',
      version: 1,
    },

    progressPercent: 37.5,

    teamAssignments: [
      {
        userId: 2,
        displayName: 'Solomon',
        activeTaskCount: 1,
        activePoints: 3,
      },
      {
        userId: 3,
        displayName: 'Alex',
        activeTaskCount: 0,
        activePoints: 0,
      },
    ],

    upcomingDeadlines: [makeTask()],

    milestones: [
      {
        milestone: {
          milestoneId: 21,
          projectId: 12,
          name: 'First demonstration',
          description: 'Demonstrate the core workflow.',
          targetDate: '2026-12-12',
          createdAt: '2026-12-01T12:00:00Z',
          version: 1,
        },
        progress: {
          progressPercent: 50,
          deadlineStatus: 'APPROACHING',
        },
        linkedTaskIds: [101],
      },
    ],

    myTasks: [
      makeTask({
        taskId: 102,
        title: 'Write project tests',
        status: 'DONE',
        dueDate: null,
      }),
    ],

    nextCheckin: null,
    lastCheckin: null,
    unreadNotifications: 0,
    openAlerts: null,
    activityByWeek: [],
    recentActivity: [],
  };
}

function renderDashboard(path = '/projects/12') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route
          path="/projects/:projectId"
          element={<DashboardPage />}
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('DashboardPage', () => {
  beforeEach(() => {
    dashboardMock.mockReset();
    auth.me = { user: { userId: 2 } };
  });

  it('shows the workload and guest link panels to team leads only', async () => {
    dashboardMock.mockResolvedValue(makeDashboard());
    renderDashboard();
    await screen.findByRole('heading', { level: 1, name: 'Compass' });
    expect(screen.queryByRole('region', { name: 'Workload panel' })).not.toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'My workload panel' })).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Guest links panel' })).not.toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Notify team' })).not.toBeInTheDocument();
    cleanup();

    auth.me = {
      user: { userId: 2, systemRole: 'USER' },
      teams: [{ teamId: 5, teamName: 'Team', role: 'LEAD' }],
    };
    renderDashboard();
    await screen.findByRole('heading', { level: 1, name: 'Compass' });
    expect(screen.getByRole('region', { name: 'Workload panel' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Guest links panel' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Notify team' })).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'My workload panel' })).not.toBeInTheDocument();
  });

  it('shows check-in completion, alert counts and weekly activity', async () => {
    const data = makeDashboard();
    data.nextCheckin = {
      checkinId: 40, scheduledAt: '2026-12-08T23:00:00Z', status: 'SCHEDULED', location: 'Leavey',
      updatesSubmitted: 1, memberCount: 4, submittedByMe: false,
    };
    data.lastCheckin = {
      checkinId: 39, scheduledAt: '2026-12-01T23:00:00Z', status: 'COMPLETED', location: null,
      updatesSubmitted: 4, memberCount: 4, submittedByMe: true,
    };
    data.unreadNotifications = 3;
    data.openAlerts = 2;
    data.activityByWeek = [
      { weekStart: '2026-11-23', entries: 0 },
      { weekStart: '2026-11-30', entries: 5 },
    ];
    data.recentActivity = [{
      activityId: 9, at: '2026-12-03T18:00:00Z', actorName: 'Alex', activityType: 'STATUS_CHANGED',
      taskId: 101, taskTitle: 'Build login form', oldValue: 'NOT_STARTED', newValue: 'IN_PROGRESS',
    }];
    dashboardMock.mockResolvedValue(data);
    renderDashboard();

    const checkins = await screen.findByRole('region', { name: 'Check-ins' });
    expect(within(checkins).getByText('1 of 4 members submitted an update')).toBeInTheDocument();
    expect(within(checkins).getByText('4 of 4 members submitted an update')).toBeInTheDocument();
    expect(within(checkins).getByRole('progressbar', { name: 'Next check-in completion' })).toHaveAttribute('value', '25');
    expect(within(checkins).getByText('You have not submitted an update yet.')).toBeInTheDocument();
    expect(within(checkins).getByRole('link', { name: 'View check-ins' })).toHaveAttribute('href', '/teams/5/checkins');

    const alerts = screen.getByRole('region', { name: 'Alerts and notifications' });
    expect(within(alerts).getByText(/3 unread notifications for this project/)).toBeInTheDocument();
    expect(within(alerts).getByText(/2 open workload alerts/)).toBeInTheDocument();

    const activity = screen.getByRole('region', { name: 'Activity' });
    expect(within(activity).getByText('5 changes in the last 2 weeks.')).toBeInTheDocument();
    expect(within(activity).getByText(/Alex changed the status of/)).toBeInTheDocument();
    expect(within(activity).getByRole('link', { name: 'Build login form' })).toHaveAttribute('href', '/tasks/101');
  });

  it('hides the alert count from members', async () => {
    dashboardMock.mockResolvedValue(makeDashboard());
    renderDashboard();
    const alerts = await screen.findByRole('region', { name: 'Alerts and notifications' });
    expect(within(alerts).getByText(/No unread notifications/)).toBeInTheDocument();
    expect(within(alerts).queryByText(/workload alert/)).not.toBeInTheDocument();
  });

  afterEach(() => {
    cleanup();
  });

  it('shows a loading message while the request is pending', () => {
    dashboardMock.mockImplementation(
      () => new Promise<DashboardView>(() => {}),
    );

    renderDashboard();

    expect(
      screen.getByRole('status'),
    ).toHaveTextContent('Loading dashboard');

    expect(dashboardMock).toHaveBeenCalledWith(12);
  });

  it.each(['abc', '0', '-1', '9007199254740992'])(
    'rejects invalid project ID %s without requesting data',
    (projectId) => {
      renderDashboard(`/projects/${projectId}`);

      expect(screen.getByRole('alert')).toHaveTextContent(
        'Invalid project ID.',
      );

      expect(dashboardMock).not.toHaveBeenCalled();
    },
  );

  it('displays project details and navigation links', async () => {
    dashboardMock.mockResolvedValue(makeDashboard());

    renderDashboard();

    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Compass',
      }),
    ).toBeInTheDocument();

    expect(
      screen.getByText('Student team project management.'),
    ).toBeInTheDocument();

    expect(screen.getByText('Active')).toBeInTheDocument();
    expect(screen.getByText('2026-12-15')).toBeInTheDocument();

    expect(
      screen.getByRole('link', { name: 'Back to team' }),
    ).toHaveAttribute('href', '/teams/5');

    const navigation = screen.getByRole('navigation', {
      name: 'Project navigation',
    });

    expect(
      within(navigation).getByRole('link', { name: 'Tasks' }),
    ).toHaveAttribute('href', '/projects/12/tasks');

    expect(
      within(navigation).getByRole('link', { name: 'Sprints' }),
    ).toHaveAttribute('href', '/projects/12/sprints');

    expect(
      within(navigation).getByRole('link', { name: 'Milestones' }),
    ).toHaveAttribute('href', '/projects/12/milestones');
  });

  it('displays all five panels using the returned data', async () => {
    dashboardMock.mockResolvedValue(makeDashboard());

    renderDashboard();

    const progressPanel = await screen.findByRole('region', {
      name: 'Project progress',
    });

    expect(
      within(progressPanel).getByText('37.5% complete'),
    ).toBeInTheDocument();

    expect(
      within(progressPanel).getByRole('progressbar', {
        name: 'Project completion',
      }),
    ).toHaveAttribute('value', '37.5');

    const assignments = screen.getByRole('region', {
      name: 'Team assignments',
    });

    const alexRow = within(assignments).getByRole('row', {
      name: 'Alex 0 0',
    });

    expect(within(alexRow).getAllByRole('cell')).toHaveLength(2);

    const deadlines = screen.getByRole('region', {
      name: 'Upcoming deadlines',
    });

    expect(
      within(deadlines).getByRole('link', {
        name: 'Build login form',
      }),
    ).toHaveAttribute('href', '/tasks/101');

    const milestones = screen.getByRole('region', {
      name: 'Milestones',
    });

    expect(
      within(milestones).getByRole('heading', {
        name: 'First demonstration',
      }),
    ).toBeInTheDocument();

    expect(
      within(milestones).getByText('Approaching'),
    ).toBeInTheDocument();

    expect(
      within(milestones).getByRole('progressbar', {
        name: 'First demonstration completion',
      }),
    ).toHaveAttribute('value', '50');

    const myTasks = screen.getByRole('region', {
      name: 'My tasks',
    });

    expect(
      within(myTasks).getByRole('link', {
        name: 'Write project tests',
      }),
    ).toHaveAttribute('href', '/tasks/102');

    expect(within(myTasks).getByText(/Done/)).toBeInTheDocument();
  });

  it('shows empty states when the dashboard has no entries', async () => {
    const data = makeDashboard();

    data.progressPercent = null;
    data.teamAssignments = [];
    data.upcomingDeadlines = [];
    data.milestones = [];
    data.myTasks = [];

    dashboardMock.mockResolvedValue(data);

    renderDashboard();

    expect(
      await screen.findByText('No tasks yet.'),
    ).toBeInTheDocument();

    expect(
      screen.getByText('No team members to display.'),
    ).toBeInTheDocument();

    expect(
      screen.getByText('No upcoming deadlines in this period.'),
    ).toBeInTheDocument();

    expect(
      screen.getByText('No milestones yet.'),
    ).toBeInTheDocument();

    expect(
      screen.getByText(
        'You have no assigned tasks in this project.',
      ),
    ).toBeInTheDocument();

    expect(
      screen.queryByRole('progressbar', {
        name: 'Project completion',
      }),
    ).not.toBeInTheDocument();
  });

  it('displays zero percent as progress rather than an empty state', async () => {
    const data = makeDashboard();
    data.progressPercent = 0;

    dashboardMock.mockResolvedValue(data);

    renderDashboard();

    const panel = await screen.findByRole('region', {
      name: 'Project progress',
    });

    expect(
      within(panel).getByText('0% complete'),
    ).toBeInTheDocument();

    expect(
      within(panel).getByRole('progressbar'),
    ).toHaveAttribute('value', '0');

    expect(
      within(panel).queryByText('No tasks yet.'),
    ).not.toBeInTheDocument();
  });

  it('shows an archived notice', async () => {
    const data = makeDashboard();
    data.project.archivedAt = '2026-12-03T12:00:00Z';

    dashboardMock.mockResolvedValue(data);

    renderDashboard();

    expect(
      await screen.findByRole('note'),
    ).toHaveTextContent('This project is archived.');

    expect(
      screen.getByRole('link', { name: 'Tasks' }),
    ).toBeInTheDocument();
  });

  it.each([
    [
      403,
      'FORBIDDEN',
      'You do not have permission to view this project.',
    ],
    [
      404,
      'NOT_FOUND',
      'This project could not be found.',
    ],
    [
      0,
      'NETWORK',
      'Could not connect to the server. Please try again.',
    ],
  ] as const)(
    'handles %s errors without displaying project data',
    async (status, code, expectedMessage) => {
      dashboardMock.mockRejectedValue(
        new ApiError(status, code, 'Request failed'),
      );

      renderDashboard();

      expect(
        await screen.findByRole('alert'),
      ).toHaveTextContent(expectedMessage);

      expect(
        screen.queryByRole('heading', { name: 'Compass' }),
      ).not.toBeInTheDocument();

      expect(
        screen.getByRole('button', { name: 'Retry' }),
      ).toBeInTheDocument();
    },
  );

  it('reloads successfully when Retry is clicked', async () => {
    dashboardMock
      .mockRejectedValueOnce(
        new ApiError(0, 'NETWORK', 'Connection failed'),
      )
      .mockResolvedValueOnce(makeDashboard());

    renderDashboard();

    const retryButton = await screen.findByRole('button', {
      name: 'Retry',
    });

    // Use the existing testing-library package; no user-event
    // dependency is required.
    fireEvent.click(retryButton);

    expect(
      await screen.findByRole('heading', {
        name: 'Compass',
      }),
    ).toBeInTheDocument();

    expect(dashboardMock).toHaveBeenCalledTimes(2);
  });

  it('rejects a response belonging to another project', async () => {
    const data = makeDashboard();
    data.project.projectId = 99;
    data.project.name = 'Another project';

    dashboardMock.mockResolvedValue(data);

    renderDashboard();

    expect(
      await screen.findByRole('alert'),
    ).toHaveTextContent(
      'The server returned a different project.',
    );

    expect(
      screen.queryByRole('heading', {
        name: 'Another project',
      }),
    ).not.toBeInTheDocument();
  });
});
