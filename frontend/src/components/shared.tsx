/**
 * Shared UI building blocks every page should use so behavior is consistent (Detailed Design 3.5 conventions).
 * Owner: Adam (frontend lead). Signatures are fixed; TODO bodies are marked.
 */
import { useEffect, useId, useRef, useState, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { ApiError } from '../api/client';
import styles from './ConflictDialog.module.css';

/** Shows the server's message for one field from ApiError.fields. */
export function FieldError({ error, field }: { error: unknown; field: string }) {
  if (!(error instanceof ApiError) || !error.fields[field]) return null;
  return <span className="field-error">{error.fields[field]}</span>;
}

/**
 * Page-level error banner. For TIMEOUT/NETWORK shows "Connection problem, try again" with a Retry button.
 * Form inputs must keep their values (keep form state in the page, not in this component).
 */
export function ErrorBanner({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  if (!error) return null;
  const message = error instanceof ApiError ? error.message : 'Something went wrong. Please try again.';
  const retryable = error instanceof ApiError && (error.code === 'TIMEOUT' || error.code === 'NETWORK');
  return (
    <div className="error-banner" role="alert">
      {message}
      {retryable && onRetry && (
        <button type="button" onClick={onRetry}>
          Retry
        </button>
      )}
    </div>
  );
}

/** Submit button that is disabled while a request is in flight, preventing double submits. */
export function SubmitButton({ pending, children, ...rest }: { pending: boolean; children: ReactNode } & ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <button type="submit" disabled={pending || rest.disabled} {...rest}>
      {pending ? 'Saving…' : children}
    </button>
  );
}

/**
 * Shown on 409 VERSION_CONFLICT. Displays the latest saved record (error.current) and keeps the user's own
 * edits in a "copy my changes" area. "Reload latest" replaces the form with the server version.
 * Feature-specific saved values can be shown above the copyable draft; without them the saved record's
 * simple fields are listed automatically.
 */
export function ConflictDialog<T>({
  latest,
  latestContent,
  myChanges,
  onReloadLatest,
  onClose,
}: {
  latest: T;
  latestContent?: ReactNode;
  myChanges: string;
  onReloadLatest: (latest: T) => void;
  onClose: () => void;
}) {
  const titleId = useId();
  const draftId = useId();
  const dialogRef = useRef<HTMLDivElement>(null);
  const draftRef = useRef<HTMLTextAreaElement>(null);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    dialogRef.current?.focus();
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
      previous?.focus?.();
    };
  }, [onClose]);

  async function copyMyChanges() {
    try {
      await navigator.clipboard.writeText(myChanges);
    } catch {
      // Clipboard can be blocked (http, permissions): select the text so the user can copy it themselves.
      draftRef.current?.select();
    }
    setCopied(true);
  }

  const savedFields = latestContent ? null : summarize(latest);

  return (
    <div className={styles.backdrop} onMouseDown={onClose}>
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        className={styles.dialog}
        tabIndex={-1}
        onMouseDown={(event) => event.stopPropagation()}
      >
        <h2 id={titleId} className={styles.title}>
          Version conflict
        </h2>
        <p className={styles.lead}>
          Someone else saved changes. Close to keep editing your draft, or reload the latest saved version.
        </p>

        <section className={styles.section} aria-label="Latest saved version">
          <h3 className={styles.sectionTitle}>Latest saved version</h3>
          {latestContent ??
            (savedFields && savedFields.length > 0 ? (
              <dl className={styles.fields}>
                {savedFields.map(([label, value]) => (
                  <div key={label} className={styles.field}>
                    <dt>{label}</dt>
                    <dd>{value}</dd>
                  </div>
                ))}
              </dl>
            ) : (
              <p className={styles.muted}>The record was changed or removed.</p>
            ))}
        </section>

        <section className={styles.section}>
          <label htmlFor={draftId} className={styles.sectionTitle}>
            Your unsaved changes
          </label>
          <textarea id={draftId} ref={draftRef} className={styles.draft} readOnly value={myChanges} rows={5} />
          <button type="button" className={styles.linkButton} onClick={() => void copyMyChanges()}>
            {copied ? 'Copied' : 'Copy my changes'}
          </button>
        </section>

        <div className={styles.actions}>
          <button type="button" className={styles.secondary} onClick={onClose}>
            Close
          </button>
          <button type="button" className={styles.primary} onClick={() => onReloadLatest(latest)}>
            Reload latest
          </button>
        </div>
      </div>
    </div>
  );
}

const HIDDEN_KEYS = /(^version$|Id$|^id$|At$|password|token|hash)/i;

/** Readable [label, value] pairs for the record's simple top-level fields (ids, versions and timestamps skipped). */
function summarize(record: unknown): [string, string][] {
  if (!record || typeof record !== 'object') return [];
  return Object.entries(record as Record<string, unknown>)
    .filter(([key, value]) => !HIDDEN_KEYS.test(key) && (value === null || ['string', 'number', 'boolean'].includes(typeof value)))
    .slice(0, 8)
    .map(([key, value]) => [labelFor(key), value === null || value === '' ? '—' : String(value)]);
}

/** "dueDate" -> "Due date". */
function labelFor(key: string): string {
  const spaced = key.replace(/([a-z0-9])([A-Z])/g, '$1 $2').toLowerCase();
  return spaced.charAt(0).toUpperCase() + spaced.slice(1);
}
