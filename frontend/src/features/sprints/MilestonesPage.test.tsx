import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { projectsApi } from '../../api/projects';
import { milestonesApi } from '../../api/sprints';
import { tasksApi } from '../../api/tasks';
import type { DeadlineStatus, MilestoneView, Project, Task } from '../../api/types';
import { MilestonesPage } from './MilestonesPage';

const auth = vi.hoisted(() => ({ role: 'LEAD' as 'LEAD' | 'MEMBER' }));

vi.mock('../../api/sprints', () => ({
  sprintsApi: {},
  milestonesApi: { list: vi.fn(), create: vi.fn(), get: vi.fn(), update: vi.fn(), replaceTasks: vi.fn(), delete: vi.fn() },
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

const view = (
  over: { id?: number; name?: string; description?: string | null; targetDate?: string; version?: number } = {},
  percent: number | null = 50,
  status: DeadlineStatus = 'ON_SCHEDULE',
  linkedTaskIds: number[] = [],
): MilestoneView => ({
  milestone: {
    milestoneId: over.id ?? 1,
    projectId: 1,
    name: over.name ?? 'Beta',
    description: over.description ?? null,
    targetDate: over.targetDate ?? '2026-12-22',
    createdAt: '2026-11-01T00:00:00Z',
    version: over.version ?? 1,
  },
  progress: { progressPercent: percent, deadlineStatus: status },
  linkedTaskIds,
});

const task = (over: Partial<Task> = {}): Task => ({
  taskId: 10,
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

const tasksPage = (items: Task[]) => ({ items, page: 1, pageSize: 100, total: items.length });
const conflictError = (current: unknown) => new ApiError(409, 'VERSION_CONFLICT', 'Someone else changed this.', {}, current);

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/projects/1/milestones']}>
      <Routes>
        <Route path="/projects/:projectId/milestones" element={<MilestonesPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  vi.resetAllMocks();
  auth.role = 'LEAD';
  vi.mocked(projectsApi.get).mockResolvedValue({ projectId: 1, teamId: 5 } as Project);
  vi.mocked(milestonesApi.list).mockResolvedValue([]);
  vi.mocked(tasksApi.list).mockResolvedValue(tasksPage([task(), task({ taskId: 11, title: 'Ship it', effort: 'HIGH' })]));
});

describe('milestone list', () => {
  it('shows a progress bar with its percentage and the linked task names', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view({}, 11.11, 'ON_SCHEDULE', [10, 11])]);
    renderPage();

    const bar = await screen.findByRole('progressbar', { name: 'Beta progress' });
    expect(bar).toHaveAttribute('aria-valuenow', '11.11');
    expect(screen.getByText('11.11%')).toBeInTheDocument();
    expect(await screen.findByText('2 linked tasks: Write docs, Ship it')).toBeInTheDocument();
  });

  it('says progress is unavailable when no tasks are linked', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view({}, null)]);
    renderPage();

    expect(await screen.findByText('Progress unavailable')).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).not.toBeInTheDocument();
    expect(screen.getByText('No linked tasks')).toBeInTheDocument();
  });

  it('highlights approaching and overdue milestones with a label and a class', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([
      view({ id: 1, name: 'Soon' }, 40, 'APPROACHING'),
      view({ id: 2, name: 'Late' }, 20, 'OVERDUE'),
      view({ id: 3, name: 'Fine' }, 90, 'ON_SCHEDULE'),
      view({ id: 4, name: 'Done' }, 100, 'COMPLETE'),
    ]);
    renderPage();

    const soon = (await screen.findByText('Soon')).closest('li')!;
    const late = screen.getByText('Late').closest('li')!;
    expect(soon).toHaveClass('approaching');
    expect(within(soon).getByText('Approaching')).toBeInTheDocument();
    expect(late).toHaveClass('overdue');
    expect(within(late).getByText('Overdue')).toBeInTheDocument();
    expect(screen.getByText('Fine').closest('li')).not.toHaveClass('approaching', 'overdue');
    expect(within(screen.getByText('Done').closest('li')!).getByText('Complete')).toBeInTheDocument();
  });

  it('shows counts only when task names cannot load', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view({}, 50, 'ON_SCHEDULE', [10, 11])]);
    vi.mocked(tasksApi.list).mockRejectedValue(new ApiError(501, 'NOT_IMPLEMENTED', 'Not implemented yet.'));
    renderPage();

    expect(await screen.findByText('2 linked tasks')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('Not implemented yet.');
  });

  it('shows an empty message and hides lead controls from a member', async () => {
    auth.role = 'MEMBER';
    vi.mocked(milestonesApi.list).mockResolvedValue([view()]);
    renderPage();

    await screen.findByText('Beta');
    await waitFor(() => expect(projectsApi.get).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: 'Add milestone' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^(Edit|Delete) / })).not.toBeInTheDocument();
  });

  it('shows no milestones yet for an empty project', async () => {
    renderPage();
    expect(await screen.findByText('No milestones yet.')).toBeInTheDocument();
  });
});

describe('create', () => {
  it('creates a milestone with its linked tasks and leaves a blank description out', async () => {
    vi.mocked(milestonesApi.create).mockResolvedValue(view());
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Add milestone' }));
    const form = screen.getByRole('form', { name: 'Add milestone' });
    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: '  Beta  ' } });
    fireEvent.change(within(form).getByLabelText('Target date'), { target: { value: '2026-12-22' } });
    fireEvent.click(await within(form).findByLabelText(/Ship it/));
    fireEvent.click(within(form).getByRole('button', { name: 'Add milestone' }));

    await waitFor(() =>
      expect(milestonesApi.create).toHaveBeenCalledWith(1, {
        name: 'Beta',
        description: undefined,
        targetDate: '2026-12-22',
        taskIds: [11],
      }),
    );
    await waitFor(() => expect(screen.queryByRole('form', { name: 'Add milestone' })).not.toBeInTheDocument());
  });

  it('keeps the form and shows the field message when the server rejects it', async () => {
    vi.mocked(milestonesApi.create).mockRejectedValue(
      new ApiError(400, 'VALIDATION_FAILED', 'Some fields need attention.', { targetDate: 'Target date is required.' }),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Add milestone' }));
    const form = screen.getByRole('form', { name: 'Add milestone' });
    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Beta' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Add milestone' }));

    expect(await screen.findByText('Target date is required.')).toBeInTheDocument();
    expect(within(form).getByLabelText('Name')).toHaveValue('Beta');
  });

  it('does not offer pending or rejected suggestions for linking', async () => {
    vi.mocked(tasksApi.list).mockResolvedValue(
      tasksPage([task(), task({ taskId: 12, title: 'Maybe', suggestionStatus: 'PENDING' }), task({ taskId: 13, title: 'No', suggestionStatus: 'REJECTED' })]),
    );
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Add milestone' }));
    const form = screen.getByRole('form', { name: 'Add milestone' });
    expect(await within(form).findByLabelText(/Write docs/)).toBeInTheDocument();
    expect(within(form).queryByLabelText(/Maybe/)).not.toBeInTheDocument();
    expect(within(form).queryByLabelText(/No/)).not.toBeInTheDocument();
  });
});

describe('edit', () => {
  beforeEach(() => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view({ version: 2, description: 'First beta' }, 50, 'ON_SCHEDULE', [10])]);
  });

  async function openEditor() {
    fireEvent.click(await screen.findByRole('button', { name: 'Edit Beta' }));
    return screen.getByRole('form', { name: 'Save milestone' });
  }

  it('sends only the milestone fields when the tasks are unchanged', async () => {
    vi.mocked(milestonesApi.update).mockResolvedValue(view({ version: 3 }));
    renderPage();
    const form = await openEditor();

    fireEvent.change(within(form).getByLabelText('Target date'), { target: { value: '2027-01-15' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    await waitFor(() =>
      expect(milestonesApi.update).toHaveBeenCalledWith(1, {
        name: 'Beta',
        description: 'First beta',
        targetDate: '2027-01-15',
        version: 2,
      }),
    );
    expect(milestonesApi.replaceTasks).not.toHaveBeenCalled();
  });

  it('sends only the linked tasks when the fields are unchanged', async () => {
    vi.mocked(milestonesApi.replaceTasks).mockResolvedValue(view({ version: 3 }));
    renderPage();
    const form = await openEditor();

    fireEvent.click(await within(form).findByLabelText(/Ship it/));
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    await waitFor(() => expect(milestonesApi.replaceTasks).toHaveBeenCalledWith(1, [10, 11], 2));
    expect(milestonesApi.update).not.toHaveBeenCalled();
  });

  it('uses the new version for the task update after the fields were saved', async () => {
    vi.mocked(milestonesApi.update).mockResolvedValue(view({ version: 3 }));
    vi.mocked(milestonesApi.replaceTasks).mockResolvedValue(view({ version: 4 }));
    renderPage();
    const form = await openEditor();

    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Beta 2' } });
    fireEvent.click(await within(form).findByLabelText(/Write docs/));
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    await waitFor(() => expect(milestonesApi.replaceTasks).toHaveBeenCalledWith(1, [], 3));
  });

  it('clears the description by sending an empty string', async () => {
    vi.mocked(milestonesApi.update).mockResolvedValue(view({ version: 3 }));
    renderPage();
    const form = await openEditor();

    fireEvent.change(within(form).getByLabelText('Description'), { target: { value: '' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    await waitFor(() => expect(milestonesApi.update).toHaveBeenCalledWith(1, expect.objectContaining({ description: '' })));
  });

  it('offers the latest milestone when it changed underneath the editor', async () => {
    vi.mocked(milestonesApi.update).mockRejectedValue(conflictError(view({ name: 'Theirs', version: 3 })));
    renderPage();
    const form = await openEditor();

    fireEvent.change(within(form).getByLabelText('Name'), { target: { value: 'Mine' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    const dialog = await screen.findByRole('dialog', { name: 'conflict' });
    expect(dialog).toHaveTextContent('Name: Mine');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Reload latest' }));
    expect(await screen.findByText('Theirs')).toBeInTheDocument();
    expect(screen.queryByRole('form', { name: 'Save milestone' })).not.toBeInTheDocument();
  });

  it('keeps linked tasks that are not in the loaded list', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view({ version: 2 }, 50, 'ON_SCHEDULE', [10, 999])]);
    vi.mocked(milestonesApi.replaceTasks).mockResolvedValue(view({ version: 3 }));
    renderPage();
    const form = await openEditor();

    fireEvent.click(await within(form).findByLabelText(/Write docs/));
    fireEvent.click(within(form).getByRole('button', { name: 'Save milestone' }));

    await waitFor(() => expect(milestonesApi.replaceTasks).toHaveBeenCalledWith(1, [999], 2));
  });
});

describe('delete', () => {
  it('deletes only after the lead confirms', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view()]);
    vi.mocked(milestonesApi.delete).mockResolvedValue({});
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Delete Beta' }));
    expect(milestonesApi.delete).not.toHaveBeenCalled();
    expect(screen.getByText('Delete Beta? Its tasks are kept.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm delete' }));
    await waitFor(() => expect(milestonesApi.delete).toHaveBeenCalledWith(1));
    await waitFor(() => expect(milestonesApi.list).toHaveBeenCalledTimes(2));
  });

  it('shows the server reason when the delete fails', async () => {
    vi.mocked(milestonesApi.list).mockResolvedValue([view()]);
    vi.mocked(milestonesApi.delete).mockRejectedValue(new ApiError(403, 'FORBIDDEN', 'You do not have permission to do that.'));
    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: 'Delete Beta' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm delete' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have permission to do that.');
  });
});
