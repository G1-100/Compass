// milestones page: progress, deadline highlighting and lead actions. owner: Siya.
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { milestonesApi } from '../../api/sprints';
import { tasksApi } from '../../api/tasks';
import type { LocalDate, MilestoneView, Task } from '../../api/types';
import { ConflictDialog, ErrorBanner } from '../../components/shared';
import { DEADLINE_STATUS_LABEL, formatDate, formatPercent, plural } from './format';
import { MilestoneForm, type MilestoneFormValues } from './MilestoneForm';
import { useCanManage } from './useCanManage';
import './sprints.css';

interface Conflict {
  latest: MilestoneView;
  myChanges: string;
}

const EMPTY_FORM: MilestoneFormValues = { name: '', description: '', targetDate: '', taskIds: [] };

/** empty dates are left out so the server reports them as missing */
const dateOrOmit = (value: string) => (value === '' ? undefined : value) as LocalDate;

const sameIds = (a: number[], b: number[]) => a.length === b.length && a.every((id) => b.includes(id));

export function MilestonesPage() {
  const projectId = Number(useParams().projectId);
  const canManage = useCanManage(projectId);

  const [views, setViews] = useState<MilestoneView[] | null>(null);
  const [tasks, setTasks] = useState<Task[]>([]);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [tasksError, setTasksError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [showCreate, setShowCreate] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [deletingId, setDeletingId] = useState<number | null>(null);
  const [conflict, setConflict] = useState<Conflict | null>(null);

  const load = useCallback(() => {
    setLoadError(null);
    milestonesApi.list(projectId).then(setViews).catch(setLoadError);
  }, [projectId]);

  const loadTasks = useCallback(() => {
    setTasksError(null);
    tasksApi
      .list(projectId, { pageSize: 100 })
      .then((page) => setTasks(page.items))
      .catch(setTasksError);
  }, [projectId]);

  useEffect(() => {
    load();
    loadTasks();
  }, [load, loadTasks]);

  // suggestions that are still pending or rejected cannot be linked
  const linkable = useMemo(() => tasks.filter((t) => t.suggestionStatus !== 'PENDING' && t.suggestionStatus !== 'REJECTED'), [tasks]);
  const taskTitles = useMemo(() => new Map(tasks.map((t) => [t.taskId, t.title])), [tasks]);

  function reloadLatest(latest: MilestoneView) {
    setViews((current) => current && current.map((v) => (v.milestone.milestoneId === latest.milestone.milestoneId ? latest : v)));
    if (editingId === latest.milestone.milestoneId) setEditingId(null);
    setConflict(null);
  }

  async function create(values: MilestoneFormValues) {
    await milestonesApi.create(projectId, {
      name: values.name.trim(),
      description: values.description.trim() || undefined,
      targetDate: dateOrOmit(values.targetDate),
      taskIds: values.taskIds,
    });
    setShowCreate(false);
    load();
  }

  async function save(view: MilestoneView, values: MilestoneFormValues) {
    const { milestone } = view;
    const fieldsChanged =
      values.name.trim() !== milestone.name ||
      values.description.trim() !== (milestone.description ?? '') ||
      (values.targetDate !== '' && values.targetDate !== milestone.targetDate);
    const tasksChanged = !sameIds(values.taskIds, view.linkedTaskIds);
    try {
      let version = milestone.version;
      if (fieldsChanged) {
        const updated = await milestonesApi.update(milestone.milestoneId, {
          name: values.name.trim(),
          description: values.description.trim(),
          targetDate: dateOrOmit(values.targetDate),
          version,
        });
        version = updated.milestone.version;
      }
      if (tasksChanged) {
        await milestonesApi.replaceTasks(milestone.milestoneId, values.taskIds, version);
      }
    } catch (err) {
      load();
      if (err instanceof ApiError && err.isVersionConflict) {
        const myChanges =
          `Name: ${values.name}\nDescription: ${values.description}\n` +
          `Target date: ${values.targetDate}\nLinked tasks: ${values.taskIds.length}`;
        setConflict({ latest: err.current as MilestoneView, myChanges });
        return;
      }
      throw err;
    }
    setEditingId(null);
    load();
  }

  async function remove(view: MilestoneView) {
    setActionError(null);
    setDeletingId(null);
    try {
      await milestonesApi.delete(view.milestone.milestoneId);
      load();
    } catch (err) {
      setActionError(err);
    }
  }

  return (
    <section className="milestones-page">
      <header className="plan-head">
        <Link to={`/projects/${projectId}`} className="plan-back">
          <span aria-hidden="true">← </span>Project overview
        </Link>
        <h1>Milestones</h1>
        <p>The checkpoints this project is aiming for, with progress from the effort points of linked tasks.</p>
      </header>
      <ErrorBanner error={loadError} onRetry={load} />
      <ErrorBanner error={actionError} />
      {tasksError !== null && (
        <div>
          <ErrorBanner error={tasksError} onRetry={loadTasks} />
          <p className="muted">Task names could not be loaded, so linked tasks show as counts.</p>
        </div>
      )}

      {canManage && !showCreate && (
        <div>
          <button type="button" onClick={() => setShowCreate(true)}>
            Add milestone
          </button>
        </div>
      )}
      {canManage && showCreate && (
        <MilestoneForm initial={EMPTY_FORM} tasks={linkable} submitLabel="Add milestone" onSubmit={create} onCancel={() => setShowCreate(false)} />
      )}

      {views === null && !loadError && <p className="muted">Loading…</p>}
      {views && views.length === 0 && <p className="muted">No milestones yet.</p>}
      {views && views.length > 0 && (
        <ul className="milestone-list">
          {views.map((view) => {
            const { milestone, progress } = view;
            const percent = progress.progressPercent;
            const linkedNames = view.linkedTaskIds.map((id) => taskTitles.get(id) ?? `Task ${id}`);
            return (
              <li key={milestone.milestoneId} className={`milestone ${progress.deadlineStatus.toLowerCase()}`}>
                {editingId === milestone.milestoneId ? (
                  <MilestoneForm
                    initial={{
                      name: milestone.name,
                      description: milestone.description ?? '',
                      targetDate: milestone.targetDate,
                      taskIds: view.linkedTaskIds,
                    }}
                    tasks={linkable}
                    submitLabel="Save milestone"
                    onSubmit={(values) => save(view, values)}
                    onCancel={() => setEditingId(null)}
                  />
                ) : (
                  <>
                    <div className="milestone-head">
                      <strong>{milestone.name}</strong>
                      <span className={`status-badge ${progress.deadlineStatus.toLowerCase()}`}>
                        {DEADLINE_STATUS_LABEL[progress.deadlineStatus]}
                      </span>
                      <span className="muted">Target {formatDate(milestone.targetDate)}</span>
                      {canManage && deletingId === milestone.milestoneId && (
                        <span className="actions">
                          <span>Delete {milestone.name}? Its tasks are kept.</span>
                          <button type="button" onClick={() => void remove(view)}>
                            Confirm delete
                          </button>
                          <button type="button" onClick={() => setDeletingId(null)}>
                            Keep
                          </button>
                        </span>
                      )}
                      {canManage && deletingId !== milestone.milestoneId && (
                        <span className="actions">
                          <button type="button" aria-label={`Edit ${milestone.name}`} onClick={() => setEditingId(milestone.milestoneId)}>
                            Edit
                          </button>
                          <button type="button" aria-label={`Delete ${milestone.name}`} onClick={() => setDeletingId(milestone.milestoneId)}>
                            Delete
                          </button>
                        </span>
                      )}
                    </div>
                    {milestone.description && <p>{milestone.description}</p>}
                    {percent === null ? (
                      <p className="muted">Progress unavailable</p>
                    ) : (
                      <div className="progress-row">
                        <div
                          className="progress"
                          role="progressbar"
                          aria-label={`${milestone.name} progress`}
                          aria-valuemin={0}
                          aria-valuemax={100}
                          aria-valuenow={percent}
                        >
                          <div className="progress-fill" style={{ width: `${percent}%` }} />
                        </div>
                        <span>{formatPercent(percent)}</span>
                      </div>
                    )}
                    <p className="muted">
                      {view.linkedTaskIds.length === 0
                        ? 'No linked tasks'
                        : tasksError !== null
                          ? plural(view.linkedTaskIds.length, 'linked task')
                          : `${plural(view.linkedTaskIds.length, 'linked task')}: ${linkedNames.join(', ')}`}
                    </p>
                  </>
                )}
              </li>
            );
          })}
        </ul>
      )}

      {conflict && (
        <ConflictDialog latest={conflict.latest} myChanges={conflict.myChanges} onReloadLatest={reloadLatest} onClose={() => setConflict(null)} />
      )}
    </section>
  );
}
