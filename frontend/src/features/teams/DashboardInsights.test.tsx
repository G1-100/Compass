import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { notificationsApi } from '../../api/notifications';
import { NotifyTeamPanel } from './DashboardInsights';

const members = [
  { userId: 2, displayName: 'Solomon', activeTaskCount: 0, activePoints: 0 },
  { userId: 3, displayName: 'Alex', activeTaskCount: 0, activePoints: 0 },
];

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe('NotifyTeamPanel', () => {
  it('sends to the whole team by default', async () => {
    const send = vi.spyOn(notificationsApi, 'sendCustom').mockResolvedValue(undefined);
    render(<NotifyTeamPanel projectId={12} members={members} />);
    fireEvent.change(screen.getByLabelText('Message'), { target: { value: '  Demo moved to Friday  ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send notification' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Sent to the whole team.');
    expect(send).toHaveBeenCalledWith(12, { message: 'Demo moved to Friday', recipientUserIds: [], alsoEmail: false });
    expect(screen.getByLabelText('Message')).toHaveValue('');
  });

  it('sends to chosen members with email', async () => {
    const send = vi.spyOn(notificationsApi, 'sendCustom').mockResolvedValue(undefined);
    render(<NotifyTeamPanel projectId={12} members={members} />);
    fireEvent.change(screen.getByLabelText('Message'), { target: { value: 'Please review' } });
    fireEvent.click(screen.getByLabelText('Chosen members'));
    fireEvent.click(screen.getByLabelText('Alex'));
    fireEvent.click(screen.getByLabelText('Also send by email'));
    fireEvent.click(screen.getByRole('button', { name: 'Send notification' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Sent to 1 member.');
    expect(send).toHaveBeenCalledWith(12, { message: 'Please review', recipientUserIds: [3], alsoEmail: true });
  });

  it('validates before sending', () => {
    const send = vi.spyOn(notificationsApi, 'sendCustom');
    render(<NotifyTeamPanel projectId={12} members={members} />);
    fireEvent.click(screen.getByRole('button', { name: 'Send notification' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter a message.');
    fireEvent.change(screen.getByLabelText('Message'), { target: { value: 'Hi' } });
    fireEvent.click(screen.getByLabelText('Chosen members'));
    fireEvent.click(screen.getByRole('button', { name: 'Send notification' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Choose at least one member');
    expect(send).not.toHaveBeenCalled();
  });

  it('shows the server error', async () => {
    vi.spyOn(notificationsApi, 'sendCustom').mockRejectedValue(
      new ApiError(403, 'FORBIDDEN', 'You do not have permission to do that.'),
    );
    render(<NotifyTeamPanel projectId={12} members={members} />);
    fireEvent.change(screen.getByLabelText('Message'), { target: { value: 'Hi' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send notification' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have permission to do that.');
  });
});
