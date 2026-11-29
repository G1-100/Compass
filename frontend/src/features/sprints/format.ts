// small display helpers for the sprints and milestones pages. owner: Siya.
import type { DeadlineStatus, EffortLevel, LocalDate, SprintStatus, TaskStatus } from '../../api/types';

/** "2026-11-22" -> "Nov 22, 2026" without a timezone shift. */
export function formatDate(date: LocalDate): string {
  const [year, month, day] = date.split('-').map(Number);
  return new Date(year, month - 1, day).toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' });
}

/** 50 -> "50%", 11.11 -> "11.11%". */
export function formatPercent(percent: number): string {
  return `${Number(percent.toFixed(2))}%`;
}

export const SPRINT_STATUS_LABEL: Record<SprintStatus, string> = {
  PLANNED: 'Planned',
  ACTIVE: 'Active',
  COMPLETED: 'Completed',
};

export const DEADLINE_STATUS_LABEL: Record<DeadlineStatus, string> = {
  COMPLETE: 'Complete',
  OVERDUE: 'Overdue',
  APPROACHING: 'Approaching',
  ON_SCHEDULE: 'On schedule',
};

export const TASK_STATUS_LABEL: Record<TaskStatus, string> = {
  NOT_STARTED: 'Not started',
  IN_PROGRESS: 'In progress',
  BLOCKED: 'Blocked',
  DONE: 'Done',
};

export const EFFORT_LABEL: Record<EffortLevel, string> = {
  MINOR: 'Minor',
  MODERATE: 'Moderate',
  HIGH: 'High',
  EXTREME: 'Extreme',
};

export function plural(count: number, one: string, many = `${one}s`): string {
  return `${count} ${count === 1 ? one : many}`;
}
