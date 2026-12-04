import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, Route, Routes } from 'react-router';
import { ApiError } from '../../api/client';
import { projectsApi } from '../../api/projects';
import type { Project } from '../../api/types';
import { ProjectSearchBox, ProjectSearchPage } from './ProjectSearch';

vi.mock('../../auth/AuthContext', () => ({
  useAuth: () => ({ me: { user: { userId: 1 }, teams: [{ teamId: 5, teamName: 'CSCI 201 Group', role: 'MEMBER' }] } }),
}));

const project: Project = {
  projectId: 12, teamId: 5, name: 'Compass', description: 'Team tracker', targetDate: '2026-12-15',
  status: 'ACTIVE', archivedAt: null, createdBy: 1, createdAt: '2026-12-01T00:00:00Z', version: 1,
};

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <ProjectSearchBox />
      <Routes>
        <Route path="/search" element={<ProjectSearchPage />} />
        <Route path="/" element={<p>Home</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe('Project search', () => {
  it('searches from the top bar and lists matches with their team', async () => {
    const search = vi.spyOn(projectsApi, 'search').mockResolvedValue([project]);
    renderAt('/');
    fireEvent.change(screen.getByRole('searchbox', { name: 'Search projects' }), { target: { value: ' comp ' } });
    fireEvent.submit(screen.getByRole('search'));
    expect(await screen.findByRole('link', { name: 'Compass' })).toHaveAttribute('href', '/projects/12');
    expect(search).toHaveBeenCalledWith('comp');
    expect(screen.getByText(/CSCI 201 Group · Active · Due 2026-12-15/)).toBeInTheDocument();
    expect(screen.getByText('1 project matches “comp”.')).toBeInTheDocument();
  });

  it('ignores a blank search', () => {
    const search = vi.spyOn(projectsApi, 'search');
    renderAt('/');
    fireEvent.submit(screen.getByRole('search'));
    expect(screen.getByText('Home')).toBeInTheDocument();
    expect(search).not.toHaveBeenCalled();
  });

  it('says when nothing matches', async () => {
    vi.spyOn(projectsApi, 'search').mockResolvedValue([]);
    renderAt('/search?q=zzz');
    expect(await screen.findByText('No projects match “zzz”.')).toBeInTheDocument();
  });

  it('shows an error with retry', async () => {
    vi.spyOn(projectsApi, 'search')
      .mockRejectedValueOnce(new ApiError(0, 'NETWORK', 'Connection problem. Check your internet and try again.'))
      .mockResolvedValueOnce([project]);
    renderAt('/search?q=comp');
    expect(await screen.findByRole('alert')).toHaveTextContent('Connection problem');
    fireEvent.click(screen.getByRole('button', { name: /retry|try again/i }));
    expect(await screen.findByRole('link', { name: 'Compass' })).toBeInTheDocument();
  });
});
