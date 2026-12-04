import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter } from 'react-router';
import { workloadApi } from '../../api/workload';
import type { WorkloadResult } from '../../api/types';
import { WorkloadPanel } from './pages';

const row = { userId: 3, displayName: 'Alex', assignedPoints: 8, assignedShare: 0.5, expectedShare: 0.25, flag: 'OVERLOAD' as const };

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function renderPanel(scope?: 'team' | 'mine') {
  return render(
    <MemoryRouter>
      <WorkloadPanel projectId={12} scope={scope} />
    </MemoryRouter>,
  );
}

describe('WorkloadPanel', () => {
  it('shows a member only their own row from /workload/me', async () => {
    const mine = vi.spyOn(workloadApi, 'mine').mockResolvedValue({ insufficientData: false, members: [row] } satisfies WorkloadResult);
    const team = vi.spyOn(workloadApi, 'get');
    renderPanel('mine');
    expect(await screen.findByRole('rowheader', { name: 'Alex' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'My workload' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Update availability' })).toHaveAttribute('href', '/projects/12/availability');
    expect(screen.queryByRole('link', { name: 'View alerts' })).not.toBeInTheDocument();
    expect(mine).toHaveBeenCalledWith(12);
    expect(team).not.toHaveBeenCalled();
  });

  it('shows leads the whole team with an alerts link', async () => {
    vi.spyOn(workloadApi, 'get').mockResolvedValue({ insufficientData: false, members: [row, { ...row, userId: 4, displayName: 'Siya', flag: 'BALANCED' }] });
    renderPanel();
    expect(await screen.findByRole('rowheader', { name: 'Siya' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Workload' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'View alerts' })).toHaveAttribute('href', '/projects/12/alerts');
  });
});
