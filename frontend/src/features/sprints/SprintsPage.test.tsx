import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { projectsApi } from '../../api/projects';
import { sprintsApi } from '../../api/sprints';
import { tasksApi } from '../../api/tasks';
import type { Project, Sprint, SprintCompletionResult, Task } from '../../api/types';
import { SprintsPage } from './SprintsPage';

const auth = vi.hoisted(() => ({ role: 'LEAD' as 'LEAD' | 'MEMBER' }));

vi.mock('../../api/sprints', () => ({
  sprintsApi: { list: vi.fn(), create: vi.fn(), update: vi.fn(), start: vi.fn(), complete: vi.fn(), delete: vi.fn() },
  milestonesApi: {},
}));
vi.mock('../../api/tasks', () => ({ tasksApi: { list: vi.fn() } }));
vi.mock('../../api/projects', () => ({ projectsApi: { get: vi.fn() } }));
vi.mock('../../auth/AuthContext', () => ({ useAuth: () => ({ roleIn: () => auth.role }) }));
// the real conflict dialog belongs to another owner, so this test uses a minimal stand-in
vi.mock('../../components/shared', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../components/shared')>()),
  ConflictDialog: ({ latest, myChanges, onReloadLatest, onClose }: any) => (
    <div role="dialog" aria-label="conflict">
      <p>{myChanges}</p>
      <button onClick={() => onReloadLatest(latest)}>Reload latest</button>
      <button onClick={onClose}>Close conflict</button>
    </div>
  ),
}));

const sprint = (over: Partial<Sprint> = {}): Sprint => ({
  sprintId: 1,
  projectId: 1,
  name: 'Sprint 1',
  startDate: '2026-11-01',
  endDate: '2026-11-14',
  status: 'PLANNED',
  completedAt: null,
  version: 1,
  ...over,
});

const task = (over: Partial<Task> = {}): Task => ({
  taskId: 1,
  projectId: 1,
  sprintId: null,
  title: 'Write docs',
  description: null,
  dueDate: null,
  effort: 'MODERATE',
  status: 'NOT_STARTED',
  suggestionStatus: null,
  suggestedBy: null,
  createdBy: 2,
  createdAt: '2026-11-01T00:00:00Z',
  updatedAt: '2026-11-01T00:00:00Z',
  version: 1,
  assignees: [],
  overdue: false,
  lateRisk: 'UNKNOWN',
  ...over,
});

const conflictError = (current: unknown) => new ApiError(409, 'VERSION_CONFLICT', 'Someone else changed this.', {}, current);

function backlogPage(items: Task[], total = items.length) {
  return { items, page: 1, pageSize: 100, total };
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/projects/1/sprints']}>
      <Routes>
        <Route path="/projects/:projectId/sprints" element={<SprintsPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  auth.role = 'LEAD';
  vi.mocked(projectsApi.get).mockResolvedValue({ projectId: 1, teamId: 5 } as Project);
  vi.mocked(tasksApi.list).mockResolvedValue(backlogPage([]));
  vi.mocked(sprintsApi.list).mockResolvedValue([]);
});

describe('sprints list', () => {
  it('shows each sprint with its status and the empty backlog', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint(), sprint({ sprintId: 2, name: 'Sprint 2', status: 'ACTIVE' })]);
    renderPage();

    expect(await screen.findByText('Sprint 1')).toBeInTheDocument();
    expect(screen.getByText('Planned')).toBeInTheDocument();
    expect(screen.getByText('Active')).toBeInTheDocument();
    expect(await screen.findByText('No tasks in the backlog.')).toBeInTheDocument();
  });

  it('shows an empty message when there are no sprints', async () => {
    renderPage();
    expect(await screen.findByText('No sprints yet.')).toBeInTheDocument();
  });

  it('hides every lead control from a member', async () => {
    auth.role = 'MEMBER';
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint(), sprint({ sprintId: 2, name: 'Sprint 2', status: 'ACTIVE' })]);
    renderPage();

    await screen.findByText('Sprint 1');
    await waitFor(() => expect(projectsApi.get).toHaveBeenCalled());
    expect(screen.queryByRole('form', { name: 'Add sprint' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^(Start|Edit|Delete|Complete) / })).not.toBeInTheDocument();
  });

  it('offers only the actions that fit each status', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([
      sprint(),
      sprint({ sprintId: 2, name: 'Sprint 2', status: 'ACTIVE' }),
      sprint({ sprintId: 3, name: 'Sprint 3', status: 'COMPLETED' }),
    ]);
    renderPage();

    expect(await screen.findByRole('button', { name: 'Start Sprint 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Delete Sprint 1' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Complete Sprint 2' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Delete Sprint 2' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Sprint 3/ })).not.toBeInTheDocument();
  });

  it('shows a retry banner when loading fails', async () => {
    vi.mocked(sprintsApi.list).mockRejectedValueOnce(new ApiError(0, 'NETWORK', 'Network problem.'));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Retry' }));
    await waitFor(() => expect(sprintsApi.list).toHaveBeenCalledTimes(2));
  });
});

describe('create, edit, start and delete', () => {
  it('creates a sprint with a trimmed name and clears the form', async () => {
    vi.mocked(sprintsApi.create).mockResolvedValue(sprint());
    renderPage();
    const form = await screen.findByRole('form', { name: 'Add sprint' });

    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: '  Sprint 1  ' } });
    fireEvent.change(within(form).getByLabelText('Start date'), { target: { value: '2026-11-01' } });
    fireEvent.change(within(form).getByLabelText('End date'), { target: { value: '2026-11-14' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Add sprint' }));

    await waitFor(() =>
      expect(sprintsApi.create).toHaveBeenCalledWith(1, { name: 'Sprint 1', startDate: '2026-11-01', endDate: '2026-11-14' }),
    );
    await waitFor(() => expect(within(form).getByLabelText('Name')).toHaveValue(''));
    expect(sprintsApi.list).toHaveBeenCalledTimes(2);
  });

  it('keeps what was typed and shows the server message next to the field', async () => {
    vi.mocked(sprintsApi.create).mockRejectedValue(
      new ApiError(400, 'VALIDATION_FAILED', 'Some fields need attention.', { endDate: 'End date must be after start date.' }),
    );
    renderPage();
    const form = await screen.findByRole('form', { name: 'Add sprint' });

    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Sprint 1' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Add sprint' }));

    expect(await screen.findByText('End date must be after start date.')).toBeInTheDocument();
    expect(within(form).getByLabelText('Name')).toHaveValue('Sprint 1');
  });

  it('starts a planned sprint with its version', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint({ version: 3 })]);
    vi.mocked(sprintsApi.start).mockResolvedValue(sprint({ status: 'ACTIVE', version: 4 }));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Start Sprint 1' }));

    await waitFor(() => expect(sprintsApi.start).toHaveBeenCalledWith(1, 3));
    await waitFor(() => expect(sprintsApi.list).toHaveBeenCalledTimes(2));
  });

  it('opens the conflict dialog when the sprint changed before it started', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint({ version: 1 })]);
    vi.mocked(sprintsApi.start).mockRejectedValue(conflictError(sprint({ status: 'ACTIVE', version: 2 })));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Start Sprint 1' }));
    expect(await screen.findByRole('dialog', { name: 'conflict' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Reload latest' }));
    expect(await screen.findByText('Active')).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'conflict' })).not.toBeInTheDocument();
  });

  it('deletes only after the lead confirms', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint()]);
    vi.mocked(sprintsApi.delete).mockResolvedValue({});
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Delete Sprint 1' }));
    expect(sprintsApi.delete).not.toHaveBeenCalled();
    expect(screen.getByText('Delete Sprint 1? Its tasks return to the backlog.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm delete' }));
    await waitFor(() => expect(sprintsApi.delete).toHaveBeenCalledWith(1));
  });

  it('can back out of a delete', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint()]);
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Delete Sprint 1' }));
    fireEvent.click(screen.getByRole('button', { name: 'Keep' }));

    expect(sprintsApi.delete).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Start Sprint 1' })).toBeInTheDocument();
  });

  it('shows the server reason when a sprint cannot be deleted', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint()]);
    vi.mocked(sprintsApi.delete).mockRejectedValue(new ApiError(409, 'INVALID_STATE', 'Only a planned sprint can be deleted.'));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Delete Sprint 1' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm delete' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('Only a planned sprint can be deleted.');
  });

  it('edits a sprint and sends the version it was loaded with', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint({ version: 2 })]);
    vi.mocked(sprintsApi.update).mockResolvedValue(sprint({ name: 'Renamed', version: 3 }));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Edit Sprint 1' }));
    const form = screen.getByRole('form', { name: 'Save sprint' });
    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Renamed' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save sprint' }));

    await waitFor(() =>
      expect(sprintsApi.update).toHaveBeenCalledWith(1, { name: 'Renamed', startDate: '2026-11-01', endDate: '2026-11-14', version: 2 }),
    );
    await waitFor(() => expect(screen.queryByRole('form', { name: 'Save sprint' })).not.toBeInTheDocument());
  });

  it('keeps the edit form open and offers the latest sprint on a conflict', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint({ version: 1 })]);
    vi.mocked(sprintsApi.update).mockRejectedValue(conflictError(sprint({ name: 'Theirs', version: 2 })));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Edit Sprint 1' }));
    const form = screen.getByRole('form', { name: 'Save sprint' });
    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Mine' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save sprint' }));

    const dialog = await screen.findByRole('dialog', { name: 'conflict' });
    expect(dialog).toHaveTextContent('Name: Mine');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Reload latest' }));
    expect(await screen.findByText('Theirs')).toBeInTheDocument();
    expect(screen.queryByRole('form', { name: 'Save sprint' })).not.toBeInTheDocument();
  });
});

describe('complete sprint', () => {
  const active = sprint({ sprintId: 2, name: 'Sprint 2', status: 'ACTIVE', version: 4 });
  const next = sprint({ sprintId: 3, name: 'Sprint 3', startDate: '2026-11-15', endDate: '2026-11-28' });
  const result = (over: Partial<SprintCompletionResult> = {}): SprintCompletionResult => ({
    sprint: { ...active, status: 'COMPLETED', version: 5 },
    targetSprintId: 3,
    completedTaskIds: [1],
    movedTaskIds: [2, 3],
    ...over,
  });

  beforeEach(() => {
    vi.mocked(sprintsApi.list).mockResolvedValue([active, next, sprint({ sprintId: 4, name: 'Sprint 4', status: 'COMPLETED' })]);
  });

  it('defaults to the next planned sprint and only offers planned ones plus the backlog', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));

    const dialog = screen.getByRole('dialog');
    const select = within(dialog).getByLabelText('Move unfinished tasks to');
    expect(select).toHaveValue('3');
    expect(within(select).getAllByRole('option').map((o) => o.textContent)).toEqual(['Sprint 3', 'Backlog']);
  });

  it('moves unfinished tasks to the chosen sprint and reports what happened', async () => {
    vi.mocked(sprintsApi.complete).mockResolvedValue(result());
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));

    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Complete sprint' }));

    await waitFor(() => expect(sprintsApi.complete).toHaveBeenCalledWith(2, 3, 4));
    expect(await screen.findByRole('status')).toHaveTextContent('Sprint 2 completed. 1 task done, 2 tasks moved to Sprint 3.');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('sends a null target when the backlog is chosen and refreshes the backlog', async () => {
    vi.mocked(sprintsApi.complete).mockResolvedValue(result({ targetSprintId: null }));
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));
    await waitFor(() => expect(tasksApi.list).toHaveBeenCalledTimes(1));

    const dialog = screen.getByRole('dialog');
    fireEvent.change(within(dialog).getByLabelText('Move unfinished tasks to'), { target: { value: 'backlog' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Complete sprint' }));

    await waitFor(() => expect(sprintsApi.complete).toHaveBeenCalledWith(2, null, 4));
    expect(await screen.findByRole('status')).toHaveTextContent('2 tasks moved to the backlog.');
    await waitFor(() => expect(tasksApi.list).toHaveBeenCalledTimes(2));
  });

  it('defaults to the backlog when there is no planned sprint', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([active]);
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));

    expect(within(screen.getByRole('dialog')).getByLabelText('Move unfinished tasks to')).toHaveValue('backlog');
  });

  it('shows the latest sprint in the conflict dialog when someone else changed it', async () => {
    vi.mocked(sprintsApi.complete).mockRejectedValue(conflictError({ ...active, version: 5 }));
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Complete sprint' }));

    const dialog = await screen.findByRole('dialog', { name: 'conflict' });
    expect(dialog).toHaveTextContent('Complete Sprint 2 and move unfinished tasks to Sprint 3.');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Reload latest' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  });

  it('keeps the dialog open with the reason when the server refuses', async () => {
    vi.mocked(sprintsApi.complete).mockRejectedValue(
      new ApiError(400, 'VALIDATION_FAILED', 'Some fields need attention.', { targetSprintId: 'Choose another sprint from this project.' }),
    );
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Complete sprint' }));

    expect(await screen.findByText('Choose another sprint from this project.')).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('closes without calling the server when cancelled', async () => {
    renderPage();
    fireEvent.click(await screen.findByRole('button', { name: 'Complete Sprint 2' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel' }));

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(sprintsApi.complete).not.toHaveBeenCalled();
  });
});

describe('backlog', () => {
  it('lists backlog tasks and says how many are not shown', async () => {
    vi.mocked(tasksApi.list).mockResolvedValue(backlogPage([task(), task({ taskId: 2, title: 'Fix bug', effort: 'HIGH' })], 5));
    renderPage();

    expect(await screen.findByText('Write docs')).toBeInTheDocument();
    expect(screen.getByText('Fix bug')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Backlog (5)' })).toBeInTheDocument();
    expect(screen.getByText('and 3 more tasks')).toBeInTheDocument();
    expect(tasksApi.list).toHaveBeenCalledWith(1, { backlog: true, pageSize: 100 });
  });

  it('still shows the sprints when the backlog cannot load', async () => {
    vi.mocked(sprintsApi.list).mockResolvedValue([sprint()]);
    vi.mocked(tasksApi.list).mockRejectedValue(new ApiError(501, 'NOT_IMPLEMENTED', 'Not implemented yet.'));
    renderPage();

    expect(await screen.findByText('Sprint 1')).toBeInTheDocument();
    expect(await screen.findByRole('alert')).toHaveTextContent('Not implemented yet.');
  });
});
