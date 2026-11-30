// complete sprint: pick the next planned sprint or the backlog for unfinished tasks. owner: Siya.
import { useId, useState, type FormEvent } from 'react';
import { ApiError } from '../../api/client';
import { sprintsApi } from '../../api/sprints';
import type { Sprint, SprintCompletionResult } from '../../api/types';
import { ConflictDialog, ErrorBanner, FieldError, SubmitButton } from '../../components/shared';

const BACKLOG = 'backlog';

export function CompleteSprintDialog({
  sprint,
  plannedSprints,
  onCompleted,
  onReloadLatest,
  onClose,
}: {
  sprint: Sprint;
  /** other planned sprints of the same project, earliest first */
  plannedSprints: Sprint[];
  onCompleted: (result: SprintCompletionResult, targetName: string | null) => void;
  onReloadLatest: (latest: Sprint) => void;
  onClose: () => void;
}) {
  const id = useId();
  const [target, setTarget] = useState(plannedSprints[0] ? String(plannedSprints[0].sprintId) : BACKLOG);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [conflict, setConflict] = useState<Sprint | null>(null);

  const targetSprint = plannedSprints.find((s) => String(s.sprintId) === target) ?? null;

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setPending(true);
    setError(null);
    try {
      const result = await sprintsApi.complete(sprint.sprintId, targetSprint ? targetSprint.sprintId : null, sprint.version);
      onCompleted(result, targetSprint?.name ?? null);
    } catch (err) {
      if (err instanceof ApiError && err.isVersionConflict) {
        setConflict(err.current as Sprint);
      } else {
        setError(err);
      }
    } finally {
      setPending(false);
    }
  }

  if (conflict) {
    const myChanges = `Complete ${sprint.name} and move unfinished tasks to ${targetSprint ? targetSprint.name : 'the backlog'}.`;
    return <ConflictDialog latest={conflict} myChanges={myChanges} onReloadLatest={onReloadLatest} onClose={onClose} />;
  }

  return (
    <div role="dialog" aria-modal="true" aria-labelledby={`${id}-title`} className="dialog">
      <form onSubmit={handleSubmit}>
        <h2 id={`${id}-title`}>Complete {sprint.name}</h2>
        <p>Done tasks stay in this sprint. Unfinished tasks move to:</p>
        <label htmlFor={`${id}-target`}>
          Move unfinished tasks to
          <select id={`${id}-target`} value={target} onChange={(e) => setTarget(e.target.value)}>
            {plannedSprints.map((s) => (
              <option key={s.sprintId} value={s.sprintId}>
                {s.name}
              </option>
            ))}
            <option value={BACKLOG}>Backlog</option>
          </select>
        </label>
        <FieldError error={error} field="targetSprintId" />
        <ErrorBanner error={error} />
        <div className="dialog-actions">
          <button type="button" onClick={onClose}>
            Cancel
          </button>
          <SubmitButton pending={pending}>Complete sprint</SubmitButton>
        </div>
      </form>
    </div>
  );
}
