package edu.usc.compass.teams;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.db.SqlWork;
import edu.usc.compass.notifications.EmailQueue;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.teams.TeamDtos.CreateTeamRequest;
import edu.usc.compass.teams.TeamDtos.InviteRequest;
import edu.usc.compass.teams.TeamDtos.RenameTeamRequest;
import edu.usc.compass.teams.dao.InvitationDao;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.dao.TeamDao;
import edu.usc.compass.teams.model.TeamModels.AuditEventType;
import edu.usc.compass.teams.model.TeamModels.Invitation;
import edu.usc.compass.teams.model.TeamModels.InvitationStatus;
import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamModels.MembershipAction;
import edu.usc.compass.teams.model.TeamModels.Team;
import edu.usc.compass.teams.model.TeamModels.TeamWithRole;
import edu.usc.compass.teams.model.TeamRole;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testing Plan cases for teams, memberships, invitations and projects. */
class TeamsTestPlan {

    private static final Instant CREATED_AT =
            Instant.parse("2026-11-01T12:00:00Z");

    private static final Instant NOW =
            Instant.parse("2026-11-04T12:00:00Z");

    @Disabled("Not implemented yet")
    @Test
    void wb6_lastLeadGuardBlocksDemoteAndLeave() {}

    @Test
    void unit1_promoteMemberToLead() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership actor = new Membership(
                100L, 10L, 7L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );
        Membership target = new Membership(
                101L, 10L, 8L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 3
        );

        when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                .thenReturn(List.of(actor));
        when(f.membershipDao.findForUpdate(f.connection, 10L, 8L))
                .thenReturn(Optional.of(target));

        f.service.updateTeamMembership(
                f.ctx, 10L, 8L,
                MembershipAction.CHANGE_ROLE, TeamRole.LEAD, 3
        );

        verify(f.permissions).require(
                f.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(f.membershipDao, f.auditLog);
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.membershipDao)
                .findForUpdate(f.connection, 10L, 8L);
        order.verify(f.membershipDao)
                .updateRole(f.connection, 101L, TeamRole.LEAD, 4);
        order.verify(f.auditLog).record(
                f.connection, 10L, 7L, 8L,
                AuditEventType.ROLE_CHANGED,
                "Changed role from MEMBER to LEAD."
        );

        verifyNoMoreInteractions(f.membershipDao, f.auditLog);
        verifyNoInteractions(f.notifications);
    }

    @Test
    void unit2_roleChangeWithStaleVersionReturns409() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership actor = new Membership(
                100L, 10L, 7L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );
        Membership current = new Membership(
                101L, 10L, 8L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 4
        );

        when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                .thenReturn(List.of(actor));
        when(f.membershipDao.findForUpdate(f.connection, 10L, 8L))
                .thenReturn(Optional.of(current));

        ApiException error = assertThrows(
                ApiException.class,
                () -> f.service.updateTeamMembership(
                        f.ctx, 10L, 8L,
                        MembershipAction.CHANGE_ROLE, TeamRole.LEAD, 3
                )
        );

        assertAll(
                () -> assertEquals(409, error.httpStatus()),
                () -> assertEquals(
                        ErrorCode.VERSION_CONFLICT, error.code()
                ),
                () -> assertEquals(current, error.current())
        );

        verify(f.permissions).require(
                f.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(f.membershipDao);
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.membershipDao)
                .findForUpdate(f.connection, 10L, 8L);

        verifyNoMoreInteractions(f.membershipDao);
        verifyNoInteractions(f.auditLog, f.notifications);
    }

    @Test
    void unit3_removingOnlyLeadReturns409() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership onlyLead = new Membership(
                100L, 10L, 7L, "Only Lead",
                TeamRole.LEAD, CREATED_AT, 3
        );

        when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                .thenReturn(List.of(onlyLead));
        when(f.membershipDao.findForUpdate(f.connection, 10L, 7L))
                .thenReturn(Optional.of(onlyLead));

        ApiException error = assertThrows(
                ApiException.class,
                () -> f.service.updateTeamMembership(
                        f.ctx, 10L, 7L,
                        MembershipAction.REMOVE, null, null
                )
        );

        assertAll(
                () -> assertEquals(409, error.httpStatus()),
                () -> assertEquals(
                        ErrorCode.INVALID_STATE, error.code()
                )
        );

        verify(f.permissions).require(
                f.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(f.membershipDao);
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.membershipDao)
                .findForUpdate(f.connection, 10L, 7L);

        verifyNoMoreInteractions(f.membershipDao);
        verifyNoInteractions(f.auditLog, f.notifications);
    }

    @Test
    void unit4_memberLeavesTeam() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership departing = new Membership(
                101L, 10L, 7L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 3
        );
        Membership firstLead = new Membership(
                102L, 10L, 8L, "Jordan",
                TeamRole.LEAD, CREATED_AT, 1
        );
        Membership secondLead = new Membership(
                103L, 10L, 9L, "Sam",
                TeamRole.LEAD, CREATED_AT, 1
        );

        when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                .thenReturn(List.of(firstLead, secondLead));
        when(f.membershipDao.findForUpdate(f.connection, 10L, 7L))
                .thenReturn(Optional.of(departing));

        f.service.updateTeamMembership(
                f.ctx, 10L, 7L,
                MembershipAction.LEAVE, null, null
        );

        ArgumentCaptor<NotificationRequest> captor =
                ArgumentCaptor.forClass(NotificationRequest.class);

        var order = inOrder(
                f.membershipDao, f.auditLog, f.notifications
        );
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.membershipDao)
                .findForUpdate(f.connection, 10L, 7L);
        order.verify(f.membershipDao)
                .delete(f.connection, 101L);
        order.verify(f.auditLog).record(
                f.connection, 10L, 7L, 7L,
                AuditEventType.MEMBER_LEFT,
                "Alex left team 10."
        );
        order.verify(f.notifications)
                .notify(eq(f.connection), captor.capture());

        NotificationRequest notification = captor.getValue();

        assertAll(
                () -> assertEquals(
                        List.of(8L, 9L), notification.recipientUserIds()
                ),
                () -> assertEquals(
                        NotificationType.MEMBER_LEFT, notification.type()
                ),
                () -> assertNull(notification.projectId()),
                () -> assertNull(notification.taskId()),
                () -> assertEquals(
                        "Alex left team 10.", notification.message()
                ),
                () -> assertTrue(notification.alsoEmail())
        );

        verifyNoInteractions(f.permissions);
        verifyNoMoreInteractions(
                f.membershipDao, f.auditLog, f.notifications
        );
    }

    @Test
    void unit5_invalidRemoveRequests() throws Exception {
        // Scenario 1: permission service denies removal.
        MembershipFixture unauthorized = new MembershipFixture();

        Membership lead = new Membership(
                102L, 10L, 9L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );
        Membership target = new Membership(
                101L, 10L, 8L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 1
        );

        when(unauthorized.membershipDao.findLeadsForUpdate(
                unauthorized.connection, 10L
        )).thenReturn(List.of(lead));

        when(unauthorized.membershipDao.findForUpdate(
                unauthorized.connection, 10L, 8L
        )).thenReturn(Optional.of(target));

        doThrow(ApiException.forbidden())
                .when(unauthorized.permissions)
                .require(
                        unauthorized.ctx,
                        Permission.MANAGE_MEMBERS,
                        10L
                );

        ApiException forbidden = assertThrows(
                ApiException.class,
                () -> unauthorized.service.updateTeamMembership(
                        unauthorized.ctx, 10L, 8L,
                        MembershipAction.REMOVE, null, null
                )
        );

        assertAll(
                () -> assertEquals(403, forbidden.httpStatus()),
                () -> assertEquals(ErrorCode.FORBIDDEN, forbidden.code())
        );

        verify(unauthorized.permissions).require(
                unauthorized.ctx, Permission.MANAGE_MEMBERS, 10L
        );
        verify(unauthorized.membershipDao)
                .findLeadsForUpdate(unauthorized.connection, 10L);
        verify(unauthorized.membershipDao)
                .findForUpdate(unauthorized.connection, 10L, 8L);

        verifyNoMoreInteractions(unauthorized.membershipDao);
        verifyNoInteractions(
                unauthorized.auditLog, unauthorized.notifications
        );

        // Scenario 2: target membership is missing.
        MembershipFixture missing = new MembershipFixture();

        Membership actorLead = new Membership(
                100L, 10L, 7L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );

        when(missing.membershipDao.findLeadsForUpdate(
                missing.connection, 10L
        )).thenReturn(List.of(actorLead));

        when(missing.membershipDao.findForUpdate(
                missing.connection, 10L, 999L
        )).thenReturn(Optional.empty());

        ApiException notFound = assertThrows(
                ApiException.class,
                () -> missing.service.updateTeamMembership(
                        missing.ctx, 10L, 999L,
                        MembershipAction.REMOVE, null, null
                )
        );

        assertAll(
                () -> assertEquals(404, notFound.httpStatus()),
                () -> assertEquals(ErrorCode.NOT_FOUND, notFound.code())
        );

        verify(missing.membershipDao)
                .findLeadsForUpdate(missing.connection, 10L);
        verify(missing.membershipDao)
                .findForUpdate(missing.connection, 10L, 999L);

        verifyNoMoreInteractions(missing.membershipDao);
        verifyNoInteractions(missing.auditLog, missing.notifications);

        // Scenario 3: user 7 cannot leave on behalf of user 8.
        MembershipFixture wrongTarget = new MembershipFixture();

        ApiException invalidLeave = assertThrows(
                ApiException.class,
                () -> wrongTarget.service.updateTeamMembership(
                        wrongTarget.ctx, 10L, 8L,
                        MembershipAction.LEAVE, null, null
                )
        );

        assertAll(
                () -> assertEquals(403, invalidLeave.httpStatus()),
                () -> assertEquals(
                        ErrorCode.FORBIDDEN, invalidLeave.code()
                )
        );

        verifyNoInteractions(
                wrongTarget.db,
                wrongTarget.membershipDao,
                wrongTarget.auditLog,
                wrongTarget.notifications,
                wrongTarget.permissions
        );
    }

    @Disabled("Requires database-backed rollback test")
    @Test
    void unit6_auditFailureRollsBackRemoval() {}

    @Test
    void unit7_teamNameLimits_rejectsInvalidNames() throws Exception {
        String[] invalidNames = {
                null, "", "   ",
                "A".repeat(61),
                "\uD83D\uDE00".repeat(61)
        };

        for (String name : invalidNames) {
            TeamFixture createFixture = new TeamFixture();

            ApiException createError = assertThrows(
                    ApiException.class,
                    () -> createFixture.service.createTeam(
                            createFixture.ctx,
                            new CreateTeamRequest(name)
                    ),
                    "Creation should reject name: " + name
            );

            assertEquals(400, createError.httpStatus());
            assertNotNull(createError.fields());
            assertTrue(createError.fields().containsKey("name"));

            verifyNoInteractions(
                    createFixture.teamDao, createFixture.membershipDao
            );

            TeamFixture renameFixture = new TeamFixture();

            Team existing = new Team(
                    10L, "Original Team", 7L, CREATED_AT, 3
            );

            when(renameFixture.teamDao.findById(
                    renameFixture.connection, 10L
            )).thenReturn(Optional.of(existing));

            ApiException renameError = assertThrows(
                    ApiException.class,
                    () -> renameFixture.service.renameTeam(
                            renameFixture.ctx,
                            10L,
                            new RenameTeamRequest(name, 3)
                    ),
                    "Rename should reject name: " + name
            );

            assertEquals(400, renameError.httpStatus());
            assertNotNull(renameError.fields());
            assertTrue(renameError.fields().containsKey("name"));

            verify(renameFixture.teamDao)
                    .findById(renameFixture.connection, 10L);

            verifyNoMoreInteractions(renameFixture.teamDao);
            verifyNoInteractions(renameFixture.membershipDao);
        }
    }

    @Test
    void unit7_teamNameLimits_acceptsValidCreateNames() throws Exception {
        String[][] cases = validTeamNames();

        for (String[] testCase : cases) {
            String submitted = testCase[0];
            String expected = testCase[1];
            TeamFixture f = new TeamFixture();

            Team savedTeam = new Team(
                    10L, expected, 7L, CREATED_AT, 1
            );

            when(f.teamDao.insert(f.connection, expected, 7L))
                    .thenReturn(10L);
            when(f.teamDao.findById(f.connection, 10L))
                    .thenReturn(Optional.of(savedTeam));

            TeamWithRole result = f.service.createTeam(
                    f.ctx, new CreateTeamRequest(submitted)
            );

            assertEquals(savedTeam, result.team());
            assertEquals(TeamRole.LEAD, result.myRole());

            verify(f.teamDao).insert(f.connection, expected, 7L);
            verify(f.membershipDao).insert(
                    f.connection, 10L, 7L, TeamRole.LEAD
            );
        }
    }

    @Test
    void unit7_teamNameLimits_acceptsValidRenameNames() throws Exception {
        String[][] cases = validTeamNames();

        for (String[] testCase : cases) {
            String submitted = testCase[0];
            String expected = testCase[1];
            TeamFixture f = new TeamFixture();

            Team existing = new Team(
                    10L, "Original Team", 7L, CREATED_AT, 3
            );
            Team renamed = new Team(
                    10L, expected, 7L, CREATED_AT, 4
            );

            when(f.teamDao.findById(f.connection, 10L))
                    .thenReturn(
                            Optional.of(existing), Optional.of(renamed)
                    );
            when(f.teamDao.rename(f.connection, 10L, expected, 3))
                    .thenReturn(true);

            Team result = f.service.renameTeam(
                    f.ctx, 10L, new RenameTeamRequest(submitted, 3)
            );

            assertEquals(renamed, result);
            verify(f.teamDao).rename(f.connection, 10L, expected, 3);
            verifyNoInteractions(f.membershipDao);
        }
    }

    @Disabled("Requires isolated test database")
    @Test
    void unit8_deletingTeamRemovesOnlyItsRecords() {}

    @Test
    void unit9_invitationExpiryBoundary() {
        Instant expiresAt = Instant.parse("2026-11-08T12:00:00Z");

        Invitation invitation = new Invitation(
                100L, 10L, "Compass Team", "alex@usc.edu",
                TeamRole.MEMBER, InvitationStatus.PENDING,
                2L, CREATED_AT, expiresAt, null
        );

        assertAll(
                () -> assertFalse(
                        invitation.isExpired(expiresAt.minusNanos(1)),
                        "Invitation must not expire before expiration."
                ),
                () -> assertFalse(
                        invitation.isExpired(expiresAt),
                        "Invitation remains valid exactly at expiration."
                ),
                () -> assertTrue(
                        invitation.isExpired(expiresAt.plusNanos(1)),
                        "Invitation expires strictly after expiration."
                )
        );
    }

    @Test
    void unit10_acceptInvitationAsLead() throws Exception {
        InvitationFixture f = new InvitationFixture();

        Membership existingLead = new Membership(
                100L, 10L, 8L, "Jordan",
                TeamRole.LEAD, CREATED_AT, 1
        );

        Invitation invitation = new Invitation(
                200L, 10L, "Compass Team", "Alex@usc.edu",
                TeamRole.LEAD, InvitationStatus.PENDING,
                8L, CREATED_AT,
                Instant.parse("2026-11-08T12:00:00Z"),
                null
        );

        Membership created = new Membership(
                101L, 10L, 7L, "Alex",
                TeamRole.LEAD, NOW, 1
        );

        when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                .thenReturn(List.of(existingLead));
        when(f.invitationDao.findForUpdate(f.connection, 200L))
                .thenReturn(Optional.of(invitation));
        when(f.membershipDao.find(f.connection, 10L, 7L))
                .thenReturn(Optional.empty(), Optional.of(created));
        when(f.membershipDao.insert(
                f.connection, 10L, 7L, TeamRole.LEAD
        )).thenReturn(101L);

        Membership result = f.service.accept(f.ctx, 10L, 200L);

        assertAll(
                () -> assertEquals(created, result),
                () -> assertEquals(TeamRole.LEAD, result.role()),
                () -> assertEquals(7L, result.userId()),
                () -> assertEquals(10L, result.teamId())
        );

        ArgumentCaptor<NotificationRequest> captor =
                ArgumentCaptor.forClass(NotificationRequest.class);

        var order = inOrder(
                f.membershipDao, f.invitationDao, f.notifications
        );
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.invitationDao)
                .findForUpdate(f.connection, 200L);
        order.verify(f.membershipDao)
                .find(f.connection, 10L, 7L);
        order.verify(f.membershipDao)
                .insert(f.connection, 10L, 7L, TeamRole.LEAD);
        order.verify(f.invitationDao).setStatus(
                f.connection, 200L, InvitationStatus.ACCEPTED, NOW
        );
        order.verify(f.notifications)
                .notify(eq(f.connection), captor.capture());
        order.verify(f.membershipDao)
                .find(f.connection, 10L, 7L);

        NotificationRequest notification = captor.getValue();

        assertAll(
                () -> assertEquals(
                        List.of(8L), notification.recipientUserIds()
                ),
                () -> assertEquals(
                        NotificationType.MEMBER_JOINED, notification.type()
                ),
                () -> assertNull(notification.projectId()),
                () -> assertNull(notification.taskId()),
                () -> assertEquals(
                        "Alex joined Compass Team.", notification.message()
                ),
                () -> assertTrue(notification.alsoEmail())
        );

        verify(f.db).inTransaction(any());
        verifyNoMoreInteractions(
                f.membershipDao, f.invitationDao, f.notifications
        );
        verifyNoInteractions(f.permissions, f.emailQueue, f.teamDao);
    }

    @Test
    void unit11_closedInvitationsCannotBeAccepted() throws Exception {
        InvitationStatus[] statuses = {
                InvitationStatus.ACCEPTED,
                InvitationStatus.DECLINED,
                InvitationStatus.REVOKED,
                InvitationStatus.EXPIRED,
                InvitationStatus.PENDING
        };

        for (InvitationStatus status : statuses) {
            InvitationFixture f = new InvitationFixture();

            Membership existingLead = new Membership(
                    100L, 10L, 8L, "Jordan",
                    TeamRole.LEAD, CREATED_AT, 1
            );

            Instant expiresAt = status == InvitationStatus.PENDING
                    ? NOW.minusNanos(1)
                    : NOW.plusSeconds(3600);

            Instant respondedAt =
                    status == InvitationStatus.ACCEPTED
                            || status == InvitationStatus.DECLINED
                            || status == InvitationStatus.REVOKED
                            ? NOW.minusSeconds(60)
                            : null;

            Invitation invitation = new Invitation(
                    200L, 10L, "Compass Team", "alex@usc.edu",
                    TeamRole.LEAD, status, 8L,
                    CREATED_AT, expiresAt, respondedAt
            );

            when(f.membershipDao.findLeadsForUpdate(f.connection, 10L))
                    .thenReturn(List.of(existingLead));
            when(f.invitationDao.findForUpdate(f.connection, 200L))
                    .thenReturn(Optional.of(invitation));

            ApiException error = assertThrows(
                    ApiException.class,
                    () -> f.service.accept(f.ctx, 10L, 200L),
                    "Acceptance must reject status " + status
            );

            assertAll(
                    "Rejected invitation: " + status,
                    () -> assertEquals(409, error.httpStatus()),
                    () -> assertEquals(
                            ErrorCode.INVALID_STATE, error.code()
                    )
            );

            var order = inOrder(f.membershipDao, f.invitationDao);
            order.verify(f.membershipDao)
                    .findLeadsForUpdate(f.connection, 10L);
            order.verify(f.invitationDao)
                    .findForUpdate(f.connection, 200L);

            verifyNoMoreInteractions(f.membershipDao, f.invitationDao);
            verifyNoInteractions(
                    f.notifications, f.emailQueue,
                    f.permissions, f.teamDao
            );
            verify(f.db).inTransaction(any());
        }
    }

    @Test
    void unit12_invalidInvitationsRejected() throws Exception {
        // Scenario 1: invalid email addresses.
        String[] invalidEmails = {
                null,
                "",
                "   ",
                "not-an-email",
                "alex@",
                "@usc.edu",
                "alex smith@usc.edu",
                "a".repeat(247) + "@usc.edu"
        };

        for (String email : invalidEmails) {
            InvitationFixture f = new InvitationFixture();

            ApiException error = assertThrows(
                    ApiException.class,
                    () -> f.service.invite(
                            f.ctx,
                            10L,
                            new InviteRequest(email, TeamRole.MEMBER)
                    ),
                    "Invitation should reject email: " + email
            );

            assertAll(
                    () -> assertEquals(400, error.httpStatus()),
                    () -> assertEquals(
                            ErrorCode.VALIDATION_FAILED, error.code()
                    ),
                    () -> assertNotNull(error.fields())
            );
            assertTrue(error.fields().containsKey("email"));

            // Invalid input must be rejected before database work.
            verifyNoInteractions(
                    f.db, f.teamDao, f.invitationDao,
                    f.membershipDao, f.emailQueue, f.notifications
            );
        }

        // Scenario 2: missing role.
        InvitationFixture missingRole = new InvitationFixture();

        ApiException roleError = assertThrows(
                ApiException.class,
                () -> missingRole.service.invite(
                        missingRole.ctx,
                        10L,
                        new InviteRequest("new@usc.edu", null)
                )
        );

        assertEquals(400, roleError.httpStatus());
        assertEquals(ErrorCode.VALIDATION_FAILED, roleError.code());
        assertNotNull(roleError.fields());
        assertTrue(roleError.fields().containsKey("role"));

        verifyNoInteractions(
                missingRole.db,
                missingRole.teamDao,
                missingRole.invitationDao,
                missingRole.membershipDao,
                missingRole.emailQueue,
                missingRole.notifications
        );

        // Scenario 3: missing request body.
        InvitationFixture missingBody = new InvitationFixture();

        ApiException bodyError = assertThrows(
                ApiException.class,
                () -> missingBody.service.invite(
                        missingBody.ctx, 10L, null
                )
        );

        assertEquals(400, bodyError.httpStatus());
        assertEquals(ErrorCode.VALIDATION_FAILED, bodyError.code());

        verifyNoInteractions(
                missingBody.db,
                missingBody.teamDao,
                missingBody.invitationDao,
                missingBody.membershipDao,
                missingBody.emailQueue,
                missingBody.notifications
        );

        Team team = new Team(
                10L, "Compass Team", 7L, CREATED_AT, 1
        );

        Membership lead = new Membership(
                100L, 10L, 7L, "Alex",
                TeamRole.LEAD, CREATED_AT, 1
        );

        // Scenario 4: email belongs to an existing member.
        InvitationFixture existingMember = new InvitationFixture();

        when(existingMember.teamDao.findById(
                existingMember.connection, 10L
        )).thenReturn(Optional.of(team));

        when(existingMember.membershipDao.findLeadsForUpdate(
                existingMember.connection, 10L
        )).thenReturn(List.of(lead));

        when(existingMember.membershipDao.hasMemberWithEmail(
                existingMember.connection, 10L, "member@usc.edu"
        )).thenReturn(true);

        ApiException memberError = assertThrows(
                ApiException.class,
                () -> existingMember.service.invite(
                        existingMember.ctx,
                        10L,
                        new InviteRequest(
                                "member@usc.edu", TeamRole.MEMBER
                        )
                )
        );

        assertEquals(409, memberError.httpStatus());
        assertEquals(ErrorCode.INVALID_STATE, memberError.code());

        verify(existingMember.teamDao)
                .findById(existingMember.connection, 10L);
        verify(existingMember.membershipDao)
                .findLeadsForUpdate(existingMember.connection, 10L);
        verify(existingMember.membershipDao).hasMemberWithEmail(
                existingMember.connection, 10L, "member@usc.edu"
        );

        verifyNoMoreInteractions(
                existingMember.teamDao, existingMember.membershipDao
        );
        verifyNoInteractions(
                existingMember.invitationDao,
                existingMember.emailQueue,
                existingMember.notifications
        );

        // Scenario 5: an unexpired pending invitation already exists.
        InvitationFixture duplicate = new InvitationFixture();

        Invitation pending = new Invitation(
                200L, 10L, "Compass Team", "new@usc.edu",
                TeamRole.MEMBER, InvitationStatus.PENDING,
                7L, CREATED_AT, NOW.plusSeconds(3600), null
        );

        when(duplicate.teamDao.findById(duplicate.connection, 10L))
                .thenReturn(Optional.of(team));
        when(duplicate.membershipDao.findLeadsForUpdate(
                duplicate.connection, 10L
        )).thenReturn(List.of(lead));
        when(duplicate.membershipDao.hasMemberWithEmail(
                duplicate.connection, 10L, "new@usc.edu"
        )).thenReturn(false);
        when(duplicate.invitationDao.findPendingByEmail(
                duplicate.connection, "new@usc.edu"
        )).thenReturn(List.of(pending));
        when(duplicate.invitationDao.findForUpdate(
                duplicate.connection, 200L
        )).thenReturn(Optional.of(pending));
        when(duplicate.invitationDao.hasPending(
                duplicate.connection, 10L, "new@usc.edu"
        )).thenReturn(true);

        ApiException duplicateError = assertThrows(
                ApiException.class,
                () -> duplicate.service.invite(
                        duplicate.ctx,
                        10L,
                        new InviteRequest(
                                "new@usc.edu", TeamRole.MEMBER
                        )
                )
        );

        assertEquals(409, duplicateError.httpStatus());
        assertEquals(ErrorCode.INVALID_STATE, duplicateError.code());

        verify(duplicate.teamDao)
                .findById(duplicate.connection, 10L);
        verify(duplicate.membershipDao)
                .findLeadsForUpdate(duplicate.connection, 10L);
        verify(duplicate.membershipDao).hasMemberWithEmail(
                duplicate.connection, 10L, "new@usc.edu"
        );
        verify(duplicate.invitationDao)
                .findPendingByEmail(duplicate.connection, "new@usc.edu");
        verify(duplicate.invitationDao)
                .findForUpdate(duplicate.connection, 200L);
        verify(duplicate.invitationDao)
                .hasPending(duplicate.connection, 10L, "new@usc.edu");

        verifyNoMoreInteractions(
                duplicate.teamDao,
                duplicate.membershipDao,
                duplicate.invitationDao
        );
        verifyNoInteractions(
                duplicate.emailQueue, duplicate.notifications
        );

        // Scenario 6: permission service denies invitation creation.
        InvitationFixture unauthorized = new InvitationFixture();

        doThrow(ApiException.forbidden())
                .when(unauthorized.permissions)
                .require(
                        unauthorized.ctx,
                        Permission.MANAGE_MEMBERS,
                        10L
                );

        ApiException forbidden = assertThrows(
                ApiException.class,
                () -> unauthorized.service.invite(
                        unauthorized.ctx,
                        10L,
                        new InviteRequest(
                                "new@usc.edu", TeamRole.MEMBER
                        )
                )
        );

        assertEquals(403, forbidden.httpStatus());
        assertEquals(ErrorCode.FORBIDDEN, forbidden.code());

        verify(unauthorized.permissions).require(
                unauthorized.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        verifyNoInteractions(
                unauthorized.db,
                unauthorized.teamDao,
                unauthorized.invitationDao,
                unauthorized.membershipDao,
                unauthorized.emailQueue,
                unauthorized.notifications
        );
    }

    @Disabled("Requires isolated test database")
    @Test
    void reg2_renamingProjectKeepsRelatedRecords() {}

    @Disabled("Dashboard implementation deferred")
    @Test
    void reg14_dashboardIsProjectSpecific() {}

    private static String[][] validTeamNames() {
        return new String[][] {
                {"A", "A"},
                {"A".repeat(60), "A".repeat(60)},
                {"  Compass Team  ", "Compass Team"},
                {"  " + "A".repeat(60) + "  ", "A".repeat(60)},
                {
                        "\uD83D\uDE00".repeat(60),
                        "\uD83D\uDE00".repeat(60)
                }
        };
    }

    /**
     * Fixtures execute callbacks against mocks.
     * They do not verify actual SQL, commits, rollbacks, or row locks.
     */
    private static class MembershipFixture {

        final Database db = mock(Database.class);
        final Connection connection = mock(Connection.class);
        final MembershipDao membershipDao = mock(MembershipDao.class);
        final AuditLogService auditLog = mock(AuditLogService.class);
        final NotificationService notifications =
                mock(NotificationService.class);
        final PermissionService permissions =
                mock(PermissionService.class);
        final AuthContext ctx = mock(AuthContext.class);

        final MembershipService service = new MembershipService(
                db, membershipDao, auditLog, notifications, permissions
        );

        MembershipFixture() {
            when(ctx.userId()).thenReturn(7L);

            doAnswer(invocation -> {
                SqlWork<?> work = invocation.getArgument(0);
                return work.run(connection);
            }).when(db).inTransaction(any());
        }
    }

    private static class TeamFixture {

        final Database db = mock(Database.class);
        final Connection connection = mock(Connection.class);
        final TeamDao teamDao = mock(TeamDao.class);
        final MembershipDao membershipDao = mock(MembershipDao.class);
        final PermissionService permissions =
                mock(PermissionService.class);
        final AuthContext ctx = mock(AuthContext.class);

        final TeamService service = new TeamService(
                db, teamDao, membershipDao, permissions
        );

        TeamFixture() {
            when(ctx.userId()).thenReturn(7L);
            when(ctx.roleIn(10L))
                    .thenReturn(Optional.of(TeamRole.LEAD));

            doAnswer(invocation -> {
                SqlWork<?> work = invocation.getArgument(0);
                return work.run(connection);
            }).when(db).inTransaction(any());
        }
    }

    private static class InvitationFixture {

        final Database db = mock(Database.class);
        final Connection connection = mock(Connection.class);
        final TeamDao teamDao = mock(TeamDao.class);
        final InvitationDao invitationDao = mock(InvitationDao.class);
        final MembershipDao membershipDao = mock(MembershipDao.class);
        final EmailQueue emailQueue = mock(EmailQueue.class);
        final NotificationService notifications =
                mock(NotificationService.class);
        final PermissionService permissions =
                mock(PermissionService.class);
        final AuthContext ctx = mock(AuthContext.class);
        final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        final InvitationService service = new InvitationService(
                db,
                teamDao,
                invitationDao,
                membershipDao,
                emailQueue,
                notifications,
                permissions,
                clock,
                "http://localhost:5173"
        );

        InvitationFixture() {
            when(ctx.userId()).thenReturn(7L);
            when(ctx.email()).thenReturn("alex@usc.edu");
            when(ctx.displayName()).thenReturn("Alex");

            doAnswer(invocation -> {
                SqlWork<?> work = invocation.getArgument(0);
                return work.run(connection);
            }).when(db).inTransaction(any());
        }
    }
}
