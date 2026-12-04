// Project search across every team the user belongs to (Detailed Design 3.5.3: GET /api/projects?q=).
import { useEffect, useState, type FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { projectsApi } from '../../api/projects';
import type { Project, ProjectStatus } from '../../api/types';
import { useAuth } from '../../auth/AuthContext';
import { ErrorBanner } from '../../components/shared';
import styles from './ProjectSearch.module.css';

const STATUS_LABEL: Record<ProjectStatus, string> = {
  PLANNING: 'Planning',
  ACTIVE: 'Active',
  ON_HOLD: 'On hold',
  COMPLETED: 'Completed',
};

/** Search box in the top bar. Submitting opens the results page. */
export function ProjectSearchBox() {
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [q, setQ] = useState(params.get('q') ?? '');

  function submit(e: FormEvent) {
    e.preventDefault();
    const query = q.trim();
    if (query) navigate(`/search?q=${encodeURIComponent(query)}`);
  }

  return (
    <form role="search" className={styles.box} onSubmit={submit}>
      <input
        type="search"
        aria-label="Search projects"
        placeholder="Search projects"
        value={q}
        maxLength={100}
        onChange={(e) => setQ(e.target.value)}
      />
    </form>
  );
}

/** /search?q= — matching projects from all of the user's teams. */
export function ProjectSearchPage() {
  const [params] = useSearchParams();
  const query = (params.get('q') ?? '').trim();
  const { me } = useAuth();
  const [results, setResults] = useState<Project[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    document.title = query ? `Search: ${query} · Compass` : 'Search · Compass';
    if (!query) {
      setResults([]);
      return;
    }
    let active = true;
    setResults(null);
    setError(null);
    projectsApi.search(query).then(
      (found) => active && setResults(found),
      (err: unknown) => active && setError(err),
    );
    return () => {
      active = false;
    };
  }, [query, attempt]);

  const teamName = (teamId: number) => me?.teams.find((t) => t.teamId === teamId)?.teamName ?? `Team ${teamId}`;

  return (
    <section className={styles.page}>
      <h1>Search projects</h1>
      {!query ? (
        <p className={styles.muted}>Type a project name in the search box at the top of the page.</p>
      ) : error ? (
        <ErrorBanner error={error} onRetry={() => setAttempt((n) => n + 1)} />
      ) : results === null ? (
        <p className={styles.muted} role="status">Searching…</p>
      ) : results.length === 0 ? (
        <p className={styles.muted}>No projects match “{query}”.</p>
      ) : (
        <>
          <p className={styles.muted}>
            {results.length} {results.length === 1 ? 'project matches' : 'projects match'} “{query}”.
          </p>
          <ul className={styles.results}>
            {results.map((p) => (
              <li key={p.projectId} className={styles.result}>
                <Link to={`/projects/${p.projectId}`} className={styles.name}>
                  {p.name}
                </Link>
                <span className={styles.meta}>
                  {teamName(p.teamId)} · {p.archivedAt ? 'Archived' : STATUS_LABEL[p.status]}
                  {p.targetDate && <> · Due {p.targetDate}</>}
                </span>
                {p.description && <p className={styles.description}>{p.description}</p>}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
