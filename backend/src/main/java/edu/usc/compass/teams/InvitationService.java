package edu.usc.compass.teams;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.EmailQueue;
import edu.usc.compass.notifications.EmailTemplates;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.teams.TeamDtos.InviteRequest;
import edu.usc.compass.teams.dao.InvitationDao;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.dao.TeamDao;
import edu.usc.compass.teams.model.TeamModels.Invitation;
import edu.usc.compass.teams.model.TeamModels.InvitationStatus;
import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamModels.Team;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Email invitations: expire after seven days and are matched by email.
 * No invitation token is stored or included in the email link.
 */
public class InvitationService {

    private final Database db;
    private final TeamDao teamDao;
    private final InvitationDao invitationDao;
    private final MembershipDao membershipDao;
    private final EmailQueue emailQueue;
    private final NotificationService notifications;
    private final PermissionService permissions;
    private final Clock clock;
    private final String publicSiteUrl;

    public InvitationService(
            Database db,
            TeamDao teamDao,
            InvitationDao invitationDao,
            MembershipDao membershipDao,
            EmailQueue emailQueue,
            NotificationService notifications,
            PermissionService permissions,
            Clock clock,
            String publicSiteUrl
    ) {
        this.db = db;
        this.teamDao = teamDao;
        this.invitationDao = invitationDao;
        this.membershipDao = membershipDao;
        this.emailQueue = emailQueue;
        this.notifications = notifications;
        this.permissions = permissions;
        this.clock = clock;
        this.publicSiteUrl = publicSiteUrl;
    }

    /**
     * POST /api/teams/{teamId}/invitations.
     * Creates an invitation and queues its email in the same transaction.
     */
    public Invitation invite(
            AuthContext ctx,
            long teamId,
            InviteRequest req
    ) {
        permissions.require(ctx, Permission.MANAGE_MEMBERS, teamId);

        if (req == null) {
            throw ApiException.badRequest(
                    "An invitation request body is required."
            );
        }

        String email = req.email() == null
                ? null
                : req.email().trim();

        new Validator()
                .required("email", email)
                .email("email", email)
                .required("role", req.role())
                .throwIfInvalid();

        return db.inTransaction(c -> {
            Team team = teamDao.findById(c, teamId)
                    .orElseThrow(ApiException::notFound);

            // Use the same lead-first locking convention as acceptance
            // and membership changes.
            membershipDao.findLeadsForUpdate(c, teamId);

            if (membershipDao.hasMemberWithEmail(c, teamId, email)) {
                throw ApiException.invalidState(
                        "This user is already a member of the team."
                );
            }

            // An overdue PENDING row still occupies the unique index.
            // Lock and expire it before attempting a replacement.
            for (Invitation candidate :
                    invitationDao.findPendingByEmail(c, email)) {

                if (candidate.teamId() != teamId) {
                    continue;
                }

                Invitation current = invitationDao
                        .findForUpdate(c, candidate.invitationId())
                        .orElseThrow(ApiException::notFound);

                if (current.status() == InvitationStatus.PENDING
                        && current.isExpired(clock.instant())) {
                    invitationDao.setStatus(
                            c,
                            current.invitationId(),
                            InvitationStatus.EXPIRED,
                            null
                    );
                }
            }

            if (invitationDao.hasPending(c, teamId, email)) {
                throw ApiException.invalidState(
                        "A pending invitation already exists for this email."
                );
            }

            Instant expiresAt = clock.instant()
                    .plus(Duration.ofDays(7));

            long invitationId;

            try {
                invitationId = invitationDao.insert(
                        c,
                        teamId,
                        email,
                        req.role(),
                        ctx.userId(),
                        expiresAt
                );
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw ApiException.invalidState(
                            "A pending invitation already exists for this email."
                    );
                }

                throw e;
            }

            Invitation created = invitationDao
                    .findForUpdate(c, invitationId)
                    .orElseThrow(() -> new IllegalStateException(
                            "The newly created invitation could not be retrieved."
                    ));

            emailQueue.enqueue(
                    c,
                    email,
                    EmailTemplates.invitation(
                            team.name(),
                            ctx.displayName(),
                            publicSiteUrl
                    )
            );

            return created;
        });
    }

    /**
     * GET /api/teams/{teamId}/invitations.
     * Reports overdue pending invitations as expired without writing.
     */
    public List<Invitation> listForTeam(
            AuthContext ctx,
            long teamId
    ) {
        permissions.require(ctx, Permission.MANAGE_MEMBERS, teamId);

        return db.withConnection(c -> {
            teamDao.findById(c, teamId)
                    .orElseThrow(ApiException::notFound);

            Instant now = clock.instant();

            return invitationDao.findByTeam(c, teamId)
                    .stream()
                    .map(invitation -> {
                        if (!invitation.isExpired(now)) {
                            return invitation;
                        }

                        return new Invitation(
                                invitation.invitationId(),
                                invitation.teamId(),
                                invitation.teamName(),
                                invitation.inviteeEmail(),
                                invitation.role(),
                                InvitationStatus.EXPIRED,
                                invitation.invitedBy(),
                                invitation.createdAt(),
                                invitation.expiresAt(),
                                invitation.respondedAt()
                        );
                    })
                    .toList();
        });
    }

    /**
     * DELETE /api/teams/{teamId}/invitations/{invitationId}.
     * Only pending, unexpired invitations may be revoked.
     */
    public void revoke(
            AuthContext ctx,
            long teamId,
            long invitationId
    ) {
        permissions.require(ctx, Permission.MANAGE_MEMBERS, teamId);

        db.inTransaction(c -> {
            Invitation invitation = invitationDao
                    .findForUpdate(c, invitationId)
                    .orElseThrow(ApiException::notFound);

            requireMatchingTeam(invitation, teamId);

            Instant now = clock.instant();
            requirePendingAndUnexpired(invitation, now);

            invitationDao.setStatus(
                    c,
                    invitationId,
                    InvitationStatus.REVOKED,
                    now
            );

            return null;
        });
    }

    /**
     * GET /api/users/me/invitations.
     * Returns pending, unexpired invitations addressed to the caller.
     */
    public List<Invitation> listMine(AuthContext ctx) {
        return db.withConnection(c -> {
            Instant now = clock.instant();

            return invitationDao.findPendingByEmail(c, ctx.email())
                    .stream()
                    .filter(invitation -> !invitation.isExpired(now))
                    .toList();
        });
    }

    /**
     * Accepts an invitation, creates the membership, and notifies
     * existing leads in one transaction.
     */
    public Membership accept(
            AuthContext ctx,
            long teamId,
            long invitationId
    ) {
        return db.inTransaction(c -> {
            // Lock leads before invitations/memberships.
            List<Membership> leads =
                    membershipDao.findLeadsForUpdate(c, teamId);

            Invitation invitation = invitationDao
                    .findForUpdate(c, invitationId)
                    .orElseThrow(ApiException::notFound);

            requireMatchingTeam(invitation, teamId);
            requireInvitee(invitation, ctx);

            Instant now = clock.instant();
            requirePendingAndUnexpired(invitation, now);

            if (membershipDao.find(c, teamId, ctx.userId()).isPresent()) {
                throw ApiException.invalidState(
                        "You are already a member of this team."
                );
            }

            try {
                membershipDao.insert(
                        c,
                        teamId,
                        ctx.userId(),
                        invitation.role()
                );
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    throw ApiException.invalidState(
                            "You are already a member of this team."
                    );
                }

                throw e;
            }

            invitationDao.setStatus(
                    c,
                    invitationId,
                    InvitationStatus.ACCEPTED,
                    now
            );

            List<Long> recipientIds = leads.stream()
                    .map(Membership::userId)
                    .toList();

            if (!recipientIds.isEmpty()) {
                notifications.notify(
                        c,
                        new NotificationRequest(
                                recipientIds,
                                NotificationType.MEMBER_JOINED,
                                null,
                                null,
                                ctx.displayName() + " joined "
                                        + invitation.teamName() + ".",
                                true
                        )
                );
            }

            return membershipDao.find(c, teamId, ctx.userId())
                    .orElseThrow(() -> new IllegalStateException(
                            "The newly created membership could not be retrieved."
                    ));
        });
    }

    /**
     * Declines a pending, unexpired invitation.
     * Only its recipient may perform this action.
     */
    public void decline(
            AuthContext ctx,
            long teamId,
            long invitationId
    ) {
        db.inTransaction(c -> {
            Invitation invitation = invitationDao
                    .findForUpdate(c, invitationId)
                    .orElseThrow(ApiException::notFound);

            requireMatchingTeam(invitation, teamId);
            requireInvitee(invitation, ctx);

            Instant now = clock.instant();
            requirePendingAndUnexpired(invitation, now);

            invitationDao.setStatus(
                    c,
                    invitationId,
                    InvitationStatus.DECLINED,
                    now
            );

            return null;
        });
    }

    private static void requireMatchingTeam(
            Invitation invitation,
            long teamId
    ) {
        if (invitation.teamId() != teamId) {
            throw ApiException.notFound();
        }
    }

    private static void requireInvitee(
            Invitation invitation,
            AuthContext ctx
    ) {
        if (!invitation.inviteeEmail().equalsIgnoreCase(ctx.email())) {
            throw ApiException.forbidden();
        }
    }

    private static void requirePendingAndUnexpired(
            Invitation invitation,
            Instant now
    ) {
        if (invitation.status() != InvitationStatus.PENDING
                || invitation.isExpired(now)) {
            throw ApiException.invalidState(
                    "This invitation is no longer pending or has expired."
            );
        }
    }
}
