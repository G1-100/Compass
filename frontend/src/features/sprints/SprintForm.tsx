// create and edit form for a sprint. the page decides what saving does. owner: Siya.
import { useId, useState, type FormEvent } from 'react';
import { ErrorBanner, FieldError, SubmitButton } from '../../components/shared';

export interface SprintFormValues {
  name: string;
  startDate: string;
  endDate: string;
}

export function SprintForm({
  initial,
  submitLabel,
  resetOnSuccess = false,
  onSubmit,
  onCancel,
}: {
  initial: SprintFormValues;
  submitLabel: string;
  resetOnSuccess?: boolean;
  onSubmit: (values: SprintFormValues) => Promise<void>;
  onCancel?: () => void;
}) {
  const id = useId();
  const [values, setValues] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const set = (field: keyof SprintFormValues) => (e: { target: { value: string } }) =>
    setValues((current) => ({ ...current, [field]: e.target.value }));

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setPending(true);
    setError(null);
    try {
      await onSubmit(values);
      if (resetOnSuccess) setValues(initial);
    } catch (err) {
      setError(err);
    } finally {
      setPending(false);
    }
  }

  return (
    <form className="sprint-form" onSubmit={handleSubmit} aria-label={submitLabel}>
      <label htmlFor={`${id}-name`}>
        Name
        <input id={`${id}-name`} value={values.name} onChange={set('name')} maxLength={100} />
        <FieldError error={error} field="name" />
      </label>
      <label htmlFor={`${id}-start`}>
        Start date
        <input id={`${id}-start`} type="date" value={values.startDate} onChange={set('startDate')} />
        <FieldError error={error} field="startDate" />
      </label>
      <label htmlFor={`${id}-end`}>
        End date
        <input id={`${id}-end`} type="date" value={values.endDate} onChange={set('endDate')} />
        <FieldError error={error} field="endDate" />
      </label>
      <SubmitButton pending={pending}>{submitLabel}</SubmitButton>
      {onCancel && (
        <button type="button" onClick={onCancel}>
          Cancel
        </button>
      )}
      <div className="form-error">
        <ErrorBanner error={error} />
      </div>
    </form>
  );
}
