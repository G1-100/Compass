import '@testing-library/jest-dom/vitest';

import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import {
  afterEach,
  beforeEach,
  describe,
  expect,
  it,
  vi,
} from 'vitest';

import { authApi } from '../../api/auth';
import { ApiError } from '../../api/client';
import { teamsApi } from '../../api/teams';
import type {
  Invitation,
  Membership,
  MeResponse,
  TeamWithRole,
} from '../../api/types';
import { useAuth } from '../../auth/AuthContext';
import { TeamMembersPage } from './pages';

// Only replace the dependencies used by this page.
// No real HTTP requests or emails are sent.
vi.mock('../../api/teams', () => ({
  teamsApi: {
    get: vi.fn(),
    listMembers: vi.fn(),
    listInvitations: vi.fn(),
    invite: vi.fn(),
    auditLog: vi.fn(),
  },
}));

vi.mock('../../api/auth', () => ({
  authApi: {
    me: vi.fn(),
  },
}));

vi.mock('../../auth/AuthContext', () => ({
  useAuth: vi.fn(),
}));

const createdAt = '2026-11-01T12:00:00Z';

const signedInLead: MeResponse = {
  user: {
    userId: 7,
    email: 'lead@usc.edu',
    displayName: 'Alex',
    systemRole: 'USER',
    activated: true,
    createdAt,
    version: 1,
  },
  teams: [
    {
      teamId: 10,
      teamName: 'Compass Team',
      role: 'LEAD',
    },
  ],
};

const team: TeamWithRole = {
  team: {
    teamId: 10,
    name: 'Compass Team',
    createdBy: 7,
    createdAt,
    version: 1,
  },
  myRole: 'LEAD',
};

const leadMembership: Membership = {
  membershipId: 100,
  teamId: 10,
  userId: 7,
  displayName: 'Alex',
  role: 'LEAD',
  joinedAt: createdAt,
  version: 1,
};

const createdInvitation: Invitation = {
  invitationId: 200,
  teamId: 10,
  teamName: 'Compass Team',
  inviteeEmail: 'new@usc.edu',
  role: 'LEAD',
  status: 'PENDING',
  invitedBy: 7,
  createdAt,
  expiresAt: '2026-11-08T12:00:00Z',
  respondedAt: null,
};

function renderMembersPage() {
  return render(
    <MemoryRouter initialEntries={['/teams/10/members']}>
      <Routes>
        <Route
          path="/teams/:teamId/members"
          element={<TeamMembersPage />}
        />
      </Routes>
    </MemoryRouter>,
  );
}

/** A promise whose completion is controlled by the test. */
function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;

  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise;
  });

  return { promise, resolve };
}

async function waitForInvitationForm() {
  const button = await screen.findByRole('button', {
    name: 'Invite',
  });

  await waitFor(() => {
    expect(screen.getByLabelText('Email address')).toBeEnabled();
  });

  expect(button).toBeDisabled();

  return button;
}

describe('Team invitation form', () => {
  beforeEach(() => {
    vi.resetAllMocks();

    vi.mocked(useAuth).mockReturnValue({
      me: signedInLead,
      loading: false,
      setMe: vi.fn(),
      signOut: vi.fn().mockResolvedValue(undefined),
      roleIn: (teamId) => (teamId === 10 ? 'LEAD' : null),
      isSystemAdmin: false,
    });

    vi.mocked(authApi.me).mockResolvedValue(signedInLead);
    vi.mocked(teamsApi.get).mockResolvedValue(team);
    vi.mocked(teamsApi.listMembers).mockResolvedValue([
      leadMembership,
    ]);

    vi.mocked(teamsApi.listInvitations).mockResolvedValue([]);

    vi.mocked(teamsApi.auditLog).mockResolvedValue({
      items: [],
      page: 1,
      pageSize: 25,
      total: 0,
    });
  });

  afterEach(() => {
    cleanup();
  });

  it('sends the selected role and email, then refreshes history', async () => {
    vi.mocked(teamsApi.invite).mockResolvedValue(
      createdInvitation,
    );

    vi.mocked(teamsApi.listInvitations)
      .mockResolvedValueOnce([])
      .mockResolvedValueOnce([createdInvitation]);

    renderMembersPage();

    const inviteButton = await waitForInvitationForm();

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: '  new@usc.edu  ' },
    });

    fireEvent.change(screen.getByLabelText('Invited role'), {
      target: { value: 'LEAD' },
    });

    fireEvent.click(inviteButton);

    await waitFor(() => {
      expect(teamsApi.invite).toHaveBeenCalledExactlyOnceWith(
        10,
        'new@usc.edu',
        'LEAD',
      );
    });

    expect(
      await screen.findByText(
        'Created an invitation for new@usc.edu.',
      ),
    ).toBeInTheDocument();

    expect(
      await screen.findByRole('heading', {
        name: 'new@usc.edu',
      }),
    ).toBeInTheDocument();

    await waitFor(() => {
      expect(teamsApi.listInvitations).toHaveBeenCalledTimes(2);
      expect(screen.getByLabelText('Email address')).toHaveValue('');
      expect(screen.getByLabelText('Invited role')).toHaveValue(
        'MEMBER',
      );
    });
  });

  it('blocks duplicate submissions while creation is pending', async () => {
    const pending = deferred<Invitation>();

    vi.mocked(teamsApi.invite).mockReturnValue(pending.promise);

    renderMembersPage();

    const inviteButton = await waitForInvitationForm();

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'new@usc.edu' },
    });

    fireEvent.change(screen.getByLabelText('Invited role'), {
      target: { value: 'LEAD' },
    });

    fireEvent.click(inviteButton);
    fireEvent.click(inviteButton);

    expect(teamsApi.invite).toHaveBeenCalledTimes(1);

    expect(
      screen.getByRole('button', {
        name: 'Creating invitation...',
      }),
    ).toBeDisabled();

    expect(screen.getByLabelText('Email address')).toBeDisabled();
    expect(screen.getByLabelText('Invited role')).toBeDisabled();

    expect(
      screen.getByRole('button', {
        name: 'Refresh invitations',
      }),
    ).toBeDisabled();

    await act(async () => {
      pending.resolve(createdInvitation);
      await pending.promise;
    });

    expect(
      await screen.findByText(
        'Created an invitation for new@usc.edu.',
      ),
    ).toBeInTheDocument();

    await waitFor(() => {
      expect(
        screen.getByRole('button', {
          name: 'Invite',
        }),
      ).toBeDisabled();
    });

    expect(teamsApi.invite).toHaveBeenCalledTimes(1);
  });

  it('shows validation errors without clearing the entered values', async () => {
    vi.mocked(teamsApi.invite).mockRejectedValue(
      new ApiError(
        400,
        'VALIDATION_FAILED',
        'Some fields need attention.',
        {
          email: 'Use an approved email address.',
        },
      ),
    );

    renderMembersPage();

    const inviteButton = await waitForInvitationForm();

    fireEvent.change(screen.getByLabelText('Email address'), {
      target: { value: 'new@usc.edu' },
    });

    fireEvent.change(screen.getByLabelText('Invited role'), {
      target: { value: 'LEAD' },
    });

    fireEvent.click(inviteButton);

    expect(
      await screen.findByText('Some fields need attention.'),
    ).toBeInTheDocument();

    expect(
      await screen.findByText('Use an approved email address.'),
    ).toBeInTheDocument();

    expect(screen.getByLabelText('Email address')).toHaveValue(
      'new@usc.edu',
    );

    expect(screen.getByLabelText('Email address')).toHaveAttribute(
      'aria-invalid',
      'true',
    );

    expect(screen.getByLabelText('Invited role')).toHaveValue(
      'LEAD',
    );

    await waitFor(() => {
      expect(
        screen.getByRole('button', {
          name: 'Invite',
        }),
      ).toBeEnabled();
    });

    expect(
      screen.queryByText(
        'Created an invitation for new@usc.edu.',
      ),
    ).not.toBeInTheDocument();

    // Validation failure should not trigger a history refresh.
    expect(teamsApi.listInvitations).toHaveBeenCalledTimes(1);
  });
});
