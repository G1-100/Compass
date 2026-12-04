import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Project, Task, TeamRole } from '../../api/types';
import { MyTasksPage, TaskBoardPage, TaskDetailPage } from './pages';

const auth = vi.hoisted(() => ({
  role: 'MEMBER' as TeamRole,
  isSystemAdmin: false,
}));

vi.mock('../../auth/AuthContext', () => ({
  useAuth: () => ({
    me: {
      user: { userId: 1, displayName: 'Avery' },
    },
    roleIn: (teamId: number) => (teamId === 8 ? auth.role : null),
    isSystemAdmin: auth.isSystemAdmin,
  }),
}));

const now = '2026-12-04T09:00:00Z';
const assignedTask: Task = {
  taskId: 102,
  projectId: 7,
  sprintId: null,
  title: 'Prepare slides',
  description: null,
  dueDate: null,
  effort: 'MINOR',
  status: 'NOT_STARTED',
  suggestionStatus: null,
  suggestedBy: null,
  createdBy: 1,
  createdAt: now,
  updatedAt: now,
  version: 1,
  assignees: [{ userId: 1, displayName: 'Avery', allocationPercent: null }],
  overdue: false,
  lateRisk: 'NO_RISK',
};
const unassignedTask: Task = { ...assignedTask, assignees: [] };
const project: Project = {
  projectId: 7,
  teamId: 8,
  name: 'Class Project',
  description: null,
  targetDate: null,
  status: 'ACTIVE',
  archivedAt: null,
  createdAt: now,
  createdBy: 1,
  version: 1,
};

const page = (items: unknown[]) => Response.json({ items, total: items.length, page: 1, pageSize: 100 });
const failure = (status: number, code: string, message: string) => Response.json({ error: { code, message } }, { status });

function mockRequests(custom?: (path: string, method: string) => Response | undefined) {
  const fetch = vi.fn((url: string, options?: RequestInit) => {
    const path = new URL(url, 'http://compass.test').pathname;
    const response = custom?.(path, options?.method ?? 'GET');
    if (response) return Promise.resolve(response);
    switch (path) {
      case '/api/users/me/tasks':
        return Promise.resolve(page([assignedTask]));
      case '/api/tasks/102':
        return Promise.resolve(Response.json(unassignedTask));
      case '/api/projects/7':
        return Promise.resolve(Response.json(project));
      case '/api/projects/7/tasks':
        return Promise.resolve(page([unassignedTask]));
      case '/api/projects/7/tasks/suggestions':
      case '/api/tasks/102/comments':
      case '/api/tasks/102/activity':
        return Promise.resolve(page([]));
      case '/api/projects/7/sprints':
      case '/api/projects/7/milestones':
      case '/api/teams/8/members':
        return Promise.resolve(Response.json([]));
      default:
        return Promise.reject(new Error('Unexpected request: ' + path));
    }
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

function show(path: string) {
  render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/my-tasks" element={<MyTasksPage />} />
        <Route path="/tasks/:taskId" element={<TaskDetailPage />} />
        <Route path="/projects/:projectId/tasks" element={<TaskBoardPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('Task pages', () => {
  beforeEach(() => {
    auth.role = 'MEMBER';
    auth.isSystemAdmin = false;
    vi.stubEnv('DEV', false);
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
  });

  it('shows a live task loading failure and keeps development tasks out of the list', async () => {
    mockRequests((path) => path === '/api/users/me/tasks'
      ? failure(503, 'SERVER_ERROR', 'Temporarily unavailable')
      : undefined);
    show('/my-tasks');

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load tasks: Temporarily unavailable');
    expect(screen.queryAllByRole('listitem')).toHaveLength(0);
    expect(screen.queryByText(/Development preview/)).not.toBeInTheDocument();
  });

  it('shows a missing task deep-link error even when it has a matching fixture ID', async () => {
    mockRequests((path) => {
      if (path === '/api/users/me/tasks') return page([]);
      if (path === '/api/tasks/102') return failure(404, 'NOT_FOUND', 'Task not found');
    });
    show('/tasks/102');

    expect(await screen.findByRole('alert')).toHaveTextContent('Could not open task: Task not found');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('sends a comment through the API after a failed read and keeps a rejected draft', async () => {
    let allowPost = false;
    const request = mockRequests((path, method) => {
      if (path !== '/api/tasks/102/comments') return;
      if (method === 'GET') return failure(503, 'SERVER_ERROR', 'Could not retrieve comments');
      if (!allowPost) return failure(503, 'SERVER_ERROR', 'Could not save comment');
      return Response.json({
        commentId: 4, taskId: 102, authorId: 1, authorName: 'Avery', commentText: 'Demo is ready', createdAt: now,
      }, { status: 201 });
    });
    show('/tasks/102');

    await screen.findByText(/Could not load comments/);
    const composer = screen.getByRole('textbox', { name: 'Write a comment' });
    fireEvent.change(composer, { target: { value: 'Demo is ready' } });
    fireEvent.click(screen.getByRole('button', { name: 'Post' }));

    expect(await screen.findByText(/Could not post comment/)).toBeInTheDocument();
    expect(request).toHaveBeenCalledWith('/api/tasks/102/comments', expect.objectContaining({ method: 'POST' }));
    expect(screen.queryByText('Demo is ready')).not.toBeInTheDocument();
    expect(composer).toHaveValue('Demo is ready');

    allowPost = true;
    fireEvent.click(screen.getByRole('button', { name: 'Post' }));
    expect(await screen.findByText('Demo is ready')).toBeInTheDocument();
    expect(composer).toHaveValue('');
  });

  it('removes a task from My Tasks immediately after the lead removes their own assignment', async () => {
    auth.role = 'LEAD';
    mockRequests((path, method) => path === '/api/tasks/102/assignees' && method === 'PUT'
      ? Response.json({ ...unassignedTask, version: 2 })
      : undefined);
    show('/tasks/102');

    const dialog = await screen.findByRole('dialog', { name: 'Prepare slides' });
    fireEvent.click(await within(dialog).findByRole('button', { name: 'Remove Avery' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save assignees' }));

    expect(await screen.findByText('0 open · 0 overdue')).toBeInTheDocument();
    expect(within(dialog).getByText('Nobody assigned yet')).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: 'Status of Prepare slides' })).not.toBeInTheDocument();
  });

  it('refreshes My Tasks after the lead assigns themselves from a deep link', async () => {
    auth.role = 'LEAD';
    let mine: Task[] = [];
    mockRequests((path, method) => {
      if (path === '/api/users/me/tasks') return page(mine);
      if (path === '/api/teams/8/members') {
        return Response.json([{ userId: 1, displayName: 'Avery', role: 'LEAD' }]);
      }
      if (path === '/api/tasks/102/assignees' && method === 'PUT') {
        const updated = { ...assignedTask, version: 2 };
        mine = [updated];
        return Response.json(updated);
      }
    });
    show('/tasks/102');

    const dialog = await screen.findByRole('dialog', { name: 'Prepare slides' });
    fireEvent.click(await within(dialog).findByRole('button', { name: '+ Add assignee' }));
    fireEvent.change(within(dialog).getByRole('combobox', { name: 'Add assignee' }), { target: { value: '1' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save assignees' }));

    expect(await screen.findByText('1 open · 0 overdue')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Status of Prepare slides' })).toBeInTheDocument();
  });

  it('shows a live activity error instead of sample activity', async () => {
    mockRequests((path) => path === '/api/tasks/102/activity'
      ? failure(503, 'SERVER_ERROR', 'Activity unavailable')
      : undefined);
    show('/tasks/102');

    const dialog = await screen.findByRole('dialog', { name: 'Prepare slides' });
    fireEvent.click(within(dialog).getByRole('tab', { name: 'Activity' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Could not load activity: Activity unavailable');
    expect(within(dialog).queryByText(/created the task/)).not.toBeInTheDocument();
  });

  it('allows assigned members to change status without offering lead-only task edits', async () => {
    mockRequests();
    show('/tasks/102');

    const dialog = await screen.findByRole('dialog', { name: 'Prepare slides' });
    await within(dialog).findByText('Class Project / Backlog');
    expect(within(dialog).queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    expect(within(dialog).getByRole('combobox', { name: 'Change status' })).toBeInTheDocument();
  });

  it.each(['team lead', 'system admin'])('lets a %s update an unassigned task from the board and detail', async (role) => {
    auth.role = role === 'team lead' ? 'LEAD' : 'MEMBER';
    auth.isSystemAdmin = role === 'system admin';
    const request = mockRequests((path, method) => path === '/api/tasks/102/status' && method === 'PATCH'
      ? Response.json({ ...unassignedTask, status: 'DONE', version: 2 })
      : undefined);
    show('/projects/7/tasks?task=102');

    const rowStatus = await screen.findByRole('combobox', { name: 'Status of Prepare slides' });
    const dialog = await screen.findByRole('dialog', { name: 'Prepare slides' });
    const detailStatus = await within(dialog).findByRole('combobox', { name: 'Change status' });
    expect(await within(dialog).findByRole('button', { name: 'Edit' })).toBeInTheDocument();

    fireEvent.change(detailStatus, { target: { value: 'DONE' } });
    expect(await within(dialog).findByText('Done', { selector: 'span' })).toBeInTheDocument();
    expect(rowStatus).toHaveValue('DONE');
    expect(request).toHaveBeenCalledWith('/api/tasks/102/status', expect.objectContaining({ method: 'PATCH' }));
  });

  it('keeps design preview data available during development backend outages', async () => {
    vi.stubEnv('DEV', true);
    mockRequests((path) => path === '/api/users/me/tasks'
      ? failure(503, 'SERVER_ERROR', 'Temporarily unavailable')
      : undefined);
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    try {
      show('/my-tasks');
      expect(await screen.findByText('Development preview. Changes reset when you reload.')).toBeInTheDocument();
      expect(screen.getAllByRole('listitem').length).toBeGreaterThan(0);
    } finally {
      warn.mockRestore();
    }
  });
});
