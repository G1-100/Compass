import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import {
  afterEach,
  beforeEach,
  describe,
  expect,
  it,
  vi,
} from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router';

import { ApiError } from '../../api/client';
import { projectsApi } from '../../api/projects';
import type {
  DashboardView,
  MeResponse,
  Project,
  TeamRole,
} from '../../api/types';
import { useAuth } from '../../auth/AuthContext';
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
    archive: vi.fn(),
    get: vi.fn(),
    update: vi.fn(),
  },
}));

vi.mock('../../auth/AuthContext', () => ({
  useAuth: vi.fn(),
}));

const dashboardMock = vi.mocked(projectsApi.dashboard);
const archiveMock = vi.mocked(projectsApi.archive);
const getMock = vi.mocked(projectsApi.get);
const useAuthMock = vi.mocked(useAuth);

function makeProject(overrides: Partial<Project> = {}): Project {
  return {
    projectId: 12,
    teamId: 5,
    name: 'Compass',
    description: 'Student team project.',
    targetDate: '2027-01-15',
    status: 'ACTIVE',
    archivedAt: null,
    createdBy: 2,
    createdAt: '2026-12-01T12:00:00Z',
    version: 1,
    ...overrides,
  };
}

function makeDashboard(
  project = makeProject(),
): DashboardView {
  return {
    project,
    progressPercent: null,
    teamAssignments: [],
    upcomingDeadlines: [],
    milestones: [],
    myTasks: [],
    nextCheckin: null,
    lastCheckin: null,
    unreadNotifications: 0,
    openAlerts: null,
    activityByWeek: [],
    recentActivity: [],
  };
}

function configureAuth(
  role: TeamRole | null = 'LEAD',
  isAdmin = false,
) {
  const me: MeResponse = {
    user: {
      userId: 2,
      email: 'solomon@example.test',
      displayName: 'Solomon',
      systemRole: isAdmin ? 'SYSTEM_ADMIN' : 'USER',
      activated: true,
      createdAt: '2026-12-01T12:00:00Z',
      version: 1,
    },
    teams: role === null
      ? []
      : [{ teamId: 5, teamName: 'Test Team', role }],
  };

  useAuthMock.mockReturnValue({
    me,
    loading: false,
    setMe: vi.fn(),
    signOut: vi.fn(async () => {}),
    roleIn: (teamId) => teamId === 5 ? role : null,
    isSystemAdmin: isAdmin,
  });
}

function renderDashboard() {
  return render(
    <MemoryRouter initialEntries={['/projects/12']}>
      <Routes>
        <Route
          path="/projects/:projectId"
          element={<DashboardPage />}
        />
      </Routes>
    </MemoryRouter>,
  );
}

async function openArchiveConfirmation() {
  fireEvent.click(
    await screen.findByRole('button', {
      name: 'Archive project',
    }),
  );
}

function confirmArchive() {
  fireEvent.click(
    screen.getByRole('button', {
      name: 'Confirm archive',
    }),
  );
}

describe('Project archiving', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    configureAuth();
    dashboardMock.mockResolvedValue(makeDashboard());
  });

  afterEach(() => {
    cleanup();
  });

  it('requires confirmation before making an archive request', async () => {
    renderDashboard();
    await openArchiveConfirmation();

    expect(
      screen.getByRole('heading', {
        name: 'Archive project?',
      }),
    ).toBeInTheDocument();

    expect(
      screen.getByText(/This does not delete the project/),
    ).toBeInTheDocument();

    expect(archiveMock).not.toHaveBeenCalled();

    // Editing and archiving cannot be started together.
    expect(
      screen.queryByRole('button', {
        name: 'Edit project',
      }),
    ).not.toBeInTheDocument();
  });

  it('cancels without calling the archive API', async () => {
    renderDashboard();
    await openArchiveConfirmation();

    fireEvent.click(
      screen.getByRole('button', { name: 'Cancel' }),
    );

    expect(archiveMock).not.toHaveBeenCalled();

    expect(
      screen.queryByRole('heading', {
        name: 'Archive project?',
      }),
    ).not.toBeInTheDocument();

    expect(
      screen.getByRole('button', { name: 'Edit project' }),
    ).toBeInTheDocument();
  });

  it('archives using the saved version and updates the dashboard', async () => {
    archiveMock.mockResolvedValue(
      makeProject({
        archivedAt: '2026-12-04T12:00:00Z',
        version: 2,
      }),
    );

    renderDashboard();
    await openArchiveConfirmation();
    confirmArchive();

    expect(
      await screen.findByText('Project archived successfully.'),
    ).toBeInTheDocument();

    expect(archiveMock).toHaveBeenCalledTimes(1);
    expect(archiveMock).toHaveBeenCalledWith(12, 1);

    expect(screen.getByRole('note')).toHaveTextContent(
      'This project is archived.',
    );

    expect(
      screen.queryByRole('button', { name: 'Edit project' }),
    ).not.toBeInTheDocument();

    expect(
      screen.queryByRole('button', { name: 'Archive project' }),
    ).not.toBeInTheDocument();

    // Archived projects remain viewable.
    expect(
      screen.getByRole('heading', {
        level: 1,
        name: 'Compass',
      }),
    ).toBeInTheDocument();

    expect(
      screen.getByRole('link', { name: 'Tasks' }),
    ).toHaveAttribute('href', '/projects/12/tasks');
  });

  it('hides the archive control from ordinary members', async () => {
    configureAuth('MEMBER');

    renderDashboard();

    await screen.findByRole('heading', {
      level: 1,
      name: 'Compass',
    });

    expect(
      screen.queryByRole('button', { name: 'Archive project' }),
    ).not.toBeInTheDocument();
  });

  it('allows system administrators without membership to archive', async () => {
    configureAuth(null, true);

    renderDashboard();
    await openArchiveConfirmation();

    expect(
      screen.getByRole('button', { name: 'Confirm archive' }),
    ).toBeEnabled();
  });

  it('hides the archive control for an already archived project', async () => {
    dashboardMock.mockResolvedValue(
      makeDashboard(
        makeProject({
          archivedAt: '2026-12-04T12:00:00Z',
        }),
      ),
    );

    renderDashboard();

    await screen.findByRole('heading', {
      level: 1,
      name: 'Compass',
    });

    expect(
      screen.queryByRole('button', { name: 'Archive project' }),
    ).not.toBeInTheDocument();

    expect(archiveMock).not.toHaveBeenCalled();
  });

  it('prevents duplicate submissions and cancellation while pending', async () => {
    let resolveArchive!: (project: Project) => void;

    archiveMock.mockImplementation(
      () => new Promise<Project>((resolve) => {
        resolveArchive = resolve;
      }),
    );

    renderDashboard();
    await openArchiveConfirmation();
    confirmArchive();

    const workingButton = screen.getByRole('button', {
      name: 'Working...',
    });

    expect(workingButton).toBeDisabled();

    expect(
      screen.getByRole('button', { name: 'Cancel' }),
    ).toBeDisabled();

    fireEvent.click(workingButton);

    expect(archiveMock).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveArchive(
        makeProject({
          archivedAt: '2026-12-04T12:00:00Z',
          version: 2,
        }),
      );
    });

    expect(
      await screen.findByText('Project archived successfully.'),
    ).toBeInTheDocument();
  });

  it('requires explicit review and confirmation after a conflict', async () => {
    const latest = makeProject({
      name: 'Updated Compass',
      version: 2,
    });

    archiveMock.mockRejectedValueOnce(
      new ApiError(
        409,
        'VERSION_CONFLICT',
        'Someone else changed this project.',
      ),
    );

    getMock.mockResolvedValue(latest);

    renderDashboard();
    await openArchiveConfirmation();
    confirmArchive();

    const loadLatest = await screen.findByRole('button', {
      name: 'Load latest project',
    });

    expect(
      screen.getByRole('button', { name: 'Confirm archive' }),
    ).toBeDisabled();

    fireEvent.click(loadLatest);

    const reviewButton = await screen.findByRole('button', {
      name: 'I reviewed the latest version',
    });

    expect(getMock).toHaveBeenCalledWith(12);
    expect(screen.getByText('Updated Compass')).toBeInTheDocument();

    // Loading alone must not enable another archive request.
    expect(
      screen.getByRole('button', { name: 'Confirm archive' }),
    ).toBeDisabled();

    fireEvent.click(reviewButton);

    expect(archiveMock).toHaveBeenCalledTimes(1);

    archiveMock.mockResolvedValueOnce({
      ...latest,
      archivedAt: '2026-12-04T12:00:00Z',
      version: 3,
    });

    confirmArchive();

    await waitFor(() => {
      expect(archiveMock).toHaveBeenLastCalledWith(12, 2);
    });

    await screen.findByText('Project archived successfully.');
  });

  it('reconciles a timeout when the project was already archived', async () => {
    archiveMock.mockRejectedValue(
      new ApiError(0, 'TIMEOUT', 'Connection interrupted'),
    );

    getMock.mockResolvedValue(
      makeProject({
        archivedAt: '2026-12-04T12:00:00Z',
        version: 2,
      }),
    );

    renderDashboard();
    await openArchiveConfirmation();
    confirmArchive();

    fireEvent.click(
      await screen.findByRole('button', {
        name: 'Load latest project',
      }),
    );

    expect(
      await screen.findByText(
        'The latest saved project is already archived.',
      ),
    ).toBeInTheDocument();

    // Do not send a second archive request.
    expect(archiveMock).toHaveBeenCalledTimes(1);

    expect(
      screen.queryByRole('button', { name: 'Archive project' }),
    ).not.toBeInTheDocument();
  });

  it('blocks further submission after permission is denied', async () => {
    archiveMock.mockRejectedValue(
      new ApiError(
        403,
        'FORBIDDEN',
        'You no longer have permission to archive this project.',
      ),
    );

    renderDashboard();
    await openArchiveConfirmation();
    confirmArchive();

    expect(
      await screen.findByRole('alert'),
    ).toHaveTextContent(
      'You no longer have permission to archive this project.',
    );

    expect(
      screen.getByRole('button', { name: 'Confirm archive' }),
    ).toBeDisabled();

    expect(archiveMock).toHaveBeenCalledTimes(1);
  });
});
