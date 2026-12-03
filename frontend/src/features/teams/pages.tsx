// Teams, members, invitations, projects and dashboard pages. Owner: Solomon.
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { notificationsApi } from '../../api/notifications';
import { teamsApi } from '../../api/teams';
import type { Invitation, Membership, TeamRole, TeamWithRole } from '../../api/types';
import { useAuth } from '../../auth/AuthContext';
import { TodoPage } from '../../components/TodoPage';
import styles from './TeamsPage.module.css';

interface Channel {
  id: string;
  name: string;
  role: TeamRole;
  version?: number;
  teamId?: number;
}

const previewChannels: Channel[] = [
  { id: 'csci-201', name: 'CSCI 201', role: 'LEAD' },
  { id: 'ee-250', name: 'EE 250', role: 'MEMBER' },
  { id: 'phys-151', name: 'PHYS 151', role: 'MEMBER' },
  { id: 'danc-312', name: 'DANC 312', role: 'MEMBER' },
];

function toChannel(item: TeamWithRole): Channel {
  return {
    id: String(item.team.teamId),
    teamId: item.team.teamId,
    name: item.team.name,
    role: item.myRole ?? 'MEMBER',
    version: item.team.version,
  };
}

function GroupIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="12" cy="6.5" r="3" />
      <circle cx="5.5" cy="8" r="2.2" />
      <circle cx="18.5" cy="8" r="2.2" />
      <path d="M7.5 19.5v-3.75a4.5 4.5 0 0 1 9 0v3.75z" />
      <path d="M1.5 18.5v-2.25a3.25 3.25 0 0 1 4.6-2.95 5.9 5.9 0 0 0-.6 2.45v2.75z" />
      <path d="M22.5 18.5v-2.25a3.25 3.25 0 0 0-4.6-2.95 5.9 5.9 0 0 1 .6 2.45v2.75z" />
    </svg>
  );
}

function MailIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <rect x="2.5" y="5" width="19" height="14" rx="1.5" />
      <path className="flap" d="M3.5 6.5 12 12.5l8.5-6" />
    </svg>
  );
}

function KebabIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="12" cy="5" r="1.8" />
      <circle cx="12" cy="12" r="1.8" />
      <circle cx="12" cy="19" r="1.8" />
    </svg>
  );
}

function ChannelCard({
  channel,
  onEdit,
  onDelete,
  onLeave,
}: {
  channel: Channel;
  onEdit: (channel: Channel) => void;
  onDelete: (channel: Channel) => void;
  onLeave: (channel: Channel) => void;
}) {
  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLElement>(null);

  useEffect(() => {
    if (!menuOpen) return;
    const closeOnOutsideClick = (event: PointerEvent) => {
      if (!menuRef.current?.contains(event.target as Node)) setMenuOpen(false);
    };
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setMenuOpen(false);
    };
    document.addEventListener('pointerdown', closeOnOutsideClick);
    document.addEventListener('keydown', closeOnEscape);
    return () => {
      document.removeEventListener('pointerdown', closeOnOutsideClick);
      document.removeEventListener('keydown', closeOnEscape);
    };
  }, [menuOpen]);

  const isLiveChannel = channel.teamId !== undefined;
  const channelUrl = isLiveChannel ? `/teams/${channel.teamId}` : undefined;

  return (
    <article className={styles.channelCard} ref={menuRef}>
      {channelUrl ? (
        <Link to={channelUrl} className={styles.channelLink} aria-label={`Open ${channel.name}`}>
          <div className={styles.channelPreview} />
        </Link>
      ) : (
        <div className={styles.channelPreview} aria-hidden="true" />
      )}
      <div className={styles.channelFooter}>
        <div className={styles.channelMeta}>
          <h2>{channelUrl ? <Link to={channelUrl}>{channel.name}</Link> : channel.name}</h2>
          <p>{channel.role === 'LEAD' ? 'Team Lead' : 'Member'}</p>
        </div>
        <button
          type="button"
          className={styles.moreButton}
          aria-label={`Options for ${channel.name}`}
          aria-haspopup="menu"
          aria-expanded={menuOpen}
          onClick={() => setMenuOpen((open) => !open)}
        >
          <KebabIcon />
        </button>
      </div>
      {menuOpen && (
        <div className={styles.channelMenu} role="menu" aria-label={`${channel.name} options`}>
          {channelUrl ? (
            <Link to={channelUrl} role="menuitem" onClick={() => setMenuOpen(false)}>Open channel</Link>
          ) : (
            <button type="button" role="menuitem" disabled title="Available when live channel data is connected">Open channel</button>
          )}
          {channel.role === 'LEAD' ? (
            <>
              {channelUrl ? (
                <Link to={`${channelUrl}/members`} role="menuitem" onClick={() => setMenuOpen(false)}>Manage members</Link>
              ) : (
                <button type="button" role="menuitem" disabled title="Available when live channel data is connected">Manage members</button>
              )}
              <button type="button" role="menuitem" disabled={!channelUrl} onClick={() => { setMenuOpen(false); onEdit(channel); }}>
                Edit channel
              </button>
              <button type="button" role="menuitem" className={styles.dangerMenuItem} disabled={!channelUrl} onClick={() => { setMenuOpen(false); onDelete(channel); }}>
                Delete channel
              </button>
            </>
          ) : (
            <button type="button" role="menuitem" className={styles.dangerMenuItem} disabled={!channelUrl} onClick={() => { setMenuOpen(false); onLeave(channel); }}>
              Leave channel
            </button>
          )}
        </div>
      )}
    </article>
  );
}

export function TeamsPage() {
  const [channels, setChannels] = useState<Channel[]>([]);
  const [loading, setLoading] = useState(true);
  const [dialogError, setDialogError] = useState('');
  const [createOpen, setCreateOpen] = useState(false);
  const [teamName, setTeamName] = useState('');
  const [editingChannel, setEditingChannel] = useState<Channel | null>(null);
  const [pendingAction, setPendingAction] = useState<{ type: 'delete' | 'leave'; channel: Channel } | null>(null);
  const [saving, setSaving] = useState(false);
  const [hasUnread, setHasUnread] = useState(false);

  useEffect(() => {
    let active = true;
    notificationsApi
      .unreadCount()
      .then(({ count }) => {
        if (active) setHasUnread(count > 0);
      })
      .catch(() => {
        /* Unread badge is optional; ignore until the endpoint is live. */
      });
    return () => {
      active = false;
    };
  }, []);

  function openCreateDialog() {
    setDialogError('');
    setCreateOpen(true);
  }

  useEffect(() => {
    let active = true;
    teamsApi
      .listMine()
      .then((items) => {
        if (active) setChannels(items.map(toChannel));
      }).catch((err: unknown) => {
        if (!active) return;
        setChannels(previewChannels);
        console.warn(
          err instanceof ApiError && err.code === 'NOT_IMPLEMENTED'
            ? 'Team listing is not implemented yet; showing design preview channels.'
            : 'Could not load live channels; showing design preview channels.',
          err,
        );
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  async function createTeam(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const name = teamName.trim();
    if (!name) return;
    setSaving(true);
    setDialogError('');
    try {
      const created = await teamsApi.create(name);
      setChannels((current) => [...current, toChannel(created)]);
      setTeamName('');
      setCreateOpen(false);
    } catch (err) {
      setDialogError(err instanceof Error ? `Could not create channel: ${err.message}` : 'Could not create channel');
    } finally {
      setSaving(false);
    }
  }

  async function editTeam(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!editingChannel?.teamId || editingChannel.version === undefined) return;
    const name = teamName.trim();
    if (!name) return;
    setSaving(true);
    setDialogError('');
    try {
      const updated = await teamsApi.rename(editingChannel.teamId, name, editingChannel.version);
      setChannels((current) =>
        current.map((channel) =>
          channel.teamId === updated.teamId ? { ...channel, name: updated.name, version: updated.version } : channel,
        ),
      );
      setEditingChannel(null);
    } catch (err) {
      setDialogError(err instanceof Error ? `Could not edit channel: ${err.message}` : 'Could not edit channel');
    } finally {
      setSaving(false);
    }
  }

  async function performPendingAction() {
    if (!pendingAction?.channel.teamId) return;
    setSaving(true);
    setDialogError('');
    try {
      if (pendingAction.type === 'delete') {
        await teamsApi.delete(pendingAction.channel.teamId);
      } else {
        await teamsApi.leave(pendingAction.channel.teamId);
      }
      setChannels((current) => current.filter((channel) => channel.teamId !== pendingAction.channel.teamId));
      setPendingAction(null);
    } catch (err) {
      const action = pendingAction.type === 'delete' ? 'delete' : 'leave';
      setDialogError(err instanceof Error ? `Could not ${action} channel: ${err.message}` : `Could not ${action} channel`);
    } finally {
      setSaving(false);
    }
  }

  return (
    <section className={styles.page}>
      <div className={styles.headingRow}>
        <div className={styles.heading}>
          <h1 className={styles.title}>My Channels</h1>
          <span className={styles.count}>{loading ? '...' : channels.length + 2}</span>
        </div>
        <div className={styles.quickActions}>
          <Link to="/invitations" className={styles.quickButton} aria-label="Invitations">
            <GroupIcon />
          </Link>
          <Link to="/notifications" className={styles.quickButton} aria-label={hasUnread ? 'Notifications (unread)' : 'Notifications'}>
            <MailIcon />
            {hasUnread && <span className={styles.unreadDot} aria-hidden="true" />}
          </Link>
          <button type="button" className={`${styles.quickButton} ${styles.quickCreate}`} aria-label="Create a channel" onClick={openCreateDialog}>
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14" /></svg>
          </button>
        </div>
      </div>

      <div className={styles.channelGrid}>
        {channels.map((channel) => (
          <ChannelCard
            key={channel.id}
            channel={channel}
            onEdit={(item) => {
              setDialogError('');
              setTeamName(item.name);
              setEditingChannel(item);
            }}
            onDelete={(item) => {
              setDialogError('');
              setPendingAction({ type: 'delete', channel: item });
            }}
            onLeave={(item) => {
              setDialogError('');
              setPendingAction({ type: 'leave', channel: item });
            }}
          />
        ))}

        <button type="button" className={styles.actionCard} onClick={openCreateDialog}>
          <span className={styles.actionPreview} aria-hidden="true">
            <span className={styles.actionIcon}><svg viewBox="0 0 24 24"><path d="M12 5v14M5 12h14" /></svg></span>
          </span>
          <span className={styles.actionFooter}><strong>Create</strong><small>New channel</small></span>
        </button>

        <Link to="/invitations" className={styles.actionCard}>
          <span className={styles.actionPreview} aria-hidden="true">
            <span className={`${styles.actionIcon} ${styles.actionIconFilled}`}><GroupIcon /></span>
          </span>
          <span className={styles.actionFooter}><strong>Join</strong><small>Existing channel</small></span>
        </Link>
      </div>

      {createOpen && (
        <div className={styles.modalBackdrop} role="presentation" onMouseDown={() => setCreateOpen(false)}>
          <div className={styles.modal} role="dialog" aria-modal="true" aria-labelledby="create-team-title" onMouseDown={(event) => event.stopPropagation()}>
            <h2 id="create-team-title">Create a channel</h2>
            {dialogError && <p className={styles.error} role="alert">{dialogError}</p>}
            <form onSubmit={createTeam}>
              <label htmlFor="team-name">Channel name</label>
              <input
                id="team-name"
                value={teamName}
                onChange={(event) => setTeamName(event.target.value)}
                maxLength={60}
                minLength={1}
                autoFocus
                placeholder="Enter a name"
              />
              <div className={styles.modalActions}>
                <button type="button" className={styles.cancelButton} onClick={() => setCreateOpen(false)}>Cancel</button>
                <button type="submit" className={styles.submitButton} disabled={saving || !teamName.trim()}>
                  {saving ? 'Creating...' : 'Create channel'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
      {editingChannel && (
        <div className={styles.modalBackdrop} role="presentation" onMouseDown={() => setEditingChannel(null)}>
          <div className={styles.modal} role="dialog" aria-modal="true" aria-labelledby="edit-team-title" onMouseDown={(event) => event.stopPropagation()}>
            <h2 id="edit-team-title">Edit channel</h2>
            {dialogError && <p className={styles.error} role="alert">{dialogError}</p>}
            <form onSubmit={editTeam}>
              <label htmlFor="edit-team-name">Channel name</label>
              <input id="edit-team-name" value={teamName} onChange={(event) => setTeamName(event.target.value)} maxLength={60} minLength={1} autoFocus />
              <div className={styles.modalActions}>
                <button type="button" className={styles.cancelButton} onClick={() => setEditingChannel(null)}>Cancel</button>
                <button type="submit" className={styles.submitButton} disabled={saving || !teamName.trim()}>
                  {saving ? 'Saving...' : 'Save changes'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
      {pendingAction && (
        <div className={styles.modalBackdrop} role="presentation" onMouseDown={() => setPendingAction(null)}>
          <div className={styles.modal} role="alertdialog" aria-modal="true" aria-labelledby="confirm-channel-action" onMouseDown={(event) => event.stopPropagation()}>
            <h2 id="confirm-channel-action">{pendingAction.type === 'delete' ? 'Delete channel?' : 'Leave channel?'}</h2>
            <p>
              {pendingAction.type === 'delete'
                ? `This will permanently delete ${pendingAction.channel.name} and its associated data.`
                : `You will lose access to ${pendingAction.channel.name}.`}
            </p>
            {dialogError && <p className={styles.error} role="alert">{dialogError}</p>}
            <div className={styles.modalActions}>
              <button type="button" className={styles.cancelButton} onClick={() => setPendingAction(null)}>Cancel</button>
              <button type="button" className={styles.dangerButton} disabled={saving} onClick={() => void performPendingAction()}>
                {saving ? 'Working...' : pendingAction.type === 'delete' ? 'Delete channel' : 'Leave channel'}
              </button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}

export function TeamPage() {
  return (
    <TodoPage
      title="Team"
      owner="Solomon"
      api={['teamsApi.get', 'projectsApi.listForTeam', 'projectsApi.create', 'teamsApi.rename', 'teamsApi.delete']}
      todos={['Team header with rename/delete (leads)', 'Project list with "show archived" toggle', 'Create project (leads)', 'Tabs/links: Members, Check-ins']}
    />
  );
}

export function TeamMembersPage() {
  const { teamId: teamIdParam } = useParams();
  const teamId = Number(teamIdParam);
  const validTeamId = Number.isSafeInteger(teamId) && teamId > 0 ? teamId : null;
  const { isSystemAdmin, roleIn } = useAuth();
  const canInvite = validTeamId !== null && (isSystemAdmin || roleIn(validTeamId) === 'LEAD');
  const [members, setMembers] = useState<Membership[]>([]);
  const [invitations, setInvitations] = useState<Invitation[]>([]);
  const [email, setEmail] = useState('');
  const [role, setRole] = useState<TeamRole>('MEMBER');
  const [emailError, setEmailError] = useState('');
  const [pageError, setPageError] = useState('');
  const [success, setSuccess] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [refreshing, setRefreshing] = useState(false);

  useEffect(() => {
    let active = true;
    if (validTeamId === null) {
      setPageError('This team could not be found.');
      setLoading(false);
      return;
    }

    Promise.all([
      teamsApi.listMembers(validTeamId),
      teamsApi.listInvitations(validTeamId),
    ])
      .then(([loadedMembers, loadedInvitations]) => {
        if (!active) return;
        setMembers(loadedMembers);
        setInvitations(loadedInvitations);
      })
      .catch((error: unknown) => {
        if (active) {
          setPageError(error instanceof Error ? error.message : 'Could not load team members.');
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [validTeamId]);

  async function refreshInvitations() {
    if (validTeamId === null) return;
    setRefreshing(true);
    try {
      setInvitations(await teamsApi.listInvitations(validTeamId));
    } catch (error) {
      setPageError(error instanceof Error ? error.message : 'Could not refresh invitations.');
    } finally {
      setRefreshing(false);
    }
  }

  async function inviteMember(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (validTeamId === null || saving) return;

    const inviteeEmail = email.trim();
    setSaving(true);
    setEmailError('');
    setPageError('');
    setSuccess('');
    try {
      await teamsApi.invite(validTeamId, inviteeEmail, role);
      setEmail('');
      setRole('MEMBER');
      setSuccess(`Created an invitation for ${inviteeEmail}.`);
      await refreshInvitations();
    } catch (error) {
      if (error instanceof ApiError) {
        setPageError(error.message);
        setEmailError(error.fields.email ?? '');
      } else {
        setPageError(error instanceof Error ? error.message : 'Could not create the invitation.');
      }
    } finally {
      setSaving(false);
    }
  }

  return (
    <section className={styles.page}>
      <h1 className={styles.title}>Team members</h1>
      {pageError && <p className={styles.error} role="alert">{pageError}</p>}
      {loading && <p>Loading team members...</p>}

      <section className={styles.membersSection} aria-labelledby="team-members-heading">
        <h2 id="team-members-heading">Members</h2>
        {members.length === 0 && !loading ? (
          <p>No team members found.</p>
        ) : (
          <ul className={styles.membersList}>
            {members.map((member) => (
              <li key={member.membershipId}>
                <strong>{member.displayName}</strong> — {member.role}
              </li>
            ))}
          </ul>
        )}
      </section>

      {canInvite && (
        <section className={styles.membersSection} aria-labelledby="invite-member-heading">
          <h2 id="invite-member-heading">Invite a member</h2>
          {success && <p role="status">{success}</p>}
          <form className={styles.inviteForm} onSubmit={inviteMember}>
            <label htmlFor="invite-email">Email address</label>
            <input
              id="invite-email"
              type="email"
              value={email}
              onChange={(event) => {
                setEmail(event.target.value);
                setEmailError('');
              }}
              aria-invalid={emailError ? true : undefined}
              aria-describedby={emailError ? 'invite-email-error' : undefined}
              disabled={saving}
              required
            />
            {emailError && <p id="invite-email-error" className={styles.error}>{emailError}</p>}

            <label htmlFor="invite-role">Invited role</label>
            <select
              id="invite-role"
              value={role}
              onChange={(event) => setRole(event.target.value as TeamRole)}
              disabled={saving}
            >
              <option value="MEMBER">Member</option>
              <option value="LEAD">Lead</option>
            </select>

            <div className={styles.membersActions}>
              <button type="submit" disabled={saving || loading}>
                {saving ? 'Creating invitation...' : 'Invite'}
              </button>
              <button
                type="button"
                aria-label="Refresh invitations"
                disabled={saving || refreshing}
                onClick={() => void refreshInvitations()}
              >
                Refresh invitations
              </button>
            </div>
          </form>

          <h3>Invitations</h3>
          {invitations.length === 0 ? (
            <p>No invitations found.</p>
          ) : (
            <ul className={styles.membersList}>
              {invitations.map((invitation) => (
                <li key={invitation.invitationId}>
                  <h4>{invitation.inviteeEmail}</h4>
                  <p>{invitation.role} · {invitation.status}</p>
                </li>
              ))}
            </ul>
          )}
        </section>
      )}
    </section>
  );
}

export function MyInvitationsPage() {
  return (
    <TodoPage
      title="Invitations"
      owner="Solomon"
      api={['teamsApi.myInvitations', 'teamsApi.acceptInvitation', 'teamsApi.declineInvitation']}
      todos={['Pending invitations sent to my email', 'Accept / decline']}
    />
  );
}

export function DashboardPage() {
  return (
    <TodoPage
      title="Project dashboard"
      owner="Solomon"
      api={['projectsApi.dashboard', 'projectsApi.update', 'projectsApi.archive']}
      todos={[
        'Project progress, team assignments, upcoming deadlines, milestones with status, my tasks',
        'Highlight approaching/overdue milestones',
        'Slots for <WorkloadPanel> (Liv) and <GuestLinksPanel> (Ramanjot) for leads',
        'Links to Tasks, Sprints, Milestones',
      ]}
    />
  );
}
