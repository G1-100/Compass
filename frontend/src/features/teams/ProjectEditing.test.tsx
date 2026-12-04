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
    update: vi.fn(),
    get: vi.fn(),
  },
}));

vi.mock('../../auth/AuthContext', () => ({
  useAuth: vi.fn(),
}));

const dashboardMock = vi.mocked(projectsApi.dashboard);
const updateMock = vi.mocked(projectsApi.update);
const getMock = vi.mocked(projectsApi.get);
const useAuthMock = vi.mocked(useAuth);

function makeProject(overrides: Partial<Project> = {}): Project {
  return {
    projectId: 12,
    teamId: 5,
    name: 'Compass',
    description: 'Original description',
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

async function openEditor() {
  fireEvent.click(
    await screen.findByRole('button', {
      name: 'Edit project',
    }),
  );
}

function submitEditor() {
  fireEvent.click(
    screen.getByRole('button', { name: 'Save project' }),
  );
}

describe('Dashboard project editing', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    configureAuth();
    dashboardMock.mockResolvedValue(makeDashboard());
  });

  afterEach(() => {
    cleanup();
  });

  it('prefills the editor with saved project details', async () => {
    renderDashboard();
    await openEditor();

    expect(
      screen.getByLabelText('Project name'),
    ).toHaveValue('Compass');

    expect(
      screen.getByLabelText('Description'),
    ).toHaveValue('Original description');

    expect(
      screen.getByLabelText('Target date'),
    ).toHaveValue('2027-01-15');

    expect(
      screen.getByLabelText('Status'),
    ).toHaveValue('ACTIVE');
  });

  it('does not show editing controls to a regular member', async () => {
    configureAuth('MEMBER');

    renderDashboard();

    await screen.findByRole('heading', {
      level: 1,
      name: 'Compass',
    });

    expect(
      screen.queryByRole('button', { name: 'Edit project' }),
    ).not.toBeInTheDocument();
  });

  it('allows a system admin without team membership to edit', async () => {
    configureAuth(null, true);

    renderDashboard();
    await openEditor();

    expect(
      screen.getByRole('heading', { name: 'Edit project' }),
    ).toBeInTheDocument();
  });

  it('does not show editing controls for archived projects', async () => {
    dashboardMock.mockResolvedValue(
      makeDashboard(
        makeProject({
          archivedAt: '2026-12-03T12:00:00Z',
        }),
      ),
    );

    renderDashboard();

    await screen.findByRole('heading', {
      level: 1,
      name: 'Compass',
    });

    expect(
      screen.queryByRole('button', { name: 'Edit project' }),
    ).not.toBeInTheDocument();
  });

  it('saves trimmed values with the current version', async () => {
    updateMock.mockResolvedValue(
      makeProject({
        name: 'Updated Compass',
        description: '',
        version: 2,
      }),
    );

    renderDashboard();
    await openEditor();

    fireEvent.change(screen.getByLabelText('Project name'), {
      target: { value: '  Updated Compass  ' },
    });

    fireEvent.change(screen.getByLabelText('Description'), {
      target: { value: '' },
    });

    submitEditor();

    await waitFor(() => {
      expect(updateMock).toHaveBeenCalledWith(12, {
        name: 'Updated Compass',
        description: '',
        targetDate: undefined,
        status: 'ACTIVE',
        version: 1,
      });
    });

    expect(
      await screen.findByRole('heading', {
        level: 1,
        name: 'Updated Compass',
      }),
    ).toBeInTheDocument();

    expect(
      screen.getByText('Project updated successfully.'),
    ).toBeInTheDocument();

    expect(
      screen.queryByLabelText('Project name'),
    ).not.toBeInTheDocument();
  });

  it('rejects a whitespace-only name without calling the API', async () => {
    renderDashboard();
    await openEditor();

    fireEvent.change(screen.getByLabelText('Project name'), {
      target: { value: '   ' },
    });

    submitEditor();

    expect(
      await screen.findByText('Project name is required.'),
    ).toBeInTheDocument();

    expect(updateMock).not.toHaveBeenCalled();
  });

  it('rejects descriptions longer than 2000 characters', async () => {
    renderDashboard();
    await openEditor();

    fireEvent.change(screen.getByLabelText('Description'), {
      target: { value: 'x'.repeat(2001) },
    });

    submitEditor();

    expect(
      await screen.findByText('Use at most 2000 characters.'),
    ).toBeInTheDocument();

    expect(updateMock).not.toHaveBeenCalled();
  });

  it('cancels editing without saving', async () => {
    renderDashboard();
    await openEditor();

    fireEvent.change(screen.getByLabelText('Project name'), {
      target: { value: 'Unsaved name' },
    });

    fireEvent.click(
      screen.getByRole('button', { name: 'Cancel' }),
    );

    expect(
      screen.queryByLabelText('Project name'),
    ).not.toBeInTheDocument();

    expect(
      screen.getByRole('heading', {
        level: 1,
        name: 'Compass',
      }),
    ).toBeInTheDocument();

    expect(updateMock).not.toHaveBeenCalled();
  });

  it('disables submission and cancellation while saving', async () => {
    let resolveSave!: (project: Project) => void;

    updateMock.mockImplementation(
      () => new Promise<Project>((resolve) => {
        resolveSave = resolve;
      }),
    );

    renderDashboard();
    await openEditor();

    submitEditor();

    expect(
      screen.getByRole('button', { name: 'Working...' }),
    ).toBeDisabled();

    expect(
      screen.getByRole('button', { name: 'Cancel' }),
    ).toBeDisabled();

    fireEvent.click(
      screen.getByRole('button', { name: 'Working...' }),
    );

    expect(updateMock).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveSave(makeProject({ version: 2 }));
    });

    expect(
      await screen.findByText('Project updated successfully.'),
    ).toBeInTheDocument();
  });

  it('preserves input and requires review after a version conflict', async () => {
    const latest = makeProject({
      name: 'Someone else renamed this',
      version: 2,
    });

    updateMock.mockRejectedValueOnce(
      new ApiError(
        409,
        'VERSION_CONFLICT',
        'Someone else changed this.',
        {},
        latest,
      ),
    );

    getMock.mockResolvedValue(latest);

    renderDashboard();
    await openEditor();

    fireEvent.change(screen.getByLabelText('Project name'), {
      target: { value: 'My proposed name' },
    });

    submitEditor();

    const loadLatest = await screen.findByRole('button', {
      name: 'Load latest project',
    });

    expect(
      screen.getByLabelText('Project name'),
    ).toHaveValue('My proposed name');

    expect(
      screen.getByRole('button', { name: 'Save project' }),
    ).toBeDisabled();

    fireEvent.click(loadLatest);

    const reviewButton = await screen.findByRole('button', {
      name: 'I reviewed the latest version; keep my entries',
    });

    expect(getMock).toHaveBeenCalledWith(12);

    // Merely loading the current record does not authorize a retry.
    expect(
      screen.getByRole('button', { name: 'Save project' }),
    ).toBeDisabled();

    fireEvent.click(reviewButton);

    updateMock.mockResolvedValueOnce(
      makeProject({
        name: 'My proposed name',
        version: 3,
      }),
    );

    submitEditor();

    await waitFor(() => {
      expect(updateMock).toHaveBeenLastCalledWith(
        12,
        expect.objectContaining({
          name: 'My proposed name',
          version: 2,
        }),
      );
    });

    await screen.findByText('Project updated successfully.');
  });

  it('blocks immediate retry after a timeout', async () => {
    updateMock.mockRejectedValue(
      new ApiError(0, 'TIMEOUT', 'Connection interrupted'),
    );

    renderDashboard();
    await openEditor();

    submitEditor();

    expect(
      await screen.findByText(/Your change may already have been saved/),
    ).toBeInTheDocument();

    expect(
      screen.getByRole('button', { name: 'Save project' }),
    ).toBeDisabled();

    expect(
      screen.getByRole('button', { name: 'Load latest project' }),
    ).toBeInTheDocument();

    expect(updateMock).toHaveBeenCalledTimes(1);
  });
});
