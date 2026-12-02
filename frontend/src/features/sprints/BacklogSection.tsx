// tasks that belong to no sprint. loads on its own so a tasks problem never hides the sprints. owner: Siya.
import { useCallback, useEffect, useState } from 'react';
import { tasksApi } from '../../api/tasks';
import type { Page, Task } from '../../api/types';
import { ErrorBanner } from '../../components/shared';
import { EFFORT_LABEL, TASK_STATUS_LABEL, plural } from './format';

export function BacklogSection({ projectId, refreshKey }: { projectId: number; refreshKey: number }) {
  const [page, setPage] = useState<Page<Task> | null>(null);
  const [error, setError] = useState<unknown>(null);

  const load = useCallback(() => {
    setError(null);
    tasksApi.list(projectId, { backlog: true, pageSize: 100 }).then(setPage).catch(setError);
  }, [projectId]);

  useEffect(() => {
    load();
  }, [load, refreshKey]);

  const hidden = page ? page.total - page.items.length : 0;

  return (
    <section className="backlog-section" aria-labelledby="backlog-title">
      <h2 id="backlog-title">Backlog{page ? ` (${page.total})` : ''}</h2>
      <ErrorBanner error={error} onRetry={load} />
      {page && page.items.length === 0 && <p className="muted">No tasks in the backlog.</p>}
      {page && page.items.length > 0 && (
        <ul className="backlog-list">
          {page.items.map((task) => (
            <li key={task.taskId}>
              {task.title}{' '}
              <span className="muted">
                {EFFORT_LABEL[task.effort]} effort, {TASK_STATUS_LABEL[task.status]}
              </span>
            </li>
          ))}
        </ul>
      )}
      {hidden > 0 && <p className="muted">and {plural(hidden, 'more task')}</p>}
    </section>
  );
}
