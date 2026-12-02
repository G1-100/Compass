// Tasks, suggestions, comments and activity API (Detailed Design 3.5.5). Owner: Adam.
import { api } from './client';
import type { ActivityEntry, Comment, EffortLevel, LocalDate, Page, Task, TaskFilter, TaskStatus } from './types';

export interface TaskInput {
  title: string;
  description?: string;
  dueDate?: LocalDate;
  effort: EffortLevel;
  sprintId?: number | null;
}

/** The server caps pageSize at 100. */
export const MAX_PAGE_SIZE = 100;

/** Fetches every page of a paged list (stops at maxPages as a safety net). */
export async function fetchAllPages<T>(fetchPage: (page: number) => Promise<Page<T>>, maxPages = 50): Promise<T[]> {
  const items: T[] = [];
  for (let page = 1; page <= maxPages; page++) {
    const result = await fetchPage(page);
    items.push(...result.items);
    if (result.items.length === 0 || items.length >= result.total) break;
  }
  return items;
}

export const tasksApi = {
  list: (projectId: number, filter: TaskFilter = {}) =>
    api.get<Page<Task>>(`/api/projects/${projectId}/tasks`, { ...filter }),
  listMine: (filter: TaskFilter = {}) => api.get<Page<Task>>('/api/users/me/tasks', { ...filter }),
  create: (projectId: number, body: TaskInput) => api.post<Task>(`/api/projects/${projectId}/tasks`, body),
  /** Pending suggestions: leads see all, members see their own. Newest first. */
  listSuggestions: (projectId: number, page = 1, pageSize = MAX_PAGE_SIZE) =>
    api.get<Page<Task>>(`/api/projects/${projectId}/tasks/suggestions`, { page, pageSize }),
  suggest: (projectId: number, body: Omit<TaskInput, 'sprintId'>) =>
    api.post<Task>(`/api/projects/${projectId}/tasks/suggestions`, body),
  approve: (taskId: number, body: Partial<TaskInput> & { version: number }) =>
    api.post<Task>(`/api/tasks/${taskId}/approve`, body),
  get: (taskId: number) => api.get<Task>(`/api/tasks/${taskId}`),
  /**
   * Fields left out stay unchanged. Move to the backlog with { moveToBacklog: true }, remove the due date with
   * { clearDueDate: true }, and clear the description with { description: '' }.
   */
  update: (
    taskId: number,
    body: Partial<TaskInput> & { moveToBacklog?: boolean; clearDueDate?: boolean; version: number },
  ) =>
    api.patch<Task>(`/api/tasks/${taskId}`, body),
  updateStatus: (taskId: number, status: TaskStatus, version: number) =>
    api.patch<Task>(`/api/tasks/${taskId}/status`, { status, version }),
  replaceAssignees: (taskId: number, assignees: { userId: number; allocationPercent?: number }[], version: number) =>
    api.put<Task>(`/api/tasks/${taskId}/assignees`, { assignees, version }),
  delete: (taskId: number) => api.delete(`/api/tasks/${taskId}`),
  comments: (taskId: number, page = 1) => api.get<Page<Comment>>(`/api/tasks/${taskId}/comments`, { page }),
  addComment: (taskId: number, commentText: string) => api.post<Comment>(`/api/tasks/${taskId}/comments`, { commentText }),
  activity: (taskId: number, page = 1) => api.get<Page<ActivityEntry>>(`/api/tasks/${taskId}/activity`, { page }),
};
