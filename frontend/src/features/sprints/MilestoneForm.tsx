// create and edit form for a milestone, with a checklist of the tasks it tracks. owner: Siya.
import { useId, useState, type FormEvent } from 'react';
import type { Task } from '../../api/types';
import { ErrorBanner, FieldError, SubmitButton } from '../../components/shared';
import { EFFORT_LABEL } from './format';

export interface MilestoneFormValues {
  name: string;
  description: string;
  targetDate: string;
  taskIds: number[];
}

export function MilestoneForm({
  initial,
  tasks,
  submitLabel,
  onSubmit,
  onCancel,
}: {
  initial: MilestoneFormValues;
  /** tasks that can be linked */
  tasks: Task[];
  submitLabel: string;
  onSubmit: (values: MilestoneFormValues) => Promise<void>;
  onCancel: () => void;
}) {
  const id = useId();
  const [name, setName] = useState(initial.name);
  const [description, setDescription] = useState(initial.description);
  const [targetDate, setTargetDate] = useState(initial.targetDate);
  // linked tasks missing from `tasks` stay selected so saving never drops them silently
  const [selected, setSelected] = useState(() => new Set(initial.taskIds));
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);

  function toggle(taskId: number) {
    setSelected((current) => {
      const next = new Set(current);
      if (!next.delete(taskId)) next.add(taskId);
      return next;
    });
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setPending(true);
    setError(null);
    try {
      await onSubmit({ name, description, targetDate, taskIds: [...selected] });
    } catch (err) {
      setError(err);
    } finally {
      setPending(false);
    }
  }

  return (
    <form className="milestone-form" onSubmit={handleSubmit} aria-label={submitLabel}>
      <label htmlFor={`${id}-name`}>
        Name
        <input id={`${id}-name`} value={name} onChange={(e) => setName(e.target.value)} maxLength={100} />
        <FieldError error={error} field="name" />
      </label>
      <label htmlFor={`${id}-description`}>
        Description
        <textarea id={`${id}-description`} value={description} onChange={(e) => setDescription(e.target.value)} maxLength={2000} />
        <FieldError error={error} field="description" />
      </label>
      <label htmlFor={`${id}-date`}>
        Target date
        <input id={`${id}-date`} type="date" value={targetDate} onChange={(e) => setTargetDate(e.target.value)} />
        <FieldError error={error} field="targetDate" />
      </label>
      <fieldset>
        <legend>Linked tasks</legend>
        {tasks.length === 0 && <p className="muted">No tasks to link yet.</p>}
        <ul className="task-picker">
          {tasks.map((task) => (
            <li key={task.taskId}>
              <label>
                <input type="checkbox" checked={selected.has(task.taskId)} onChange={() => toggle(task.taskId)} />
                {task.title} <span className="muted">{EFFORT_LABEL[task.effort]}</span>
              </label>
            </li>
          ))}
        </ul>
        <FieldError error={error} field="taskIds" />
      </fieldset>
      <div className="dialog-actions">
        <button type="button" onClick={onCancel}>
          Cancel
        </button>
        <SubmitButton pending={pending}>{submitLabel}</SubmitButton>
      </div>
      <ErrorBanner error={error} />
    </form>
  );
}
