// Teams, members, invitations, projects and dashboard pages. Owner: Solomon.
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { notificationsApi } from '../../api/notifications';
import { projectsApi } from '../../api/projects';
import { teamsApi } from '../../api/teams';
import { authApi } from '../../api/auth';
import { useAuth } from '../../auth/AuthContext';
import { GuestLinksPanel } from '../guest/pages';
import { WorkloadPanel } from '../workload/pages';
import { ActivityPanel, AlertsSummaryPanel, CheckinCompletionPanel, NotifyTeamPanel } from './DashboardInsights';
import type {
  AuditEvent,
  DashboardView,
  Invitation,
  Membership,
  Page,
  Project,
  ProjectStatus,
  TeamRole,
  TeamWithRole,
} from '../../api/types';
import dashboardStyles from './DashboardPage.module.css';
import styles from './TeamsPage.module.css';

interface Channel {
  id: string;
  name: string;
  role: TeamRole | null;
  version?: number;
  teamId?: number;
}

function toChannel(item: TeamWithRole): Channel {
  return {
    id: String(item.team.teamId),
    teamId: item.team.teamId,
    name: item.team.name,
    role: item.myRole,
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

const PROJECT_STATUS_LABEL: Record<ProjectStatus, string> = {
  PLANNING: 'Planning',
  ACTIVE: 'Active',
  ON_HOLD: 'On hold',
  COMPLETED: 'Completed',
};

const COVER_TONES = ['toneLime', 'toneBlue', 'toneOrange', 'tonePink', 'toneYellow', 'toneForest'] as const;

/** A team's cover: a stable accent colour from its name, its initials, and two soft shapes. */
function toneFor(name: string): (typeof COVER_TONES)[number] {
  let hash = 0;
  for (const ch of name) hash = (hash * 31 + ch.charCodeAt(0)) | 0;
  return COVER_TONES[Math.abs(hash) % COVER_TONES.length];
}

function initialsFor(name: string): string {
  const words = name.trim().split(/\s+/).filter(Boolean);
  if (words.length === 0) return '?';
  return (words.length > 1 ? words[0][0] + words[words.length - 1][0] : words[0].slice(0, 2)).toUpperCase();
}

function TeamCover({ name }: { name: string }) {
  const tone = toneFor(name);
  const words = name.trim().split(/\s+/).filter(Boolean);
  const initials = (words.length > 1 ? words[0][0] + words[1][0] : name.slice(0, 2)).toUpperCase();
  return (
    <div className={`${styles.channelPreview} ${styles[tone]}`} aria-hidden="true">
      <span className={styles.coverShapeA} />
      <span className={styles.coverShapeB} />
      <span className={styles.coverInitials}>{initials}</span>
    </div>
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
  const { isSystemAdmin } = useAuth();

  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLElement>(null);

  useEffect(() => {
    if (!menuOpen) return;

    const closeOnOutsideClick = (event: PointerEvent) => {
      if (!menuRef.current?.contains(event.target as Node)) {
        setMenuOpen(false);
      }
    };

    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setMenuOpen(false);
      }
    };

    document.addEventListener(
      'pointerdown',
      closeOnOutsideClick,
    );
    document.addEventListener('keydown', closeOnEscape);

    return () => {
      document.removeEventListener(
        'pointerdown',
        closeOnOutsideClick,
      );
      document.removeEventListener(
        'keydown',
        closeOnEscape,
      );
    };
  }, [menuOpen]);

  const channelUrl =
    channel.teamId !== undefined
      ? `/teams/${channel.teamId}`
      : undefined;

  const canManage =
    isSystemAdmin || channel.role === 'LEAD';

  const isMember = channel.role !== null;

  const roleLabel =
    channel.role === 'LEAD'
      ? 'Team Lead'
      : channel.role === 'MEMBER'
        ? 'Member'
        : isSystemAdmin
          ? 'Administrator — not a member'
          : 'Not a member';

  return (
    <article
      className={styles.channelCard}
      ref={menuRef}
    >
      {channelUrl ? (
        <Link
          to={channelUrl}
          className={styles.channelLink}
          aria-label={`Open ${channel.name}`}
        >
          <TeamCover name={channel.name} />
        </Link>
      ) : (
        <TeamCover name={channel.name} />
      )}

      <div className={styles.channelFooter}>
        <div className={styles.channelMeta}>
          <h2>
            {channelUrl ? (
              <Link to={channelUrl}>{channel.name}</Link>
            ) : (
              channel.name
            )}
          </h2>

          <p>{roleLabel}</p>
        </div>

        <button
          type="button"
          className={styles.moreButton}
          aria-label={`Options for ${channel.name}`}
          aria-haspopup="menu"
          aria-expanded={menuOpen}
          onClick={() =>
            setMenuOpen((current) => !current)
          }
        >
          <KebabIcon />
        </button>
      </div>

      {menuOpen && (
        <div
          className={styles.channelMenu}
          role="menu"
          aria-label={`${channel.name} options`}
        >
          {channelUrl ? (
            <Link
              to={channelUrl}
              role="menuitem"
              onClick={() => setMenuOpen(false)}
            >
              Open channel
            </Link>
          ) : (
            <button
              type="button"
              role="menuitem"
              disabled
            >
              Open channel
            </button>
          )}

          {canManage && (
            <>
              {channelUrl ? (
                <Link
                  to={`${channelUrl}/members`}
                  role="menuitem"
                  onClick={() => setMenuOpen(false)}
                >
                  Manage members
                </Link>
              ) : (
                <button
                  type="button"
                  role="menuitem"
                  disabled
                >
                  Manage members
                </button>
              )}

              <button
                type="button"
                role="menuitem"
                disabled={!channelUrl}
                onClick={() => {
                  setMenuOpen(false);
                  onEdit(channel);
                }}
              >
                Edit channel
              </button>

              <button
                type="button"
                role="menuitem"
                className={styles.dangerMenuItem}
                disabled={!channelUrl}
                onClick={() => {
                  setMenuOpen(false);
                  onDelete(channel);
                }}
              >
                Delete channel
              </button>
            </>
          )}

          {isMember && (
            <button
              type="button"
              role="menuitem"
              className={styles.dangerMenuItem}
              disabled={!channelUrl}
              onClick={() => {
                setMenuOpen(false);
                onLeave(channel);
              }}
            >
              Leave channel
            </button>
          )}
        </div>
      )}
    </article>
  );
}

export function TeamsPage() {
  const { me, setMe } = useAuth();

  // Async requests must use the latest authentication state,
  // not the state captured when the request started.
  const latestMeRef = useRef(me);
  
  useEffect(() => {
    latestMeRef.current = me;
  }, [me]);
  
  function updateCachedTeams(
    expectedUserId: number | undefined,
    update: (
      teams: NonNullable<typeof me>['teams'],
    ) => NonNullable<typeof me>['teams'],
  ) {
    const current = latestMeRef.current;
  
    // Do not restore a signed-out session or change another user's state.
    if (!current || current.user.userId !== expectedUserId) {
      return;
    }
  
    const updated = {
      ...current,
      teams: update(current.teams),
    };
  
    latestMeRef.current = updated;
    setMe(updated);
  }
  
  const [channels, setChannels] = useState<Channel[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  const [dialogError, setDialogError] = useState('');
  const [createOpen, setCreateOpen] = useState(false);
  const [teamName, setTeamName] = useState('');
  const [editingChannel, setEditingChannel] = useState<Channel | null>(null);

  const [pendingAction, setPendingAction] = useState<{
    type: 'delete' | 'leave';
    channel: Channel;
  } | null>(null);

  const [saving, setSaving] = useState(false);
  const [hasUnread, setHasUnread] = useState(false);
  const [renameConflict, setRenameConflict] = useState(false);
  const [needsReload, setNeedsReload] = useState(false);

  // Unlike state alone, this changes immediately and blocks rapid clicks.
  const submittingRef = useRef(false);

  useEffect(() => {
    let active = true;

    notificationsApi
      .unreadCount()
      .then(({ count }) => {
        if (active) setHasUnread(count > 0);
      })
      .catch(() => {
        // The notification badge is optional.
      });

    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setLoadError('');

    teamsApi
      .listMine()
      .then((items) => {
        if (active) setChannels(items.map(toChannel));
      })
      .catch((error: unknown) => {
        if (!active) return;

        setChannels([]);
        setLoadError(
          error instanceof Error
            ? error.message
            : 'Could not load your channels.',
        );
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [reloadKey]);

  function beginSubmission(): boolean {
    if (submittingRef.current || loading || needsReload) {
      return false;
    }

    submittingRef.current = true;
    setSaving(true);
    setDialogError('');
    return true;
  }

  function endSubmission() {
    submittingRef.current = false;
    setSaving(false);
  }

  function handleMutationError(error: unknown, fallback: string) {
    if (
      error instanceof ApiError &&
      (error.code === 'TIMEOUT' || error.code === 'NETWORK')
    ) {
      setNeedsReload(true);
      setDialogError(
        'The connection was interrupted. Your change may already have ' +
          'been saved. Reload the page and check the result before trying again.',
      );
      return;
    }

    setDialogError(
      error instanceof Error ? error.message : fallback,
    );
  }

  function resetDialog() {
    setDialogError('');
    setRenameConflict(false);
  }

  function openCreateDialog() {
    if (submittingRef.current || loading || needsReload) return;

    resetDialog();
    setTeamName('');
    setCreateOpen(true);
  }

  function closeDialogs() {
    if (submittingRef.current) return;

    setCreateOpen(false);
    setEditingChannel(null);
    setPendingAction(null);
    resetDialog();
  }

  function validateName(): string | null {
    const name = teamName.trim();

    if (!name) {
      setDialogError('Enter a channel name.');
      return null;
    }

    // Match the backend's Unicode code-point length calculation.
    if (Array.from(name).length > 60) {
      setDialogError('Channel name must be at most 60 characters.');
      return null;
    }

    return name;
  }

  async function createTeam(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
  
    const name = validateName();
    if (name === null || !beginSubmission()) return;
  
    const requestingUserId = latestMeRef.current?.user.userId;
  
    try {
      const created = await teamsApi.create(name);
  
      setChannels((current) => [
        ...current,
        toChannel(created),
      ]);
  
      const role = created.myRole;
  
      if (role !== null) {
        updateCachedTeams(requestingUserId, (teams) => [
          ...teams.filter(
            (team) => team.teamId !== created.team.teamId,
          ),
          {
            teamId: created.team.teamId,
            teamName: created.team.name,
            role,
          },
        ]);
      }
  
      setTeamName('');
      setCreateOpen(false);
    } catch (error: unknown) {
      handleMutationError(error, 'Could not create channel.');
    } finally {
      endSubmission();
    }
  }

  async function editTeam(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
  
    const selected = editingChannel;
  
    if (
      selected?.teamId === undefined ||
      selected.version === undefined ||
      renameConflict
    ) {
      return;
    }
  
    const name = validateName();
    if (name === null || !beginSubmission()) return;
  
    const requestingUserId = latestMeRef.current?.user.userId;
  
    try {
      const updated = await teamsApi.rename(
        selected.teamId,
        name,
        selected.version,
      );
  
      setChannels((current) =>
        current.map((channel) =>
          channel.teamId === updated.teamId
            ? {
                ...channel,
                name: updated.name,
                version: updated.version,
              }
            : channel,
        ),
      );
  
      updateCachedTeams(requestingUserId, (teams) =>
        teams.map((team) =>
          team.teamId === updated.teamId
            ? {
                ...team,
                teamName: updated.name,
              }
            : team,
        ),
      );
  
      setEditingChannel(null);
    } catch (error: unknown) {
      if (error instanceof ApiError && error.isVersionConflict) {
        setRenameConflict(true);
        setDialogError(
          'Someone else changed this channel. Load the latest version, ' +
            'review it, and then save again. Your typed name will be kept.',
        );
      } else {
        handleMutationError(error, 'Could not rename channel.');
      }
    } finally {
      endSubmission();
    }
  }
  
  async function loadLatestVersion() {
    const teamId = editingChannel?.teamId;
    if (teamId === undefined || !beginSubmission()) return;

    try {
      const latest = await teamsApi.get(teamId);
      const channel = toChannel(latest);

      setChannels((current) =>
        current.map((item) =>
          item.teamId === teamId ? channel : item,
        ),
      );

      setEditingChannel(channel);
      setRenameConflict(false);
      setDialogError(
        `Latest saved name: "${channel.name}". ` +
          'Your typed name is still in the field. Review it before saving.',
      );
    } catch (error: unknown) {
      // This is a read request, so failure does not mean a mutation
      // might have occurred. Keep saving blocked by renameConflict.
      setDialogError(
        error instanceof Error
          ? error.message
          : 'Could not load the latest channel version.',
      );
    } finally {
      endSubmission();
    }
  }

  async function performPendingAction() {
    const action = pendingAction;
    const teamId = action?.channel.teamId;
  
    if (!action || teamId === undefined || !beginSubmission()) {
      return;
    }
  
    const requestingUserId = latestMeRef.current?.user.userId;
  
    try {
      if (action.type === 'delete') {
        await teamsApi.delete(teamId);
      } else {
        await teamsApi.leave(teamId);
      }
  
      updateCachedTeams(requestingUserId, (teams) =>
        teams.filter((team) => team.teamId !== teamId),
      );
  
      const currentUser = latestMeRef.current;
      const administratorLeft =
        action.type === 'leave' &&
        currentUser?.user.userId === requestingUserId &&
        currentUser?.user.systemRole === 'SYSTEM_ADMIN';
  
      setChannels((current) =>
        administratorLeft
          ? current.map((channel) =>
              channel.teamId === teamId
                ? { ...channel, role: null }
                : channel,
            )
          : current.filter((channel) => channel.teamId !== teamId),
      );
  
      setPendingAction(null);
    } catch (error: unknown) {
      handleMutationError(
        error,
        `Could not ${action.type} channel.`,
      );
    } finally {
      endSubmission();
    }
  }

  const actionsDisabled = loading || saving || needsReload;

  return (
    <section className={styles.page}>
      <div className={styles.headingRow}>
        <div>
          <p className="eyebrow">Your workspace</p>
          <div className={styles.heading}>
            <h1 className={styles.title}>My Channels</h1>

            <span className={styles.count}>
              {loading ? '...' : loadError ? '—' : channels.length}
            </span>
          </div>
          <p className={styles.subtitle}>
            Every team you belong to. Open one to see its projects, people and check-ins.
          </p>
        </div>

        <div className={styles.quickActions}>
          <Link
            to="/invitations"
            className={styles.quickButton}
            aria-label="Invitations"
          >
            <GroupIcon />
          </Link>

          <Link
            to="/notifications"
            className={styles.quickButton}
            aria-label={
              hasUnread ? 'Notifications (unread)' : 'Notifications'
            }
          >
            <MailIcon />

            {hasUnread && (
              <span
                className={styles.unreadDot}
                aria-hidden="true"
              />
            )}
          </Link>

          <button
            type="button"
            className={`${styles.quickButton} ${styles.quickCreate}`}
            aria-label="Create a channel"
            disabled={actionsDisabled}
            onClick={openCreateDialog}
          >
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M12 5v14M5 12h14" />
            </svg>
          </button>
        </div>
      </div>

      {loading && <p role="status">Loading channels...</p>}

      {loadError && (
        <div role="alert">
          <p className={styles.error}>{loadError}</p>

          <button
            type="button"
            onClick={() => setReloadKey((current) => current + 1)}
          >
            Retry
          </button>
        </div>
      )}

      {needsReload && (
        <div role="alert">
          <p className={styles.error}>
            Reload this page to check whether your last change succeeded.
          </p>

          <button
            type="button"
            disabled={saving}
            onClick={() => window.location.reload()}
          >
            Reload page
          </button>
        </div>
      )}

      {!loading && !loadError && channels.length === 0 && (
        <p>
          You do not belong to any channels yet.
          Create one or check your invitations.
        </p>
      )}

      <div className={styles.channelGrid}>
        {!loading &&
          !loadError &&
          channels.map((channel) => (
            <ChannelCard
              key={channel.id}
              channel={channel}
              onEdit={(item) => {
                if (actionsDisabled || submittingRef.current) return;

                resetDialog();
                setTeamName(item.name);
                setEditingChannel(item);
              }}
              onDelete={(item) => {
                if (actionsDisabled || submittingRef.current) return;

                resetDialog();
                setPendingAction({
                  type: 'delete',
                  channel: item,
                });
              }}
              onLeave={(item) => {
                if (actionsDisabled || submittingRef.current) return;

                resetDialog();
                setPendingAction({
                  type: 'leave',
                  channel: item,
                });
              }}
            />
          ))}

        <button
          type="button"
          className={styles.actionCard}
          disabled={actionsDisabled}
          onClick={openCreateDialog}
        >
          <span className={styles.actionPreview} aria-hidden="true">
            <span className={styles.actionIcon}>
              <svg viewBox="0 0 24 24">
                <path d="M12 5v14M5 12h14" />
              </svg>
            </span>
          </span>

          <span className={styles.actionFooter}>
            <strong>Create</strong>
            <small>New channel</small>
          </span>
        </button>

        <Link to="/invitations" className={styles.actionCard}>
          <span className={styles.actionPreview} aria-hidden="true">
            <span
              className={`${styles.actionIcon} ${styles.actionIconFilled}`}
            >
              <GroupIcon />
            </span>
          </span>

          <span className={styles.actionFooter}>
            <strong>Join</strong>
            <small>Existing channel</small>
          </span>
        </Link>
      </div>

      {createOpen && (
        <div
          className={styles.modalBackdrop}
          role="presentation"
          onMouseDown={closeDialogs}
        >
          <div
            className={styles.modal}
            role="dialog"
            aria-modal="true"
            aria-labelledby="create-team-title"
            aria-busy={saving}
            onMouseDown={(event) => event.stopPropagation()}
          >
            <h2 id="create-team-title">Create a channel</h2>

            {dialogError && (
              <p className={styles.error} role="alert">
                {dialogError}
              </p>
            )}

            <form onSubmit={createTeam}>
              <label htmlFor="team-name">Channel name</label>

              <input
                id="team-name"
                value={teamName}
                onChange={(event) => setTeamName(event.target.value)}
                disabled={saving || needsReload}
                required
                autoFocus
                placeholder="Enter a name"
              />

              <div className={styles.modalActions}>
                <button
                  type="button"
                  className={styles.cancelButton}
                  disabled={saving}
                  onClick={closeDialogs}
                >
                  Cancel
                </button>

                <button
                  type="submit"
                  className={styles.submitButton}
                  disabled={actionsDisabled || !teamName.trim()}
                >
                  {saving ? 'Creating...' : 'Create channel'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {editingChannel && (
        <div
          className={styles.modalBackdrop}
          role="presentation"
          onMouseDown={closeDialogs}
        >
          <div
            className={styles.modal}
            role="dialog"
            aria-modal="true"
            aria-labelledby="edit-team-title"
            aria-busy={saving}
            onMouseDown={(event) => event.stopPropagation()}
          >
            <h2 id="edit-team-title">Edit channel</h2>

            {dialogError && (
              <p className={styles.error} role="alert">
                {dialogError}
              </p>
            )}

            {renameConflict && (
              <button
                type="button"
                disabled={saving || needsReload}
                onClick={() => void loadLatestVersion()}
              >
                {saving ? 'Loading...' : 'Load latest version'}
              </button>
            )}

            <form onSubmit={editTeam}>
              <label htmlFor="edit-team-name">Channel name</label>

              <input
                id="edit-team-name"
                value={teamName}
                onChange={(event) => setTeamName(event.target.value)}
                disabled={saving || needsReload}
                required
                autoFocus
              />

              <div className={styles.modalActions}>
                <button
                  type="button"
                  className={styles.cancelButton}
                  disabled={saving}
                  onClick={closeDialogs}
                >
                  Cancel
                </button>

                <button
                  type="submit"
                  className={styles.submitButton}
                  disabled={
                    actionsDisabled ||
                    renameConflict ||
                    !teamName.trim()
                  }
                >
                  {saving ? 'Saving...' : 'Save changes'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {pendingAction && (
        <div
          className={styles.modalBackdrop}
          role="presentation"
          onMouseDown={closeDialogs}
        >
          <div
            className={styles.modal}
            role="alertdialog"
            aria-modal="true"
            aria-labelledby="confirm-channel-action"
            aria-busy={saving}
            onMouseDown={(event) => event.stopPropagation()}
          >
            <h2 id="confirm-channel-action">
              {pendingAction.type === 'delete'
                ? 'Delete channel?'
                : 'Leave channel?'}
            </h2>

            <p>
              {pendingAction.type === 'delete'
                ? `This will permanently delete ${pendingAction.channel.name} and its associated data.`
                : `You will lose access to ${pendingAction.channel.name}.`}
            </p>

            {dialogError && (
              <p className={styles.error} role="alert">
                {dialogError}
              </p>
            )}

            <div className={styles.modalActions}>
              <button
                type="button"
                className={styles.cancelButton}
                disabled={saving}
                onClick={closeDialogs}
              >
                Cancel
              </button>

              <button
                type="button"
                className={styles.dangerButton}
                disabled={actionsDisabled}
                onClick={() => void performPendingAction()}
              >
                {saving
                  ? 'Working...'
                  : pendingAction.type === 'delete'
                    ? 'Delete channel'
                    : 'Leave channel'}
              </button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}

export function TeamPage() {
  const { teamId: rawTeamId } = useParams();
  const teamId = Number(rawTeamId);

  if (
    !rawTeamId ||
    !/^[1-9]\d*$/.test(rawTeamId) ||
    !Number.isSafeInteger(teamId)
  ) {
    return (
      <section className={styles.page}>
        <h1 className={styles.title}>Team</h1>
        <p className={styles.error} role="alert">
          Invalid team ID.
        </p>
        <Link to="/teams">Back to teams</Link>
      </section>
    );
  }

  // Reset page state when navigating directly between teams.
  return <TeamPageContent key={teamId} teamId={teamId} />;
}

function TeamPageContent({ teamId }: { teamId: number }) {
  const { isSystemAdmin } = useAuth();

  const [team, setTeam] = useState<TeamWithRole | null>(null);
  const [projects, setProjects] = useState<Project[]>([]);
  const [includeArchived, setIncludeArchived] = useState(false);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [targetDate, setTargetDate] = useState('');
  const [status, setStatus] = useState<ProjectStatus>('ACTIVE');

  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');
  const [createdProject, setCreatedProject] = useState<Project | null>(
    null,
  );

  const submittingRef = useRef(false);
  const mountedRef = useRef(false);

  useEffect(() => {
    mountedRef.current = true;

    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setLoadError('');

    Promise.all([
      teamsApi.get(teamId),
      projectsApi.listForTeam(teamId, includeArchived),
    ])
      .then(([loadedTeam, loadedProjects]) => {
        if (!active) return;

        setTeam(loadedTeam);
        setProjects(loadedProjects);
      })
      .catch((error: unknown) => {
        if (!active) return;

        setLoadError(
          error instanceof Error
            ? `Could not load this team: ${error.message}`
            : 'Could not load this team.',
        );
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [teamId, includeArchived, reloadKey]);

  const canManage =
    isSystemAdmin || team?.myRole === 'LEAD';

  async function createProject(
    event: FormEvent<HTMLFormElement>,
  ) {
    event.preventDefault();

    if (
      submittingRef.current ||
      loading ||
      loadError ||
      !canManage
    ) {
      return;
    }

    const cleanedName = name.trim();
    const cleanedDescription = description.trim();

    setFormError('');

    // Match the backend's Unicode code-point length checks.
    if (!cleanedName) {
      setFormError('Project name is required.');
      return;
    }

    if (Array.from(cleanedName).length > 100) {
      setFormError(
        'Project name must be at most 100 characters.',
      );
      return;
    }

    if (Array.from(cleanedDescription).length > 2000) {
      setFormError(
        'Description must be at most 2,000 characters.',
      );
      return;
    }

    submittingRef.current = true;
    setSaving(true);
    setNotice('');
    setCreatedProject(null);

    try {
      const created = await projectsApi.create(teamId, {
        name: cleanedName,
        description: cleanedDescription || undefined,
        targetDate: targetDate || undefined,
        status,
      });

      if (!mountedRef.current) return;

      setName('');
      setDescription('');
      setTargetDate('');
      setStatus('ACTIVE');

      setCreatedProject(created);
      setNotice(`Created project "${created.name}".`);

      // Reload from the server rather than inventing list ordering.
      setReloadKey((current) => current + 1);
    } catch (error: unknown) {
      if (!mountedRef.current) return;

      setFormError(
        error instanceof Error
          ? `Could not create project: ${error.message}`
          : 'Could not create project.',
      );
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setSaving(false);
      }
    }
  }

  function changeStatus(value: string) {
    if (
      value === 'PLANNING' ||
      value === 'ACTIVE' ||
      value === 'ON_HOLD' ||
      value === 'COMPLETED'
    ) {
      setStatus(value);
    }
  }

  const roleLabel = team?.myRole === 'LEAD'
    ? 'Team lead'
    : team?.myRole === 'MEMBER'
      ? 'Member'
      : isSystemAdmin
        ? 'System administrator — not a team member'
        : 'No team membership';

  const statusTone: Record<ProjectStatus, string> = {
    PLANNING: 'pill pill-blue',
    ACTIVE: 'pill pill-lime',
    ON_HOLD: 'pill pill-warning',
    COMPLETED: 'pill pill-positive',
  };

  return (
    <section className={styles.page}>
      <p className={styles.backRow}>
        <Link to="/teams" className={styles.backLink}>
          <span aria-hidden="true">← </span>Back to teams
        </Link>
      </p>

      <header className={`${styles.banner} ${styles[toneFor(team?.team.name ?? 'Team')]}`}>
        <span className={styles.coverShapeA} aria-hidden="true" />
        <div className={styles.bannerBody}>
          <p className={styles.bannerEyebrow}>Team</p>
          <h1 className={styles.bannerTitle}>
            {team?.team.name ?? 'Team'}
          </h1>
          {team && <p className={styles.bannerRole}>Your role: {roleLabel}</p>}
        </div>
        {team && (
          <nav aria-label="Team navigation" className={styles.bannerNav}>
            <Link to={`/teams/${teamId}/members`} className="btn btn-dark">
              Members
            </Link>
            <Link to={`/teams/${teamId}/checkins`} className="btn">
              Check-ins
            </Link>
          </nav>
        )}
      </header>

      {notice && <p role="status" className={styles.notice}>{notice}</p>}

      {createdProject && (
        <p>
          <Link to={`/projects/${createdProject.projectId}`}>
            Open {createdProject.name}
          </Link>
        </p>
      )}

      {loading ? (
        <p role="status" className="muted">Loading team and projects...</p>
      ) : loadError ? (
        <div className={styles.errorCard}>
          <p className={styles.error} role="alert">
            {loadError}
          </p>

          <button
            type="button"
            className={styles.cancelButton}
            onClick={() => setReloadKey((current) => current + 1)}
          >
            Retry
          </button>
        </div>
      ) : team ? (
        <>
          <section aria-labelledby="team-projects-title" className={styles.section}>
            <div className={styles.sectionHead}>
              <div>
                <h2 id="team-projects-title" className={styles.sectionTitle}>Projects</h2>
                <p className={styles.sectionHint}>
                  {projects.length === 1 ? '1 project' : `${projects.length} projects`}
                  {includeArchived ? ', including archived' : ''}
                </p>
              </div>

              <div className={styles.sectionTools}>
                <label className={styles.toggle}>
                  <input
                    type="checkbox"
                    checked={includeArchived}
                    disabled={saving}
                    onChange={(event) =>
                      setIncludeArchived(event.target.checked)
                    }
                  />
                  {' '}Show archived projects
                </label>

                <button
                  type="button"
                  className={styles.cancelButton}
                  disabled={saving}
                  onClick={() =>
                    setReloadKey((current) => current + 1)
                  }
                >
                  Refresh projects
                </button>
              </div>
            </div>

            {projects.length === 0 ? (
              <div className={styles.emptyCard}>
                <strong>No projects yet</strong>
                <p>
                  {includeArchived
                    ? 'This team has no projects.'
                    : 'This team has no unarchived projects.'}
                </p>
              </div>
            ) : (
              <ul aria-label="Team projects" className={styles.projectGrid}>
                {projects.map((project) => (
                  <li key={project.projectId}>
                    <article
                      aria-labelledby={`project-${project.projectId}`}
                      className={styles.projectCard}
                    >
                      <div className={styles.projectTop}>
                        <span className={statusTone[project.status]}>
                          <span className={styles.srOnly}>Status: </span>
                          {PROJECT_STATUS_LABEL[project.status]}
                        </span>
                        {project.archivedAt !== null && (
                          <span className="pill">Archived</span>
                        )}
                      </div>

                      <h3 id={`project-${project.projectId}`} className={styles.projectName}>
                        <Link
                          to={`/projects/${project.projectId}`}
                        >
                          {project.name}
                        </Link>
                      </h3>

                      <p className={styles.projectDescription}>
                        {project.description || 'No description yet.'}
                      </p>

                      <p className={styles.projectFoot}>
                        Target date:{' '}
                        {project.targetDate ? (
                          <time dateTime={project.targetDate}>
                            {project.targetDate}
                          </time>
                        ) : (
                          'Not set'
                        )}
                        <span aria-hidden="true" className={styles.projectArrow}>→</span>
                      </p>
                    </article>
                  </li>
                ))}
              </ul>
            )}
          </section>

          {canManage && (
            <section aria-labelledby="create-project-title" className={styles.formCard}>
              <h2 id="create-project-title" className={styles.sectionTitle}>
                Create a project
              </h2>
              <p className={styles.sectionHint}>Projects hold the team's tasks, sprints and milestones.</p>

              {formError && (
                <p className={styles.error} role="alert">
                  {formError}
                </p>
              )}

              <form onSubmit={createProject} aria-busy={saving}>
                <fieldset disabled={saving} className={styles.formGrid}>
                  <legend className={styles.srOnly}>Project details</legend>

                  <p className={styles.fieldWide}>
                    <label htmlFor="project-name">
                      Name — required, up to 100 characters
                    </label>
                    <input
                      id="project-name"
                      name="name"
                      value={name}
                      onChange={(event) =>
                        setName(event.target.value)
                      }
                      placeholder="e.g. Spring launch"
                      required
                    />
                  </p>

                  <p className={styles.fieldWide}>
                    <label htmlFor="project-description">
                      Description — up to 2,000 characters
                    </label>
                    <textarea
                      id="project-description"
                      name="description"
                      value={description}
                      onChange={(event) =>
                        setDescription(event.target.value)
                      }
                      rows={3}
                      placeholder="What is this project for?"
                    />
                  </p>

                  <p className={styles.field}>
                    <label htmlFor="project-target-date">
                      Target date — optional
                    </label>
                    <input
                      id="project-target-date"
                      name="targetDate"
                      type="date"
                      value={targetDate}
                      onChange={(event) =>
                        setTargetDate(event.target.value)
                      }
                    />
                  </p>

                  <p className={styles.field}>
                    <label htmlFor="project-status">
                      Initial status
                    </label>
                    <select
                      id="project-status"
                      name="status"
                      value={status}
                      onChange={(event) =>
                        changeStatus(event.target.value)
                      }
                    >
                      <option value="PLANNING">Planning</option>
                      <option value="ACTIVE">Active</option>
                      <option value="ON_HOLD">On hold</option>
                      <option value="COMPLETED">Completed</option>
                    </select>
                  </p>

                  <div className={styles.formActions}>
                    <button
                      type="submit"
                      className={styles.submitButton}
                      disabled={saving || !name.trim()}
                    >
                      {saving ? 'Creating...' : 'Create project'}
                    </button>
                  </div>
                </fieldset>
              </form>
            </section>
          )}
        </>
      ) : null}
    </section>
  );
}

export function TeamMembersPage() {
  const { teamId: rawTeamId } = useParams();
  const { me } = useAuth();

  const teamId = Number(rawTeamId);

  if (
    !rawTeamId ||
    !/^[1-9]\d*$/.test(rawTeamId) ||
    !Number.isSafeInteger(teamId)
  ) {
    return (
      <section className={styles.page}>
        <h1 className={styles.title}>Team members</h1>

        <p className={styles.error} role="alert">
          Invalid team ID.
        </p>

        <Link to="/teams">Back to teams</Link>
      </section>
    );
  }

  return (
    <TeamMembersContent
      key={`${teamId}:${me?.user.userId ?? 'signed-out'}`}
      teamId={teamId}
    />
  );
}

function TeamMembersContent({ teamId }: { teamId: number }) {
  const { me, setMe, isSystemAdmin } = useAuth();
  const navigate = useNavigate();

  const [team, setTeam] = useState<TeamWithRole | null>(null);
  const [members, setMembers] = useState<Membership[]>([]);
  const [selectedRoles, setSelectedRoles] = useState<
    Record<number, TeamRole>
  >({});

  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [actionError, setActionError] = useState('');
  const [notice, setNotice] = useState('');
  const [reloadKey, setReloadKey] = useState(0);
  const [needsReload, setNeedsReload] = useState(false);

  const [pendingOperation, setPendingOperation] = useState<{
    userId: number;
    type: 'role' | 'remove' | 'leave';
  } | null>(null);

  const [memberToRemove, setMemberToRemove] =
    useState<Membership | null>(null);

  const [leaveConfirmOpen, setLeaveConfirmOpen] = useState(false);

  const [conflict, setConflict] = useState<{
    memberName: string;
    latest: string | null;
  } | null>(null);

  const submittingRef = useRef(false);
  const mountedRef = useRef(false);

  useEffect(() => {
    mountedRef.current = true;

    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setLoadError('');

    Promise.all([
      teamsApi.get(teamId),
      teamsApi.listMembers(teamId),
      authApi.me(),
    ])
      .then(([loadedTeam, loadedMembers, updatedMe]) => {
        if (!active) return;

        const roles: Record<number, TeamRole> = {};

        for (const member of loadedMembers) {
          roles[member.userId] = member.role;
        }

        setTeam(loadedTeam);
        setMembers(loadedMembers);
        setSelectedRoles(roles);
        setNeedsReload(false);
        setConflict(null);
        setMemberToRemove(null);
        setLeaveConfirmOpen(false);
        setMe(updatedMe);
      })
      .catch((error: unknown) => {
        if (!active) return;

        setLoadError(
          error instanceof Error
            ? `Could not load team members: ${error.message}`
            : 'Could not load team members.',
        );
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [teamId, reloadKey, setMe]);

  const canManage =
    isSystemAdmin || team?.myRole === 'LEAD';

  const myMembership = members.find(
    (member) => member.userId === me?.user.userId,
  );

  const busy = pendingOperation !== null;

  const editingDisabled =
    busy ||
    loading ||
    needsReload ||
    conflict !== null ||
    memberToRemove !== null ||
    leaveConfirmOpen;

  function reloadMembers() {
    if (submittingRef.current) return;

    setActionError('');
    setMemberToRemove(null);
    setLeaveConfirmOpen(false);
    setReloadKey((current) => current + 1);
  }

  function selectRole(userId: number, value: string) {
    if (value !== 'MEMBER' && value !== 'LEAD') return;

    setSelectedRoles((current) => ({
      ...current,
      [userId]: value,
    }));
  }

  async function changeRole(member: Membership) {
    const newRole = selectedRoles[member.userId];

    if (
      submittingRef.current ||
      editingDisabled ||
      loadError ||
      !canManage ||
      !newRole ||
      newRole === member.role
    ) {
      return;
    }

    submittingRef.current = true;
    setPendingOperation({
      userId: member.userId,
      type: 'role',
    });
    setActionError('');
    setNotice('');
    setConflict(null);

    try {
      await teamsApi.changeRole(
        teamId,
        member.userId,
        newRole,
        member.version,
      );

      if (!mountedRef.current) return;

      setNotice(`Updated the role for ${member.displayName}.`);
      setNeedsReload(true);
      setReloadKey((current) => current + 1);
    } catch (error: unknown) {
      if (!mountedRef.current) return;

      if (error instanceof ApiError) {
        switch (error.code) {
          case 'VERSION_CONFLICT':
            setNeedsReload(true);
            setConflict({
              memberName: member.displayName,
              latest: describeMembershipConflict(
                error.current,
                teamId,
                member.userId,
              ),
            });
            break;

          case 'INVALID_STATE':
            setActionError(error.message);
            break;

          case 'FORBIDDEN':
            setNeedsReload(true);
            setActionError(
              'You no longer have permission to change team roles. ' +
                'Reload the member list to refresh your access.',
            );
            break;

          case 'NOT_FOUND':
            setNeedsReload(true);
            setActionError(
              'The team or membership no longer exists. ' +
                'Reload the member list.',
            );
            break;

          case 'TIMEOUT':
          case 'NETWORK':
            setNeedsReload(true);
            setActionError(
              'Connection problem. The change may or may not have ' +
                'been saved. Reload the member list before trying again.',
            );
            break;

          default:
            setNeedsReload(true);
            setActionError(
              `Could not confirm the role change: ${error.message} ` +
                'Reload before trying again.',
            );
        }
      } else {
        setNeedsReload(true);
        setActionError(
          'Could not confirm the role change. ' +
            'Reload the member list before trying again.',
        );
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingOperation(null);
      }
    }
  }

  async function removeMember() {
    if (
      submittingRef.current ||
      loading ||
      loadError ||
      needsReload ||
      conflict !== null ||
      leaveConfirmOpen ||
      !canManage ||
      !memberToRemove ||
      memberToRemove.userId === me?.user.userId
    ) {
      return;
    }

    const target = memberToRemove;

    submittingRef.current = true;
    setPendingOperation({
      userId: target.userId,
      type: 'remove',
    });
    setActionError('');
    setNotice('');

    try {
      await teamsApi.removeMember(teamId, target.userId);

      if (!mountedRef.current) return;

      setMemberToRemove(null);
      setNotice(`Removed ${target.displayName} from the team.`);
      setNeedsReload(true);
      setReloadKey((current) => current + 1);
    } catch (error: unknown) {
      if (!mountedRef.current) return;

      if (error instanceof ApiError) {
        switch (error.code) {
          case 'INVALID_STATE':
            setActionError(error.message);
            break;

          case 'FORBIDDEN':
            setMemberToRemove(null);
            setNeedsReload(true);
            setActionError(
              'You no longer have permission to remove members. ' +
                'Reload the member list to refresh your access.',
            );
            break;

          case 'NOT_FOUND':
            setMemberToRemove(null);
            setNeedsReload(true);
            setActionError(
              'The team or membership no longer exists. ' +
                'Reload the member list.',
            );
            break;

          case 'TIMEOUT':
          case 'NETWORK':
            setMemberToRemove(null);
            setNeedsReload(true);
            setActionError(
              'Connection problem. The removal may or may not have ' +
                'completed. Reload the member list before trying again.',
            );
            break;

          default:
            setMemberToRemove(null);
            setNeedsReload(true);
            setActionError(
              `Could not confirm the removal: ${error.message} ` +
                'Reload before trying again.',
            );
        }
      } else {
        setMemberToRemove(null);
        setNeedsReload(true);
        setActionError(
          'Could not confirm the removal. ' +
            'Reload the member list before trying again.',
        );
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingOperation(null);
      }
    }
  }

  async function leaveTeam() {
    if (
      submittingRef.current ||
      loading ||
      loadError ||
      needsReload ||
      conflict !== null ||
      memberToRemove !== null ||
      !leaveConfirmOpen ||
      !myMembership ||
      !me
    ) {
      return;
    }

    submittingRef.current = true;
    setPendingOperation({
      userId: me.user.userId,
      type: 'leave',
    });
    setActionError('');
    setNotice('');

    try {
      await teamsApi.leave(teamId);

      if (!mountedRef.current) return;

      // The backend confirmed departure. Remove the cached role
      // without requesting data from a team we may no longer access.
      setMe({
        ...me,
        teams: me.teams.filter(
          (membership) => membership.teamId !== teamId,
        ),
      });

      setLeaveConfirmOpen(false);
      setNeedsReload(true);
      navigate('/teams', { replace: true });
    } catch (error: unknown) {
      if (!mountedRef.current) return;

      if (
        error instanceof ApiError &&
        error.code === 'INVALID_STATE'
      ) {
        setActionError(
          `${error.message} Promote another member to lead before leaving.`,
        );
      } else {
        setLeaveConfirmOpen(false);
        setNeedsReload(true);

        if (
          error instanceof ApiError &&
          (error.code === 'TIMEOUT' || error.code === 'NETWORK')
        ) {
          setActionError(
            'Connection problem. Your departure may or may not have ' +
              'completed. Reload the member list before trying again. ' +
              'If access is denied, return to My Channels to check your teams.',
          );
        } else {
          setActionError(
            error instanceof Error
              ? `Could not leave the team: ${error.message} ` +
                  'Reload your membership information before retrying.'
              : 'Could not leave the team. Reload before retrying.',
          );
        }
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingOperation(null);
      }
    }
  }

  return (
    <section className={styles.page}>
      <p className={styles.backRow}>
        <Link to="/teams" className={styles.backLink}>My Channels</Link>
        {' '}
        <Link to={`/teams/${teamId}`} className={styles.backLink}><span aria-hidden="true">← </span>Back to team</Link>
      </p>

      <div className={styles.pageHead}>
        <div>
          <p className="eyebrow">People</p>
          <h1 className={styles.pageHeading}>
            {team ? `${team.team.name}: members` : 'Team members'}
          </h1>
        </div>
        <button
          type="button"
          className={styles.cancelButton}
          disabled={loading || busy}
          onClick={reloadMembers}
        >
          {loading ? 'Loading...' : 'Reload members and permissions'}
        </button>
      </div>

      {notice && <p role="status" className={styles.notice}>{notice}</p>}

      {actionError && (
        <p className={styles.error} role="alert">
          {actionError}
        </p>
      )}

      {conflict && (
        <section
          aria-labelledby="membership-conflict-title"
          role="alert"
          className={styles.confirmCard}
        >
          <h2 id="membership-conflict-title">
            Membership changed
          </h2>

          <p>
            Someone else changed the membership for{' '}
            {conflict.memberName}. Your requested change was not saved.
          </p>

          {conflict.latest && <p>{conflict.latest}</p>}

          <p>
            Reload the latest data, review it, and select the role again
            if you still want to make the change.
          </p>
        </section>
      )}

      {memberToRemove && !loading && !loadError && (
        <section
          aria-labelledby="remove-member-title"
          aria-describedby="remove-member-description"
          aria-busy={pendingOperation?.type === 'remove'}
          className={styles.confirmCard}
        >
          <h2 id="remove-member-title">
            Remove {memberToRemove.displayName}?
          </h2>

          <p id="remove-member-description">
            This removes their membership in this team. It does not
            delete their account or memberships in other teams.
            They would need a new invitation to rejoin.
          </p>

          {memberToRemove.role === 'LEAD' && (
            <p>
              This person is a team lead. The server will reject
              removal if it would leave the team without a lead.
            </p>
          )}

          <div className={styles.modalActions}>
            <button
              type="button"
              className={styles.cancelButton}
              disabled={busy}
              onClick={() => setMemberToRemove(null)}
            >
              Cancel
            </button>

            <button
              type="button"
              className={styles.dangerButton}
              disabled={busy || needsReload || !canManage}
              onClick={() => void removeMember()}
            >
              {pendingOperation?.type === 'remove'
                ? 'Removing...'
                : 'Confirm removal'}
            </button>
          </div>
        </section>
      )}

      {loading ? (
        <p role="status" className="muted">Loading team members...</p>
      ) : loadError ? (
        <p className={styles.error} role="alert">
          {loadError}
        </p>
      ) : (
        <>
          <p className={styles.sectionHint}>
            {canManage
              ? 'You can manage member roles and remove members. The team must retain at least one lead.'
              : 'You can view members. Only team leads and administrators can manage memberships.'}
          </p>

          {myMembership && (
            <section aria-labelledby="leave-team-heading" className={styles.membershipCard}>
              <h2 id="leave-team-heading" className={styles.cardTitle}>Your membership</h2>

              {!leaveConfirmOpen ? (
                <button
                  type="button"
                  className={styles.dangerButton}
                  disabled={editingDisabled}
                  onClick={() => {
                    setActionError('');
                    setNotice('');
                    setLeaveConfirmOpen(true);
                  }}
                >
                  Leave team
                </button>
              ) : (
                <section
                  aria-labelledby="confirm-leave-heading"
                  aria-busy={pendingOperation?.type === 'leave'}
                  className={styles.confirmInline}
                >
                  <h3 id="confirm-leave-heading">
                    Leave {team?.team.name ?? 'this team'}?
                  </h3>

                  <p>
                    Your membership will be removed. You will need a
                    new invitation to rejoin. Your account and
                    memberships in other teams will remain unchanged.
                  </p>

                  {isSystemAdmin && (
                    <p>
                      Leaving removes your team membership, but your
                      system administrator access remains.
                    </p>
                  )}

                  {myMembership.role === 'LEAD' && (
                    <p>
                      Another lead must remain in the team. If you are
                      the only lead, promote another member before
                      leaving.
                    </p>
                  )}

                  <div className={styles.modalActions}>
                    <button
                      type="button"
                      className={styles.cancelButton}
                      disabled={busy}
                      onClick={() => setLeaveConfirmOpen(false)}
                    >
                      Cancel
                    </button>

                    <button
                      type="button"
                      className={styles.dangerButton}
                      disabled={busy || needsReload}
                      onClick={() => void leaveTeam()}
                    >
                      {pendingOperation?.type === 'leave'
                        ? 'Leaving...'
                        : 'Confirm departure'}
                    </button>
                  </div>
                </section>
              )}
            </section>
          )}

          {members.length === 0 ? (
            <div className={styles.emptyCard}><p>No members were returned for this team.</p></div>
          ) : (
            <ul aria-label="Team members" className={styles.memberList}>
              {members.map((member) => {
                const selectedRole =
                  selectedRoles[member.userId] ?? member.role;

                const savingRole =
                  pendingOperation?.type === 'role' &&
                  pendingOperation.userId === member.userId;

                const removingMember =
                  pendingOperation?.type === 'remove' &&
                  pendingOperation.userId === member.userId;

                const leaving =
                  pendingOperation?.type === 'leave' &&
                  pendingOperation.userId === member.userId;

                const joinedAt = new Date(member.joinedAt);

                const joinedLabel = Number.isNaN(joinedAt.getTime())
                  ? 'Unavailable'
                  : joinedAt.toLocaleDateString();

                return (
                  <li key={member.membershipId}>
                    <article
                      aria-labelledby={`member-${member.membershipId}`}
                      aria-busy={
                        savingRole || removingMember || leaving
                      }
                      className={styles.memberCard}
                    >
                      <span className={`${styles.memberAvatar} ${styles[toneFor(member.displayName)]}`} aria-hidden="true">
                        {initialsFor(member.displayName)}
                      </span>
                      <div className={styles.memberInfo}>
                        <h2 id={`member-${member.membershipId}`} className={styles.memberName}>
                          {member.displayName}
                          {member.userId === me?.user.userId
                            ? ' (you)'
                            : ''}
                        </h2>

                        <p className={styles.memberMeta}>
                          <span className={member.role === 'LEAD' ? 'pill pill-lime' : 'pill'}>
                            <span className={styles.srOnly}>Current role: </span>
                            {member.role === 'LEAD'
                              ? 'Team lead'
                              : 'Member'}
                          </span>
                          <span>
                            Joined{' '}
                            <time dateTime={member.joinedAt}>
                              {joinedLabel}
                            </time>
                          </span>
                        </p>
                      </div>

                      {canManage && (
                        <div className={styles.memberControls}>
                          <label
                            htmlFor={`role-${member.membershipId}`}
                            className={styles.srOnly}
                          >
                            Role for {member.displayName}
                          </label>

                          <select
                            id={`role-${member.membershipId}`}
                            value={selectedRole}
                            disabled={editingDisabled}
                            onChange={(event) =>
                              selectRole(
                                member.userId,
                                event.target.value,
                              )
                            }
                          >
                            <option value="MEMBER">Member</option>
                            <option value="LEAD">Team lead</option>
                          </select>

                          <button
                            type="button"
                            className={styles.submitButton}
                            disabled={
                              editingDisabled ||
                              selectedRole === member.role
                            }
                            onClick={() => void changeRole(member)}
                            aria-label={`Save role for ${member.displayName}`}
                          >
                            {savingRole ? 'Saving...' : 'Save role'}
                          </button>

                          {member.userId !== me?.user.userId && (
                            <button
                              type="button"
                              className={styles.dangerButton}
                              disabled={editingDisabled}
                              aria-label={`Remove ${member.displayName} from the team`}
                              onClick={() => {
                                setActionError('');
                                setNotice('');
                                setMemberToRemove(member);
                              }}
                            >
                              {removingMember
                                ? 'Removing...'
                                : 'Remove member'}
                            </button>
                          )}
                        </div>
                      )}
                    </article>
                  </li>
                );
              })}
            </ul>
          )}

          {canManage && (
            <>
              <TeamInvitationsSection teamId={teamId} />
              <TeamAuditLogSection teamId={teamId} />
            </>
          )}
        </>
      )}
    </section>
  );
}

function TeamInvitationsSection({ teamId }: { teamId: number }) {
  const [invitations, setInvitations] = useState<Invitation[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  const [email, setEmail] = useState('');
  const [role, setRole] = useState<TeamRole>('MEMBER');

  const [pendingOperation, setPendingOperation] = useState<
    | { type: 'send' }
    | { type: 'revoke'; invitationId: number }
    | null
  >(null);

  const [invitationToRevoke, setInvitationToRevoke] =
    useState<Invitation | null>(null);

  const [actionError, setActionError] = useState('');
  const [fieldErrors, setFieldErrors] = useState<
    Record<string, string>
  >({});
  const [notice, setNotice] = useState('');
  const [needsReview, setNeedsReview] = useState(false);

  const submittingRef = useRef(false);
  const mountedRef = useRef(false);

  useEffect(() => {
    mountedRef.current = true;

    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setLoadError('');

    teamsApi
      .listInvitations(teamId)
      .then((items) => {
        if (!active) return;

        setInvitations(items);
        setNeedsReview(false);
        setInvitationToRevoke(null);
      })
      .catch((error: unknown) => {
        if (!active) return;

        if (
          error instanceof ApiError &&
          error.code === 'FORBIDDEN'
        ) {
          setNeedsReview(true);
          setLoadError(
            'You do not have permission to view this team’s ' +
              'invitations. Reload members and permissions to ' +
              'refresh your access.',
          );
        } else {
          setLoadError(
            error instanceof Error
              ? `Could not load invitations: ${error.message}`
              : 'Could not load invitations.',
          );
        }
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [teamId, reloadKey]);

  const busy = pendingOperation !== null;
  const sending = pendingOperation?.type === 'send';
  const revoking = pendingOperation?.type === 'revoke';

  const actionsDisabled =
    busy || loading || needsReview || Boolean(loadError);

  const formDisabled =
    actionsDisabled || invitationToRevoke !== null;

  function refreshInvitations() {
    if (submittingRef.current) return;

    setInvitationToRevoke(null);
    setReloadKey((current) => current + 1);
  }

  function handleMutationError(
    error: unknown,
    action: 'send' | 'revoke',
  ) {
    const description =
      action === 'send'
        ? 'invitation creation'
        : 'invitation revocation';

    if (error instanceof ApiError) {
      switch (error.code) {
        case 'VALIDATION_FAILED':
          if (action === 'send') {
            setFieldErrors(error.fields);
          }
          setActionError(error.message);
          break;

        case 'INVALID_STATE':
        case 'NOT_FOUND':
          setInvitationToRevoke(null);
          setNeedsReview(true);
          setActionError(error.message);
          setReloadKey((current) => current + 1);
          break;

        case 'FORBIDDEN':
          setInvitationToRevoke(null);
          setNeedsReview(true);
          setActionError(
            'You no longer have permission to manage invitations. ' +
              'Use “Reload members and permissions” above to ' +
              'refresh your access.',
          );
          break;

        case 'TIMEOUT':
        case 'NETWORK':
          setInvitationToRevoke(null);
          setNeedsReview(true);
          setActionError(
            `Connection problem. Could not confirm ${description}. ` +
              'Refresh the invitation history and review the current ' +
              'status before trying again.',
          );
          break;

        default:
          setInvitationToRevoke(null);
          setNeedsReview(true);
          setActionError(
            `Could not confirm ${description}: ${error.message} ` +
              'Refresh the invitation history before trying again.',
          );
      }
    } else {
      setInvitationToRevoke(null);
      setNeedsReview(true);
      setActionError(
        `Could not confirm ${description}. ` +
          'Refresh the invitation history before trying again.',
      );
    }
  }

  async function sendInvitation(
    event: FormEvent<HTMLFormElement>,
  ) {
    event.preventDefault();

    if (submittingRef.current || formDisabled) return;

    const cleanedEmail = email.trim();

    setActionError('');
    setFieldErrors({});
    setNotice('');

    if (!cleanedEmail) {
      setFieldErrors({
        email: 'Email address is required.',
      });
      return;
    }

    if (cleanedEmail.length > 254) {
      setFieldErrors({
        email: 'Email address must be at most 254 characters.',
      });
      return;
    }

    submittingRef.current = true;
    setPendingOperation({ type: 'send' });

    try {
      const created = await teamsApi.invite(
        teamId,
        cleanedEmail,
        role,
      );

      if (!mountedRef.current) return;

      setEmail('');
      setRole('MEMBER');
      setNotice(
        `Created an invitation for ${created.inviteeEmail}.`,
      );

      setNeedsReview(true);
      setReloadKey((current) => current + 1);
    } catch (error: unknown) {
      if (mountedRef.current) {
        handleMutationError(error, 'send');
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingOperation(null);
      }
    }
  }

  async function revokeInvitation() {
    if (
      submittingRef.current ||
      actionsDisabled ||
      !invitationToRevoke ||
      invitationToRevoke.status !== 'PENDING'
    ) {
      return;
    }

    const target = invitationToRevoke;

    submittingRef.current = true;
    setPendingOperation({
      type: 'revoke',
      invitationId: target.invitationId,
    });
    setActionError('');
    setNotice('');
    setFieldErrors({});

    try {
      await teamsApi.revokeInvitation(
        teamId,
        target.invitationId,
      );

      if (!mountedRef.current) return;

      setInvitationToRevoke(null);
      setNotice(
        `Revoked the invitation for ${target.inviteeEmail}.`,
      );

      // Reload the saved status and response timestamp.
      setNeedsReview(true);
      setReloadKey((current) => current + 1);
    } catch (error: unknown) {
      if (mountedRef.current) {
        handleMutationError(error, 'revoke');
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingOperation(null);
      }
    }
  }

  function selectRole(value: string) {
    if (value === 'MEMBER' || value === 'LEAD') {
      setRole(value);
    }
  }

  function formatTimestamp(value: string) {
    const date = new Date(value);

    return Number.isNaN(date.getTime())
      ? 'Unavailable'
      : date.toLocaleString();
  }

  return (
    <section aria-labelledby="team-invitations-title" className={styles.panelCard}>
      <h2 id="team-invitations-title" className={styles.cardTitle}>Team invitations</h2>

      <p>
        Invite people by email. Invitations expire after seven days.
        Recipients must sign in with the invited email address.
      </p>

      {notice && <p role="status" className={styles.notice}>{notice}</p>}

      {actionError && (
        <p className={styles.error} role="alert">
          {actionError}
        </p>
      )}

      <form onSubmit={sendInvitation} aria-busy={sending}>
        <fieldset disabled={formDisabled} className={styles.inviteGrid}>
          <legend className={styles.inviteLegend}>Send an invitation</legend>

          <p>
            <label htmlFor="team-invite-email">
              Email address
            </label>
            <br />

            <input
              id="team-invite-email"
              name="email"
              type="email"
              autoComplete="email"
              value={email}
              required
              maxLength={254}
              aria-invalid={Boolean(fieldErrors.email)}
              aria-describedby={
                fieldErrors.email
                  ? 'team-invite-email-error'
                  : undefined
              }
              onChange={(event) => setEmail(event.target.value)}
            />
          </p>

          {fieldErrors.email && (
            <p
              id="team-invite-email-error"
              className={styles.error}
            >
              {fieldErrors.email}
            </p>
          )}

          <p>
            <label htmlFor="team-invite-role">
              Invited role
            </label>
            <br />

            <select
              id="team-invite-role"
              name="role"
              value={role}
              aria-invalid={Boolean(fieldErrors.role)}
              aria-describedby={
                fieldErrors.role
                  ? 'team-invite-role-error'
                  : undefined
              }
              onChange={(event) => selectRole(event.target.value)}
            >
              <option value="MEMBER">Member</option>
              <option value="LEAD">Team lead</option>
            </select>
          </p>

          {fieldErrors.role && (
            <p
              id="team-invite-role-error"
              className={styles.error}
            >
              {fieldErrors.role}
            </p>
          )}

          <p>
            Team leads can manage memberships and other team resources.
            Choose this role only when that access is intended.
          </p>

          <button
            type="submit"
            className={styles.submitButton}
            disabled={formDisabled || !email.trim()}
          >
            {sending ? 'Creating invitation...' : 'Invite'}
          </button>
        </fieldset>
      </form>

      <div className={styles.subHead}>
      <h3 className={styles.subTitle}>Invitation history</h3>

      <button
        type="button"
        className={styles.cancelButton}
        disabled={loading || busy}
        onClick={refreshInvitations}
      >
        {loading ? 'Loading...' : 'Refresh invitations'}
      </button>
      </div>

      {invitationToRevoke && !loading && !loadError && (
        <section
          aria-labelledby="revoke-invitation-title"
          aria-describedby="revoke-invitation-description"
          aria-busy={revoking}
        className={styles.confirmCard}
        >
          <h4 id="revoke-invitation-title">
            Revoke invitation for {invitationToRevoke.inviteeEmail}?
          </h4>

          <p id="revoke-invitation-description">
            The recipient will no longer be able to accept this
            invitation. This does not remove any existing membership.
          </p>

          <div className={styles.modalActions}>
            <button
              type="button"
              className={styles.cancelButton}
              disabled={busy}
              onClick={() => setInvitationToRevoke(null)}
            >
              Cancel
            </button>

            <button
              type="button"
              className={styles.dangerButton}
              disabled={actionsDisabled}
              onClick={() => void revokeInvitation()}
            >
              {revoking ? 'Revoking...' : 'Confirm revocation'}
            </button>
          </div>
        </section>
      )}

      {loading ? (
        <p role="status">Loading invitation history...</p>
      ) : loadError ? (
        <p className={styles.error} role="alert">
          {loadError}
        </p>
      ) : invitations.length === 0 ? (
        <p>No invitations have been sent for this team.</p>
      ) : (
        <ul aria-label="Team invitation history" className={styles.rowList}>
          {invitations.map((invitation) => (
            <li key={invitation.invitationId}className={styles.inviteRow}>
              <article
                aria-labelledby={`team-invitation-${invitation.invitationId}`}
                aria-busy={
                  pendingOperation?.type === 'revoke' &&
                  pendingOperation.invitationId ===
                    invitation.invitationId
                }
              >
                <h4
                  id={`team-invitation-${invitation.invitationId}`}
                >
                  {invitation.inviteeEmail}
                </h4>

                <p>
                  Invited role:{' '}
                  {invitation.role === 'LEAD'
                    ? 'Team lead'
                    : 'Member'}
                </p>

                <p>Status: {invitation.status}</p>

                <p>
                  Sent:{' '}
                  <time dateTime={invitation.createdAt}>
                    {formatTimestamp(invitation.createdAt)}
                  </time>
                </p>

                <p>
                  Expires:{' '}
                  <time dateTime={invitation.expiresAt}>
                    {formatTimestamp(invitation.expiresAt)}
                  </time>
                </p>

                {invitation.respondedAt && (
                  <p>
                    Resolved:{' '}
                    <time dateTime={invitation.respondedAt}>
                      {formatTimestamp(invitation.respondedAt)}
                    </time>
                  </p>
                )}

                {invitation.status === 'PENDING' && (
                  <button
                    type="button"
                    className={styles.dangerButton}
                    disabled={
                      actionsDisabled ||
                      invitationToRevoke !== null
                    }
                    aria-label={`Revoke invitation for ${invitation.inviteeEmail}`}
                    onClick={() => {
                      setActionError('');
                      setNotice('');
                      setFieldErrors({});
                      setInvitationToRevoke(invitation);
                    }}
                  >
                    Revoke invitation
                  </button>
                )}
              </article>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function TeamAuditLogSection({ teamId }: { teamId: number }) {
  const [requestedPage, setRequestedPage] = useState(1);
  const [result, setResult] = useState<Page<AuditEvent> | null>(
    null,
  );
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setError('');
    setResult(null);

    teamsApi
      .auditLog(teamId, requestedPage)
      .then((data) => {
        if (!active) return;

        const lastPage = Math.max(
          1,
          Math.ceil(data.total / data.pageSize),
        );

        // If records disappeared while browsing, return to an
        // available page rather than displaying an invalid page number.
        if (requestedPage > lastPage) {
          setRequestedPage(lastPage);
          return;
        }

        setResult(data);
      })
      .catch((err: unknown) => {
        if (!active) return;

        if (err instanceof ApiError && err.code === 'FORBIDDEN') {
          setError(
            'You do not have permission to view the audit history. ' +
              'Reload members and permissions to refresh your access.',
          );
        } else {
          setError(
            err instanceof Error
              ? `Could not load audit history: ${err.message}`
              : 'Could not load audit history.',
          );
        }
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [teamId, requestedPage, reloadKey]);

  const eventLabels: Record<AuditEvent['eventType'], string> = {
    ROLE_CHANGED: 'Role changed',
    MEMBER_REMOVED: 'Member removed',
    MEMBER_LEFT: 'Member left',
    GUEST_LINK_CREATED: 'Guest link created',
    GUEST_LINK_REVOKED: 'Guest link revoked',
  };

  const totalPages = result
    ? Math.max(1, Math.ceil(result.total / result.pageSize))
    : 1;

  function formatTimestamp(value: string) {
    const date = new Date(value);

    return Number.isNaN(date.getTime())
      ? 'Unavailable'
      : date.toLocaleString();
  }

  function describeUser(userId: number | null) {
    return userId === null
      ? 'Not recorded or no longer available'
      : `User #${userId}`;
  }

  return (
    <section aria-labelledby="team-audit-title" className={styles.panelCard}>
      <h2 id="team-audit-title" className={styles.cardTitle}>Audit history</h2>

      <p>
        Sensitive team actions, newest first. User IDs are displayed
        because audit records do not include display names.
      </p>

      <div className={styles.modalActions}>
        <button
          type="button"
          className={styles.cancelButton}
          disabled={loading}
          onClick={() => setReloadKey((current) => current + 1)}
        >
          {loading ? 'Loading...' : 'Refresh audit history'}
        </button>

        <button
          type="button"
          className={styles.cancelButton}
          disabled={loading || requestedPage === 1}
          onClick={() => setRequestedPage(1)}
        >
          Newest events
        </button>
      </div>

      {loading ? (
        <p role="status">Loading audit history...</p>
      ) : error ? (
        <p className={styles.error} role="alert">
          {error}
        </p>
      ) : result ? (
        <>
          <p role="status">
            Page {result.page} of {totalPages}
            {' · '}
            {result.total} recorded{' '}
            {result.total === 1 ? 'event' : 'events'}
          </p>

          {result.items.length === 0 ? (
            <p>No audit events were returned for this page.</p>
          ) : (
            <ol aria-label="Team audit events" className={styles.rowList}>
              {result.items.map((event) => (
                <li key={event.auditId}>
                  <article
                    aria-labelledby={`audit-event-${event.auditId}`}
                  className={styles.auditRow}
                  >
                    <h3 id={`audit-event-${event.auditId}`}>
                      {eventLabels[event.eventType]}
                    </h3>

                    <p>
                      When:{' '}
                      <time dateTime={event.createdAt}>
                        {formatTimestamp(event.createdAt)}
                      </time>
                    </p>

                    <p>
                      Performed by:{' '}
                      {describeUser(event.actorUserId)}
                    </p>

                    <p>
                      Affected user:{' '}
                      {describeUser(event.targetUserId)}
                    </p>

                    {event.details && <p>{event.details}</p>}
                  </article>
                </li>
              ))}
            </ol>
          )}

          <nav
            aria-label="Audit history pagination"
            className={styles.modalActions}
          >
            <button
              type="button"
              className={styles.cancelButton}
              disabled={loading || result.page <= 1}
              onClick={() =>
                setRequestedPage(result.page - 1)
              }
            >
              Previous
            </button>

            <span>
              Page {result.page} of {totalPages}
            </span>

            <button
              type="button"
              className={styles.cancelButton}
              disabled={loading || result.page >= totalPages}
              onClick={() =>
                setRequestedPage(result.page + 1)
              }
            >
              Next
            </button>
          </nav>
        </>
      ) : null}
    </section>
  );
}

/**
 * ApiError.current is unknown, so validate the fields before displaying
 * a conflict summary. Do not trust or automatically resubmit this object.
 */
function describeMembershipConflict(
  value: unknown,
  teamId: number,
  userId: number,
): string | null {
  if (
    typeof value !== 'object' ||
    value === null ||
    !('teamId' in value) ||
    !('userId' in value) ||
    !('role' in value) ||
    !('version' in value)
  ) {
    return null;
  }

  if (
    value.teamId !== teamId ||
    value.userId !== userId ||
    (value.role !== 'MEMBER' && value.role !== 'LEAD') ||
    typeof value.version !== 'number' ||
    !Number.isSafeInteger(value.version) ||
    value.version < 1
  ) {
    return null;
  }

  const role = value.role === 'LEAD' ? 'Team lead' : 'Member';

  return `Latest saved role: ${role}. Version: ${value.version}.`;
}

export function MyInvitationsPage() {
  const { me, setMe } = useAuth();

  const [invitations, setInvitations] = useState<Invitation[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [actionError, setActionError] = useState('');
  const [notice, setNotice] = useState('');
  const [authWarning, setAuthWarning] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  const [pendingAction, setPendingAction] = useState<{
    invitationId: number;
    action: 'accept' | 'decline';
  } | null>(null);

  const [joinedTeam, setJoinedTeam] = useState<{
    teamId: number;
    name: string;
  } | null>(null);

  // The ref blocks duplicate submissions immediately, before React rerenders.
  const submittingRef = useRef(false);
  const mountedRef = useRef(false);
  const currentUserIdRef = useRef(me?.user.userId);

  const userId = me?.user.userId;

  useEffect(() => {
    currentUserIdRef.current = userId;
  }, [userId]);

  useEffect(() => {
    mountedRef.current = true;

    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setLoadError('');
    setInvitations([]);

    teamsApi
      .myInvitations()
      .then((items) => {
        if (active) {
          setInvitations(items);
        }
      })
      .catch((error: unknown) => {
        if (!active) return;

        setLoadError(
          error instanceof Error
            ? `Could not load invitations: ${error.message}`
            : 'Could not load invitations.',
        );
      })
      .finally(() => {
        if (active) {
          setLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [reloadKey, userId]);

  async function respond(
    invitation: Invitation,
    action: 'accept' | 'decline',
  ) {
    if (submittingRef.current || userId === undefined) return;

    const actingUserId = userId;

    const canUpdatePage = () =>
      mountedRef.current &&
      currentUserIdRef.current === actingUserId;

    submittingRef.current = true;

    setPendingAction({
      invitationId: invitation.invitationId,
      action,
    });
    setActionError('');
    setNotice('');
    setAuthWarning('');
    setJoinedTeam(null);

    try {
      if (action === 'accept') {
        await teamsApi.acceptInvitation(
          invitation.teamId,
          invitation.invitationId,
        );
      } else {
        await teamsApi.declineInvitation(
          invitation.teamId,
          invitation.invitationId,
        );
      }

      if (!canUpdatePage()) return;

      // Only remove the invitation after the backend confirms success.
      setInvitations((current) =>
        current.filter(
          (item) => item.invitationId !== invitation.invitationId,
        ),
      );

      if (action === 'accept') {
        setNotice(`You joined ${invitation.teamName}.`);
        setJoinedTeam({
          teamId: invitation.teamId,
          name: invitation.teamName,
        });

        // Membership changed, so refresh the cached team roles.
        // A refresh failure must not be reported as an acceptance failure.
        try {
          const updatedMe = await authApi.me();

          if (canUpdatePage()) {
            setMe(updatedMe);
          }
        } catch {
          if (canUpdatePage()) {
            setAuthWarning(
              'The invitation was accepted, but your team permissions ' +
                'could not be refreshed. Reload the page before opening the team.',
            );
          }
        }
      } else {
        setNotice(
          `You declined the invitation to ${invitation.teamName}.`,
        );
      }
    } catch (error: unknown) {
      if (!canUpdatePage()) return;

      if (
        error instanceof ApiError &&
        (error.code === 'INVALID_STATE' || error.code === 'NOT_FOUND')
      ) {
        setActionError(
          'This invitation is no longer available. It may have expired ' +
            'or already been resolved. The list has been refreshed.',
        );

        setReloadKey((current) => current + 1);
      } else {
        const verb = action === 'accept' ? 'accept' : 'decline';

        setActionError(
          error instanceof Error
            ? `Could not ${verb} the invitation: ${error.message}`
            : `Could not ${verb} the invitation.`,
        );
      }
    } finally {
      submittingRef.current = false;

      if (mountedRef.current) {
        setPendingAction(null);
      }
    }
  }

  const busy = pendingAction !== null;

  return (
    <section className={styles.page}>
      <div className={styles.pageHead}>
        <div>
          <p className="eyebrow">Inbox</p>
          <h1 className={styles.title}>My invitations</h1>
          <p className={styles.subtitle}>
            Invitations sent to your account appear here. Accepting an
            invitation adds you to that team with the role shown below.
          </p>
        </div>
      <div className={styles.sectionTools}>
        <Link to="/teams" className={styles.backLink}>Back to teams</Link>

        <button
          type="button"
          className={styles.cancelButton}
          disabled={loading || busy}
          onClick={() => setReloadKey((current) => current + 1)}
        >
          Refresh invitations
        </button>
      </div>
      </div>

      {notice && <p role="status" className={styles.notice}>{notice}</p>}

      {authWarning && (
        <p className={styles.error} role="alert">
          {authWarning}
        </p>
      )}

      {joinedTeam && !authWarning && (
        <p>
          <Link to={`/teams/${joinedTeam.teamId}`}>
            Open {joinedTeam.name}
          </Link>
        </p>
      )}

      {actionError && (
        <p className={styles.error} role="alert">
          {actionError}
        </p>
      )}

      {loading ? (
        <p role="status">Loading invitations...</p>
      ) : loadError ? (
        <div>
          <p className={styles.error} role="alert">
            {loadError}
          </p>

          <button
            type="button"
            className={styles.cancelButton}
            disabled={busy}
            onClick={() => setReloadKey((current) => current + 1)}
          >
            Retry
          </button>
        </div>
      ) : invitations.length === 0 ? (
        <div className={styles.emptyState}>
          <span className={styles.emptyIcon} aria-hidden="true">
            <svg viewBox="0 0 24 24"><path d="M3 6h18v13H3z" /><path d="M3.5 6.5 12 12.5l8.5-6" className="flap" /></svg>
          </span>
          <strong>All caught up</strong>
          <p>You have no pending invitations.</p>
          <Link to="/teams" className="btn btn-primary">Go to my teams</Link>
        </div>
      ) : (
        <ul aria-label="Pending team invitations" className={styles.inviteCards}>
          {invitations.map((invitation) => {
            const processingThisInvitation =
              pendingAction?.invitationId === invitation.invitationId;

            const accepting =
              processingThisInvitation &&
              pendingAction?.action === 'accept';

            const declining =
              processingThisInvitation &&
              pendingAction?.action === 'decline';

            const expiresAt = new Date(invitation.expiresAt);

            const expirationLabel = Number.isNaN(expiresAt.getTime())
              ? 'Unavailable'
              : expiresAt.toLocaleString();

            return (
              <li key={invitation.invitationId}>
                <article
                  aria-labelledby={`invitation-${invitation.invitationId}`}
                  aria-busy={processingThisInvitation}
                className={`${styles.inviteCard} ${styles[toneFor(invitation.teamName)]}`}
                >
                  <h2 id={`invitation-${invitation.invitationId}`}>
                    {invitation.teamName}
                  </h2>

                  <p>
                    Invited role:{' '}
                    <strong>
                      {invitation.role === 'LEAD'
                        ? 'Team lead'
                        : 'Member'}
                    </strong>
                  </p>

                  <p>
                    Expires:{' '}
                    <time dateTime={invitation.expiresAt}>
                      {expirationLabel}
                    </time>
                  </p>

                  <div className={styles.modalActions}>
                    <button
                      type="button"
                      className={styles.submitButton}
                      disabled={busy}
                      aria-label={`Accept invitation to ${invitation.teamName}`}
                      onClick={() => void respond(invitation, 'accept')}
                    >
                      {accepting ? 'Accepting...' : 'Accept'}
                    </button>

                    <button
                      type="button"
                      className={styles.cancelButton}
                      disabled={busy}
                      aria-label={`Decline invitation to ${invitation.teamName}`}
                      onClick={() => void respond(invitation, 'decline')}
                    >
                      {declining ? 'Declining...' : 'Decline'}
                    </button>
                  </div>
                </article>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
}

export function DashboardPage() {
  const { projectId: rawProjectId } = useParams();
  const { me } = useAuth();

  const projectId = Number(rawProjectId);

  const validProjectId =
    rawProjectId !== undefined &&
    /^[1-9]\d*$/.test(rawProjectId) &&
    Number.isSafeInteger(projectId);

  if (!validProjectId) {
    return (
      <section className={styles.page}>
        <h1>Project dashboard</h1>
        <p role="alert">Invalid project ID.</p>
        <Link to="/teams">Back to my channels</Link>
      </section>
    );
  }

  return (
    <DashboardContent
      key={`${projectId}:${me?.user.userId ?? 'signed-out'}`}
      projectId={projectId}
    />
  );
}

/** Inline editor: no modal focus trap or backdrop dismissal is needed. */
function DashboardProjectEditor({ project, onSaved, onCancel }: {
  project: Project;
  onSaved: (project: Project, wasSaved?: boolean) => void;
  onCancel: () => void;
}) {
  const [baseline, setBaseline] = useState(project);
  const [name, setName] = useState(project.name);
  const [description, setDescription] = useState(project.description ?? '');
  const [targetDate, setTargetDate] = useState(project.targetDate ?? '');
  const [status, setStatus] = useState<ProjectStatus>(project.status);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [fields, setFields] = useState<Record<string, string>>({});
  const [reviewRequired, setReviewRequired] = useState(false);
  const [latest, setLatest] = useState<Project | null>(null);
  const [blocked, setBlocked] = useState(false);
  const lock = useRef(false);
  const mounted = useRef(false);

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (lock.current || reviewRequired || blocked) return;

    const errors: Record<string, string> = {};
    const trimmedName = name.trim();
    const trimmedDescription = description.trim();
    if (!trimmedName) errors.name = 'Project name is required.';
    else if (Array.from(trimmedName).length > 100) errors.name = 'Use at most 100 characters.';
    if (Array.from(trimmedDescription).length > 2000) errors.description = 'Use at most 2000 characters.';
    if (baseline.targetDate !== null && !targetDate) {
      errors.targetDate = 'An existing target date cannot be cleared with the current API.';
    }
    setFields(errors);
    setError('');
    if (Object.keys(errors).length > 0) return;

    lock.current = true;
    setBusy(true);
    try {
      const updated = await projectsApi.update(project.projectId, {
        name: trimmedName,
        description: trimmedDescription,
        // Omit an unchanged date, including an existing past date.
        targetDate: targetDate && targetDate !== baseline.targetDate ? targetDate : undefined,
        status,
        version: baseline.version,
      });
      if (updated.projectId !== project.projectId) {
        throw new Error('Unexpected project response. Reload this page before trying again.');
      }
      if (mounted.current) onSaved(updated);
    } catch (saveError: unknown) {
      if (!mounted.current) return;
      if (saveError instanceof ApiError) {
        setFields(saveError.fields);
        if (saveError.isVersionConflict || saveError.code === 'INVALID_STATE') {
          setReviewRequired(true);
          setLatest(null);
          setError('The saved project changed or is no longer editable. Load and review its latest details before saving again. Your entries are preserved.');
        } else if (saveError.code === 'TIMEOUT' || saveError.code === 'NETWORK') {
          setReviewRequired(true);
          setLatest(null);
          setError('Your change may already have been saved. Load and review the latest project before deciding whether to save again.');
        } else {
          if (['FORBIDDEN', 'NOT_FOUND', 'UNAUTHENTICATED'].includes(saveError.code)) setBlocked(true);
          setError(saveError.message);
        }
      } else {
        // An unexpected response may follow a committed write too.
        setReviewRequired(true);
        setLatest(null);
        setError(saveError instanceof Error ? saveError.message : 'Could not save. Review the latest project before retrying.');
      }
    } finally {
      lock.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  async function loadLatest() {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setError('');
    try {
      const saved = await projectsApi.get(project.projectId);
      if (saved.projectId !== project.projectId) throw new Error('Unexpected project response.');
      if (!mounted.current) return;
      setLatest(saved);
      if (saved.archivedAt !== null) {
        setBlocked(true);
        setError('This project is now archived and cannot be edited.');
      }
    } catch (loadError: unknown) {
      if (!mounted.current) return;
      if (loadError instanceof ApiError && ['FORBIDDEN', 'NOT_FOUND', 'UNAUTHENTICATED'].includes(loadError.code)) setBlocked(true);
      setError(loadError instanceof Error ? loadError.message : 'Could not load the latest project.');
    } finally {
      lock.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  function fieldError(field: string) {
    return fields[field] ? <p id={`project-edit-${field}-error`} className={styles.error}>{fields[field]}</p> : null;
  }

  return (
    <section className={dashboardStyles.panel} aria-labelledby="project-edit-title" aria-busy={busy}>
      <h2 id="project-edit-title">Edit project</h2>
      {error && <p role="alert" className={styles.error}>{error}</p>}
      {Object.keys(fields).length > 0 && <p role="alert">Review the field errors below.</p>}
      {fields.version && <p role="alert">{fields.version}</p>}

      {reviewRequired && (
        <div>
          <button type="button" disabled={busy} onClick={() => void loadLatest()}>
            {busy ? 'Loading...' : 'Load latest project'}
          </button>
          {latest && (
            <section aria-label="Latest saved project">
              <h3>Latest saved details — version {latest.version}</h3>
              <dl>
                <dt>Name</dt><dd>{latest.name}</dd>
                <dt>Description</dt><dd>{latest.description || 'No description'}</dd>
                <dt>Target date</dt><dd>{latest.targetDate || 'No target date'}</dd>
                <dt>Status</dt><dd>{latest.status.replace(/_/g, ' ').toLowerCase()}</dd>
                <dt>Archived</dt><dd>{latest.archivedAt === null ? 'No' : 'Yes'}</dd>
              </dl>
              {!blocked && latest.archivedAt === null && (
                <button type="button" disabled={busy} onClick={() => {
                  setBaseline(latest);
                  setReviewRequired(false);
                  setLatest(null);
                  setFields({});
                  setError('Latest version selected. Your entries are unchanged; review every field before saving.');
                }}>
                  I reviewed the latest version; keep my entries
                </button>
              )}
              <button type="button" disabled={busy} onClick={() => onSaved(latest, false)}>
                Discard my entries and display latest project
              </button>
            </section>
          )}
        </div>
      )}

      <form onSubmit={save}>
        <fieldset disabled={busy || blocked}>
          <legend>Project details</legend>
          <div>
            <label htmlFor="project-edit-name">Project name</label><br />
            <input id="project-edit-name" value={name} onChange={e => setName(e.target.value)} required
              aria-invalid={Boolean(fields.name)} aria-describedby={fields.name ? 'project-edit-name-error' : undefined} />
            {fieldError('name')}
          </div>
          <div>
            <label htmlFor="project-edit-description">Description</label><br />
            <textarea id="project-edit-description" rows={4} value={description} onChange={e => setDescription(e.target.value)}
              aria-invalid={Boolean(fields.description)} aria-describedby={fields.description ? 'project-edit-description-error' : undefined} />
            {fieldError('description')}
          </div>
          <p>
            <label htmlFor="project-edit-targetDate">Target date</label><br />
            <input id="project-edit-targetDate" type="date" value={targetDate} onChange={e => setTargetDate(e.target.value)}
              required={baseline.targetDate !== null} aria-invalid={Boolean(fields.targetDate)}
              aria-describedby="project-edit-date-help" />
          </p>
          <p id="project-edit-date-help">An existing target date cannot be cleared. Changed dates must meet the server's date rules.</p>
          {fieldError('targetDate')}
          <div>
            <label htmlFor="project-edit-status">Status</label><br />
            <select id="project-edit-status" value={status} onChange={e => setStatus(e.target.value as ProjectStatus)}
              aria-invalid={Boolean(fields.status)} aria-describedby={fields.status ? 'project-edit-status-error' : undefined}>
              <option value="PLANNING">Planning</option>
              <option value="ACTIVE">Active</option>
              <option value="ON_HOLD">On hold</option>
              <option value="COMPLETED">Completed</option>
            </select>
            {fieldError('status')}
          </div>
        </fieldset>
        <button type="submit" disabled={busy || blocked || reviewRequired}>{busy ? 'Working...' : 'Save project'}</button>{' '}
        <button type="button" disabled={busy} onClick={onCancel}>Cancel</button>
      </form>
    </section>
  );
}

/** Inline confirmation; archiving is never triggered by loading the page. */
function DashboardProjectArchive({ project, onActiveChange, onProjectChanged }: {
  project: Project;
  onActiveChange: (active: boolean) => void;
  onProjectChanged: (project: Project, message: string) => void;
}) {
  const [confirming, setConfirming] = useState(false);
  const [baseline, setBaseline] = useState(project);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [needsReview, setNeedsReview] = useState(false);
  const [latest, setLatest] = useState<Project | null>(null);
  const [blocked, setBlocked] = useState(false);
  const lock = useRef(false);
  const mounted = useRef(false);

  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  function close() {
    if (lock.current) return;
    setConfirming(false);
    onActiveChange(false);
    setError('');
  }

  async function archive() {
    if (lock.current || needsReview || blocked || !confirming) return;
    lock.current = true;
    setBusy(true);
    setError('');
    try {
      const updated = await projectsApi.archive(project.projectId, baseline.version);
      if (updated.projectId !== project.projectId || updated.archivedAt == null) {
        throw new Error('Unexpected archive response. Review the latest project before trying again.');
      }
      if (mounted.current) {
        onActiveChange(false);
        onProjectChanged(updated, 'Project archived successfully.');
      }
    } catch (archiveError: unknown) {
      if (!mounted.current) return;
      if (archiveError instanceof ApiError && ['FORBIDDEN', 'NOT_FOUND', 'UNAUTHENTICATED'].includes(archiveError.code)) {
        setBlocked(true);
        setError(archiveError.message);
      } else {
        // Do not automatically retry, especially after an uncertain
        // network result: the original archive may already be saved.
        setNeedsReview(true);
        setLatest(null);
        setError(archiveError instanceof ApiError && archiveError.isVersionConflict
          ? 'This project changed. Load and review the latest details before confirming again.'
          : 'Archiving could not be confirmed. It may already have succeeded. Load the latest project before trying again.');
      }
    } finally {
      lock.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  async function loadLatest() {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setError('');
    try {
      const saved = await projectsApi.get(project.projectId);
      if (saved.projectId !== project.projectId) throw new Error('Unexpected project response.');
      if (!mounted.current) return;
      if (saved.archivedAt !== null) {
        onActiveChange(false);
        onProjectChanged(saved, 'The latest saved project is already archived.');
      } else {
        setLatest(saved);
      }
    } catch (loadError: unknown) {
      if (!mounted.current) return;
      if (loadError instanceof ApiError && ['FORBIDDEN', 'NOT_FOUND', 'UNAUTHENTICATED'].includes(loadError.code)) setBlocked(true);
      setError(loadError instanceof Error ? loadError.message : 'Could not load the latest project.');
    } finally {
      lock.current = false;
      if (mounted.current) setBusy(false);
    }
  }

  if (!confirming) {
    return (
      <button type="button" onClick={() => {
        setBaseline(project);
        setError('');
        setLatest(null);
        setConfirming(true);
        // Preserve any unresolved uncertainty if Cancel was used.
        onActiveChange(true);
      }}>
        Archive project
      </button>
    );
  }

  return (
    <section className={dashboardStyles.panel} aria-labelledby="project-archive-title" aria-busy={busy}>
      <h2 id="project-archive-title">Archive project?</h2>
      <p>You are archiving <strong>{baseline.name}</strong>.</p>
      <p>This does not delete the project or its related records. The project remains viewable, but its details can no longer be edited.</p>
      <p>This screen does not provide an unarchive action.</p>
      {error && <p role="alert" className={styles.error}>{error}</p>}
      {needsReview && !blocked && (
        <div>
          <button type="button" disabled={busy} onClick={() => void loadLatest()}>
            {busy ? 'Loading...' : 'Load latest project'}
          </button>
          {latest && (
            <section aria-label="Latest project to archive">
              <h3>Review latest saved details</h3>
              <dl>
                <dt>Name</dt><dd>{latest.name}</dd>
                <dt>Description</dt><dd>{latest.description || 'No description'}</dd>
                <dt>Target date</dt><dd>{latest.targetDate || 'No target date'}</dd>
                <dt>Status</dt><dd>{latest.status.replace(/_/g, ' ').toLowerCase()}</dd>
                <dt>Version</dt><dd>{latest.version}</dd>
              </dl>
              <button type="button" disabled={busy} onClick={() => {
                setBaseline(latest);
                setLatest(null);
                setNeedsReview(false);
                setError('Latest version selected. Confirm below only if you still want to archive this project.');
              }}>
                I reviewed the latest version
              </button>
            </section>
          )}
        </div>
      )}
      <button type="button" disabled={busy || needsReview || blocked} onClick={() => void archive()}>
        {busy ? 'Working...' : 'Confirm archive'}
      </button>{' '}
      <button type="button" disabled={busy} onClick={close}>Cancel</button>
    </section>
  );
}

function DashboardContent({ projectId }: { projectId: number }) {
  const { me } = useAuth();
  const [editingProject, setEditingProject] = useState(false);
  const [archiveActive, setArchiveActive] = useState(false);
  const [projectNotice, setProjectNotice] = useState('');
  const [dashboard, setDashboard] =
    useState<DashboardView | null>(null);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  useEffect(() => {
    let active = true;

    setLoading(true);
    setError('');
    setDashboard(null);

    projectsApi
      .dashboard(projectId)
      .then((result) => {
        if (!active) return;

        if (result.project.projectId !== projectId) {
          throw new Error(
            'The server returned a different project. Please try again.',
          );
        }

        setDashboard(result);
      })
      .catch((requestError: unknown) => {
        if (!active) return;

        if (requestError instanceof ApiError) {
          switch (requestError.code) {
            case 'UNAUTHENTICATED':
              setError('Please sign in to view this dashboard.');
              break;

            case 'FORBIDDEN':
              setError(
                'You do not have permission to view this project.',
              );
              break;

            case 'NOT_FOUND':
              setError('This project could not be found.');
              break;

            case 'NOT_IMPLEMENTED':
              setError(
                'The dashboard is not available on this server yet.',
              );
              break;

            case 'TIMEOUT':
            case 'NETWORK':
              setError(
                'Could not connect to the server. Please try again.',
              );
              break;

            default:
              setError(requestError.message);
          }
        } else {
          setError(
            requestError instanceof Error
              ? requestError.message
              : 'Could not load the dashboard.',
          );
        }
      })
      .finally(() => {
        if (active) setLoading(false);
      });

    return () => {
      active = false;
    };
  }, [projectId, reloadKey]);

  if (loading) {
    return (
      <section className={styles.page} aria-busy="true">
        <h1>Project dashboard</h1>
        <p role="status">Loading dashboard...</p>
      </section>
    );
  }

  if (error || !dashboard) {
    return (
      <section className={styles.page}>
        <h1>Project dashboard</h1>

        <p className={styles.error} role="alert">
          {error || 'No dashboard response was received.'}
        </p>

        <button
          type="button"
          onClick={() => setReloadKey((current) => current + 1)}
        >
          Retry
        </button>

        <p>
          <Link to="/teams">Back to my channels</Link>
        </p>
      </section>
    );
  }

  const project = dashboard.project;
  const isProjectLead =
    me?.user.systemRole === 'SYSTEM_ADMIN' ||
    me?.teams?.some(team => team.teamId === project.teamId && team.role === 'LEAD') === true;
  const canEditProject = project.archivedAt === null && isProjectLead;

  const statusLabels: Record<ProjectStatus, string> = {
    PLANNING: 'Planning',
    ACTIVE: 'Active',
    ON_HOLD: 'On hold',
    COMPLETED: 'Completed',
  };

  const taskStatusLabels = {
    NOT_STARTED: 'Not started',
    IN_PROGRESS: 'In progress',
    BLOCKED: 'Blocked',
    DONE: 'Done',
  };

  const deadlineStatusLabels = {
    COMPLETE: 'Complete',
    OVERDUE: 'Overdue',
    APPROACHING: 'Approaching',
    ON_SCHEDULE: 'On schedule',
  };

  function formatPercent(value: number): string {
    return `${value.toFixed(1).replace(/\.0$/, '')}%`;
  }

  return (
    <section className={`${styles.page} ${dashboardStyles.dashboard}`}>
      <p className={styles.backRow}>
        <Link to={`/teams/${project.teamId}`} className={styles.backLink}>
          <span aria-hidden="true">← </span>Back to team
        </Link>
      </p>
      <header className={dashboardStyles.header}>
        <div className={dashboardStyles.heroMain}>
          <p className={dashboardStyles.heroEyebrow}>Project</p>
          <h1>{project.name}</h1>
          <p className={dashboardStyles.heroDescription}>{project.description || 'No project description.'}</p>
          <dl className={dashboardStyles.details}>
            <div>
              <dt>Status</dt>
              <dd>{statusLabels[project.status]}</dd>
            </div>
            <div>
              <dt>Target date</dt>
              <dd>
                {project.targetDate ? (
                  <time dateTime={project.targetDate}>
                    {project.targetDate}
                  </time>
                ) : (
                  'No target date'
                )}
              </dd>
            </div>
            <div>
              <dt>Project availability</dt>
              <dd>
                {project.archivedAt === null
                  ? 'Not archived'
                  : 'Archived'}
              </dd>
            </div>
          </dl>
        </div>
        <div className={dashboardStyles.heroSide}>
          {dashboard.progressPercent !== null && (
            <p className={dashboardStyles.heroNumber} aria-hidden="true">
              {Math.round(dashboard.progressPercent)}
              <span>%</span>
            </p>
          )}
          {dashboard.progressPercent !== null && (
            <p className={dashboardStyles.heroCaption} aria-hidden="true">of effort points done</p>
          )}
          {canEditProject && !editingProject && !archiveActive && (
            <button type="button" className={dashboardStyles.heroButton} onClick={() => {
              setProjectNotice('');
              setEditingProject(true);
            }}>
              Edit project
            </button>
          )}
        </div>
        {projectNotice && <p role="status" className={dashboardStyles.heroNotice}>{projectNotice}</p>}
        {project.archivedAt !== null && (
          <p role="note" className={dashboardStyles.archiveNotice}>
            This project is archived. Its information remains
            available for viewing, but project editing is disabled.
          </p>
        )}
      </header>

      {canEditProject && !editingProject && (
        <DashboardProjectArchive
          project={project}
          onActiveChange={setArchiveActive}
          onProjectChanged={(updated, message) => {
            setDashboard(current => current ? { ...current, project: updated } : current);
            setArchiveActive(false);
            setProjectNotice(message);
          }}
        />
      )}

      {editingProject && canEditProject && (
        <DashboardProjectEditor
          project={project}
          onCancel={() => setEditingProject(false)}
          onSaved={(updated, wasSaved = true) => {
            setDashboard(current => current ? { ...current, project: updated } : current);
            setEditingProject(false);
            setProjectNotice(wasSaved ? 'Project updated successfully.' : 'Latest project details loaded. Your edits were discarded.');
          }}
        />
      )}

      <nav 
        className={dashboardStyles.navigation}
        aria-label="Project navigation"
      >
        <ul>
          <li>
            <Link to={`/projects/${projectId}/tasks`}>
              Tasks
            </Link>
          </li>
          <li>
            <Link to={`/projects/${projectId}/sprints`}>
              Sprints
            </Link>
          </li>
          <li>
            <Link to={`/projects/${projectId}/milestones`}>
              Milestones
            </Link>
          </li>
        </ul>
      </nav>
      
      <div className={dashboardStyles.panelGrid}>
        <section
          className={dashboardStyles.panel}
          aria-labelledby="dashboard-progress-title"
        >
          <h2 id="dashboard-progress-title">Project progress</h2>
  
          {dashboard.progressPercent === null ? (
            <p>No tasks yet.</p>
          ) : (
            <>
              <p>{formatPercent(dashboard.progressPercent)} complete</p>
  
              <progress
                aria-label="Project completion"
                max={100}
                value={dashboard.progressPercent}
              >
                {formatPercent(dashboard.progressPercent)}
              </progress>
  
              <p>
                Progress is based on completed effort points,
                not the number of completed tasks.
              </p>
            </>
          )}
        </section>

        <section 
          className={dashboardStyles.panel} 
          aria-labelledby="dashboard-assignments-title"
        >
          <h2 id="dashboard-assignments-title">Team assignments</h2>
  
          <p id="dashboard-assignment-explanation">
            Active tasks exclude completed tasks. Each assignee is
            credited with the task&apos;s full points; these are not
            allocation-weighted workload totals.
          </p>
  
          {dashboard.teamAssignments.length === 0 ? (
            <p>No team members to display.</p>
          ) : (
            <div
              className={dashboardStyles.tableWrapper}
              role="region"
              aria-label="Scrollable team assignment table"
              tabIndex={0}
            >
              <table aria-describedby="dashboard-assignment-explanation">
                <caption>Active assignments by team member</caption>
    
                <thead>
                  <tr>
                    <th scope="col">Member</th>
                    <th scope="col">Active tasks</th>
                    <th scope="col">Active points</th>
                  </tr>
                </thead>
    
                <tbody>
                  {dashboard.teamAssignments.map((member) => (
                    <tr key={member.userId}>
                      <th scope="row">{member.displayName}</th>
                      <td>{member.activeTaskCount}</td>
                      <td>{member.activePoints}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section className={dashboardStyles.panel} aria-labelledby="dashboard-deadlines-title">
          <h2 id="dashboard-deadlines-title">Upcoming deadlines</h2>
  
          <p>
            Incomplete tasks due today through seven days from today.
            Overdue tasks are not included in this list.
          </p>
  
          {dashboard.upcomingDeadlines.length === 0 ? (
            <p>No upcoming deadlines in this period.</p>
          ) : (
            <ul>
              {dashboard.upcomingDeadlines.map((task) => (
                <li key={task.taskId}>
                  <Link to={`/tasks/${task.taskId}`}>
                    {task.title}
                  </Link>
  
                  {' — '}
                  {taskStatusLabels[task.status]}
                  {' — Due: '}
  
                  {task.dueDate ? (
                    <time dateTime={task.dueDate}>
                      {task.dueDate}
                    </time>
                  ) : (
                    'No due date'
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>
  
        <section className={dashboardStyles.panel} aria-labelledby="dashboard-milestones-title">
          <h2 id="dashboard-milestones-title">Milestones</h2>
  
          {dashboard.milestones.length === 0 ? (
            <p>No milestones yet.</p>
          ) : (
            <ul>
              {dashboard.milestones.map((view) => {
                const milestone = view.milestone;
                const progress = view.progress;
                const needsAttention =
                  progress.deadlineStatus === 'OVERDUE' ||
                  progress.deadlineStatus === 'APPROACHING';
  
                return (
                  <li key={milestone.milestoneId}>
                    <h3>{milestone.name}</h3>
  
                    {milestone.description && (
                      <p>{milestone.description}</p>
                    )}
  
                    <p>
                      Target date:{' '}
                      <time dateTime={milestone.targetDate}>
                        {milestone.targetDate}
                      </time>
                    </p>
  
                    <p>
                      Deadline status:{' '}
                      {needsAttention ? (
                        <strong>
                          {deadlineStatusLabels[progress.deadlineStatus]}
                        </strong>
                      ) : (
                        deadlineStatusLabels[progress.deadlineStatus]
                      )}
                    </p>
  
                    {progress.progressPercent === null ? (
                      <p>No linked tasks.</p>
                    ) : (
                      <>
                        <p>
                          {formatPercent(progress.progressPercent)}
                          {' complete'}
                        </p>
  
                        <progress
                          aria-label={`${milestone.name} completion`}
                          max={100}
                          value={progress.progressPercent}
                        >
                          {formatPercent(progress.progressPercent)}
                        </progress>
                      </>
                    )}
                  </li>
                );
              })}
            </ul>
          )}
  
          <Link to={`/projects/${projectId}/milestones`}>
            View milestones
          </Link>
        </section>
  
        <section className={dashboardStyles.panel} aria-labelledby="dashboard-my-tasks-title">
          <h2 id="dashboard-my-tasks-title">My tasks</h2>
  
          <p>
            Tasks assigned to you in this project, including completed
            tasks.
          </p>
  
          {dashboard.myTasks.length === 0 ? (
            <p>You have no assigned tasks in this project.</p>
          ) : (
            <ul>
              {dashboard.myTasks.map((task) => (
                <li key={task.taskId}>
                  <Link to={`/tasks/${task.taskId}`}>
                    {task.title}
                  </Link>
  
                  {' — '}
                  {taskStatusLabels[task.status]}
                  {' — Due: '}
  
                  {task.dueDate ? (
                    <time dateTime={task.dueDate}>
                      {task.dueDate}
                    </time>
                  ) : (
                    'No due date'
                  )}
  
                  {task.overdue && <strong> — Overdue</strong>}
                </li>
              ))}
            </ul>
          )}
        </section>

        <CheckinCompletionPanel dashboard={dashboard} />
        <AlertsSummaryPanel dashboard={dashboard} />
        <ActivityPanel dashboard={dashboard} />

        <div className={dashboardStyles.panel}>
          <WorkloadPanel projectId={projectId} scope={isProjectLead ? 'team' : 'mine'} />
        </div>

        {isProjectLead && (
          <>
            {project.archivedAt === null && (
              <NotifyTeamPanel projectId={projectId} members={dashboard.teamAssignments} />
            )}
            <div className={dashboardStyles.panel}>
              <GuestLinksPanel projectId={projectId} />
            </div>
          </>
        )}
      </div>
    </section>
  );
}
