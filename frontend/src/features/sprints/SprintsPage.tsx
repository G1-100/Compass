// sprints page: list, lead actions, complete sprint dialog and the backlog. owner: Siya.
import { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { sprintsApi } from '../../api/sprints';
import type { LocalDate, Sprint, SprintCompletionResult } from '../../api/types';
import { ConflictDialog, ErrorBanner } from '../../components/shared';
import { BacklogSection } from './BacklogSection';
import { CompleteSprintDialog } from './CompleteSprintDialog';
import { SPRINT_STATUS_LABEL, formatDate, plural } from './format';
import { SprintForm, type SprintFormValues } from './SprintForm';
import { useCanManage } from './useCanManage';
import './sprints.css';

interface Conflict {
  latest: Sprint;
  myChanges: string;
}

const EMPTY_FORM: SprintFormValues = { name: '', startDate: '', endDate: '' };

/** empty dates are left out so the server reports them as missing */
const dateOrOmit = (value: string) => (value === '' ? undefined : value) as LocalDate;

export function SprintsPage() {
  const projectId = Number(useParams().projectId);
  const canManage = useCanManage(projectId);

  const [sprints, setSprints] = useState<Sprint[] | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [deletingId, setDeletingId] = useState<number | null>(null);
  const [completing, setCompleting] = useState<Sprint | null>(null);
  const [conflict, setConflict] = useState<Conflict | null>(null);
  const [backlogKey, setBacklogKey] = useState(0);

  const load = useCallback(() => {
    setLoadError(null);
    sprintsApi.list(projectId).then(setSprints).catch(setLoadError);
  }, [projectId]);

  useEffect(() => {
    load();
  }, [load]);

  const afterChange = () => {
    load();
    setBacklogKey((key) => key + 1);
  };

  /** a 409 opens the conflict dialog, anything else shows in the banner */
  function handleActionError(err: unknown, myChanges: string) {
    if (err instanceof ApiError && err.isVersionConflict) {
      setConflict({ latest: err.current as Sprint, myChanges });
    } else {
      setActionError(err);
    }
  }

  function reloadLatest(latest: Sprint) {
    setSprints((current) => current && current.map((s) => (s.sprintId === latest.sprintId ? latest : s)));
    if (editingId === latest.sprintId) setEditingId(null);
    setConflict(null);
  }

  async function create(values: SprintFormValues) {
    setNotice(null);
    await sprintsApi.create(projectId, {
      name: values.name.trim(),
      startDate: dateOrOmit(values.startDate),
      endDate: dateOrOmit(values.endDate),
    });
    load();
  }

  async function save(sprint: Sprint, values: SprintFormValues) {
    try {
      await sprintsApi.update(sprint.sprintId, {
        name: values.name.trim(),
        startDate: dateOrOmit(values.startDate),
        endDate: dateOrOmit(values.endDate),
        version: sprint.version,
      });
    } catch (err) {
      if (err instanceof ApiError && err.isVersionConflict) {
        const myChanges = `Name: ${values.name}\nStart date: ${values.startDate}\nEnd date: ${values.endDate}`;
        setConflict({ latest: err.current as Sprint, myChanges });
        return;
      }
      throw err;
    }
    setEditingId(null);
    load();
  }

  async function start(sprint: Sprint) {
    setActionError(null);
    setNotice(null);
    try {
      await sprintsApi.start(sprint.sprintId, sprint.version);
      load();
    } catch (err) {
      handleActionError(err, `Start ${sprint.name}.`);
    }
  }

  async function remove(sprint: Sprint) {
    setActionError(null);
    setNotice(null);
    setDeletingId(null);
    try {
      await sprintsApi.delete(sprint.sprintId);
      afterChange();
    } catch (err) {
      handleActionError(err, `Delete ${sprint.name}.`);
    }
  }

  function completed(result: SprintCompletionResult, targetName: string | null) {
    setNotice(
      `${result.sprint.name} completed. ${plural(result.completedTaskIds.length, 'task')} done, ` +
        `${plural(result.movedTaskIds.length, 'task')} moved to ${targetName ?? 'the backlog'}.`,
    );
    setCompleting(null);
    afterChange();
  }

  const plannedSprints = (sprints ?? []).filter((s) => s.status === 'PLANNED' && s.sprintId !== completing?.sprintId);

  return (
    <section className="sprints-page">
      <header className="plan-head">
        <Link to={`/projects/${projectId}`} className="plan-back">
          <span aria-hidden="true">← </span>Project overview
        </Link>
        <h1>Sprints</h1>
        <p>Time-boxed chunks of work. Start the next sprint when the current one wraps, and unfinished tasks roll forward.</p>
      </header>
      {notice && (
        <p role="status" className="sprint-notice">
          {notice}
        </p>
      )}
      <ErrorBanner error={loadError} onRetry={load} />
      <ErrorBanner error={actionError} />

      {canManage && <SprintForm initial={EMPTY_FORM} submitLabel="Add sprint" resetOnSuccess onSubmit={create} />}

      {sprints === null && !loadError && <p className="muted">Loading…</p>}
      {sprints && sprints.length === 0 && <p className="muted">No sprints yet.</p>}
      {sprints && sprints.length > 0 && (
        <ul className="sprint-list">
          {sprints.map((sprint) => (
            <li key={sprint.sprintId} className="sprint-row">
              {editingId === sprint.sprintId ? (
                <SprintForm
                  initial={{ name: sprint.name, startDate: sprint.startDate, endDate: sprint.endDate }}
                  submitLabel="Save sprint"
                  onSubmit={(values) => save(sprint, values)}
                  onCancel={() => setEditingId(null)}
                />
              ) : (
                <>
                  <strong>{sprint.name}</strong>
                  <span className={`status-badge ${sprint.status.toLowerCase()}`}>{SPRINT_STATUS_LABEL[sprint.status]}</span>
                  <span className="muted">
                    {formatDate(sprint.startDate)} to {formatDate(sprint.endDate)}
                  </span>
                  {canManage && deletingId === sprint.sprintId && (
                    <span className="actions">
                      <span>Delete {sprint.name}? Its tasks return to the backlog.</span>
                      <button type="button" onClick={() => void remove(sprint)}>
                        Confirm delete
                      </button>
                      <button type="button" onClick={() => setDeletingId(null)}>
                        Keep
                      </button>
                    </span>
                  )}
                  {canManage && deletingId !== sprint.sprintId && sprint.status !== 'COMPLETED' && (
                    <span className="actions">
                      {sprint.status === 'PLANNED' && (
                        <button type="button" aria-label={`Start ${sprint.name}`} onClick={() => void start(sprint)}>
                          Start
                        </button>
                      )}
                      {sprint.status === 'ACTIVE' && (
                        <button type="button" aria-label={`Complete ${sprint.name}`} onClick={() => setCompleting(sprint)}>
                          Complete
                        </button>
                      )}
                      <button type="button" aria-label={`Edit ${sprint.name}`} onClick={() => setEditingId(sprint.sprintId)}>
                        Edit
                      </button>
                      {sprint.status === 'PLANNED' && (
                        <button type="button" aria-label={`Delete ${sprint.name}`} onClick={() => setDeletingId(sprint.sprintId)}>
                          Delete
                        </button>
                      )}
                    </span>
                  )}
                </>
              )}
            </li>
          ))}
        </ul>
      )}

      <BacklogSection projectId={projectId} refreshKey={backlogKey} />

      {completing && (
        <CompleteSprintDialog
          sprint={completing}
          plannedSprints={plannedSprints}
          onCompleted={completed}
          onReloadLatest={(latest) => {
            reloadLatest(latest);
            setCompleting(null);
          }}
          onClose={() => setCompleting(null)}
        />
      )}
      {conflict && (
        <ConflictDialog latest={conflict.latest} myChanges={conflict.myChanges} onReloadLatest={reloadLatest} onClose={() => setConflict(null)} />
      )}
    </section>
  );
}
