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
        MembershipFixture fixture = new MembershipFixture();

        Membership actor = new Membership(
                100L, 10L, 7L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );

        Membership target = new Membership(
                101L, 10L, 8L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 3
        );

        when(fixture.membershipDao.findLeadsForUpdate(
                fixture.connection, 10L
        )).thenReturn(List.of(actor));

        when(fixture.membershipDao.findForUpdate(
                fixture.connection, 10L, 8L
        )).thenReturn(Optional.of(target));

        fixture.service.updateTeamMembership(
                fixture.ctx, 10L, 8L,
                MembershipAction.CHANGE_ROLE, TeamRole.LEAD, 3
        );

        verify(fixture.permissions).require(
                fixture.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(fixture.membershipDao, fixture.auditLog);

        order.verify(fixture.membershipDao)
                .findLeadsForUpdate(fixture.connection, 10L);

        order.verify(fixture.membershipDao)
                .findForUpdate(fixture.connection, 10L, 8L);

        order.verify(fixture.membershipDao)
                .updateRole(fixture.connection, 101L, TeamRole.LEAD, 4);

        order.verify(fixture.auditLog).record(
                fixture.connection, 10L, 7L, 8L,
                AuditEventType.ROLE_CHANGED,
                "Changed role from MEMBER to LEAD."
        );

        verifyNoMoreInteractions(fixture.membershipDao, fixture.auditLog);
        verifyNoInteractions(fixture.notifications);
    }

    @Test
    void unit2_roleChangeWithStaleVersionReturns409() throws Exception {
        MembershipFixture fixture = new MembershipFixture();

        Membership actor = new Membership(
                100L, 10L, 7L, "Team Lead",
                TeamRole.LEAD, CREATED_AT, 1
        );

        Membership current = new Membership(
                101L, 10L, 8L, "Alex",
                TeamRole.MEMBER, CREATED_AT, 4
        );

        when(fixture.membershipDao.findLeadsForUpdate(
                fixture.connection, 10L
        )).thenReturn(List.of(actor));

        when(fixture.membershipDao.findForUpdate(
                fixture.connection, 10L, 8L
        )).thenReturn(Optional.of(current));

        ApiException error = assertThrows(
                ApiException.class,
                () -> fixture.service.updateTeamMembership(
                        fixture.ctx, 10L, 8L,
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

        verify(fixture.permissions).require(
                fixture.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(fixture.membershipDao);

        order.verify(fixture.membershipDao)
                .findLeadsForUpdate(fixture.connection, 10L);

        order.verify(fixture.membershipDao)
                .findForUpdate(fixture.connection, 10L, 8L);

        verifyNoMoreInteractions(fixture.membershipDao);
        verifyNoInteractions(fixture.auditLog, fixture.notifications);
    }

    @Test
    void unit3_removingOnlyLeadReturns409() throws Exception {
        MembershipFixture fixture = new MembershipFixture();

        Membership onlyLead = new Membership(
                100L, 10L, 7L, "Only Lead",
                TeamRole.LEAD, CREATED_AT, 3
        );

        when(fixture.membershipDao.findLeadsForUpdate(
                fixture.connection, 10L
        )).thenReturn(List.of(onlyLead));

        when(fixture.membershipDao.findForUpdate(
                fixture.connection, 10L, 7L
        )).thenReturn(Optional.of(onlyLead));

        ApiException error = assertThrows(
                ApiException.class,
                () -> fixture.service.updateTeamMembership(
                        fixture.ctx, 10L, 7L,
                        MembershipAction.REMOVE, null, null
                )
        );

        assertAll(
                () -> assertEquals(409, error.httpStatus()),
                () -> assertEquals(
                        ErrorCode.INVALID_STATE, error.code()
                )
        );

        verify(fixture.permissions).require(
                fixture.ctx, Permission.MANAGE_MEMBERS, 10L
        );

        var order = inOrder(fixture.membershipDao);

        order.verify(fixture.membershipDao)
                .findLeadsForUpdate(fixture.connection, 10L);

        order.verify(fixture.membershipDao)
                .findForUpdate(fixture.connection, 10L, 7L);

        verifyNoMoreInteractions(fixture.membershipDao);
        verifyNoInteractions(fixture.auditLog, fixture.notifications);
    }

    @Test
    void unit4_memberLeavesTeam() throws Exception {
        MembershipFixture fixture = new MembershipFixture();

        Membership departingMember = new Membership(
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

        when(fixture.membershipDao.findLeadsForUpdate(
                fixture.connection, 10L
        )).thenReturn(List.of(firstLead, secondLead));

        when(fixture.membershipDao.findForUpdate(
                fixture.connection, 10L, 7L
        )).thenReturn(Optional.of(departingMember));

        fixture.service.updateTeamMembership(
                fixture.ctx, 10L, 7L,
                MembershipAction.LEAVE, null, null
        );

        ArgumentCaptor<NotificationRequest> captor =
                ArgumentCaptor.forClass(NotificationRequest.class);

        var order = inOrder(
                fixture.membershipDao,
                fixture.auditLog,
                fixture.notifications
        );

        order.verify(fixture.membershipDao)
                .findLeadsForUpdate(fixture.connection, 10L);

        order.verify(fixture.membershipDao)
                .findForUpdate(fixture.connection, 10L, 7L);

        order.verify(fixture.membershipDao)
                .delete(fixture.connection, 101L);

        order.verify(fixture.auditLog).record(
                fixture.connection, 10L, 7L, 7L,
                AuditEventType.MEMBER_LEFT,
                "Alex left team 10."
        );

        order.verify(fixture.notifications).notify(
                eq(fixture.connection), captor.capture()
        );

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

        verifyNoInteractions(fixture.permissions);
        verifyNoMoreInteractions(
                fixture.membershipDao,
                fixture.auditLog,
                fixture.notifications
        );
    }

    @Test
    void unit5_invalidRemoveRequests() throws Exception {
        // An ordinary member cannot remove another member.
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

        // A nonexistent target produces 404.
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

        // User 7 cannot use LEAVE for user 8.
        MembershipFixture wrongLeaveTarget = new MembershipFixture();

        ApiException invalidLeave = assertThrows(
                ApiException.class,
                () -> wrongLeaveTarget.service.updateTeamMembership(
                        wrongLeaveTarget.ctx, 10L, 8L,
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
                wrongLeaveTarget.db,
                wrongLeaveTarget.membershipDao,
                wrongLeaveTarget.auditLog,
                wrongLeaveTarget.notifications,
                wrongLeaveTarget.permissions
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
        String[][] cases = {
                {"A", "A"},
                {"A".repeat(60), "A".repeat(60)},
                {"  Compass Team  ", "Compass Team"},
                {"  " + "A".repeat(60) + "  ", "A".repeat(60)},
                {
                        "\uD83D\uDE00".repeat(60),
                        "\uD83D\uDE00".repeat(60)
                }
        };

        for (String[] testCase : cases) {
            String submittedName = testCase[0];
            String expectedName = testCase[1];
            TeamFixture fixture = new TeamFixture();

            Team savedTeam = new Team(
                    10L, expectedName, 7L, CREATED_AT, 1
            );

            when(fixture.teamDao.insert(
                    fixture.connection, expectedName, 7L
            )).thenReturn(10L);

            when(fixture.teamDao.findById(
                    fixture.connection, 10L
            )).thenReturn(Optional.of(savedTeam));

            TeamWithRole result = fixture.service.createTeam(
                    fixture.ctx,
                    new CreateTeamRequest(submittedName)
            );

            assertEquals(savedTeam, result.team());
            assertEquals(TeamRole.LEAD, result.myRole());

            verify(fixture.teamDao)
                    .insert(fixture.connection, expectedName, 7L);

            verify(fixture.membershipDao).insert(
                    fixture.connection, 10L, 7L, TeamRole.LEAD
            );
        }
    }

    @Test
    void unit7_teamNameLimits_acceptsValidRenameNames() throws Exception {
        String[][] cases = {
                {"A", "A"},
                {"A".repeat(60), "A".repeat(60)},
                {"  Compass Team  ", "Compass Team"},
                {"  " + "A".repeat(60) + "  ", "A".repeat(60)},
                {
                        "\uD83D\uDE00".repeat(60),
                        "\uD83D\uDE00".repeat(60)
                }
        };

        for (String[] testCase : cases) {
            String submittedName = testCase[0];
            String expectedName = testCase[1];
            TeamFixture fixture = new TeamFixture();

            Team existing = new Team(
                    10L, "Original Team", 7L, CREATED_AT, 3
            );

            Team renamed = new Team(
                    10L, expectedName, 7L, CREATED_AT, 4
            );

            when(fixture.teamDao.findById(
                    fixture.connection, 10L
            )).thenReturn(
                    Optional.of(existing), Optional.of(renamed)
            );

            when(fixture.teamDao.rename(
                    fixture.connection, 10L, expectedName, 3
            )).thenReturn(true);

            Team result = fixture.service.renameTeam(
                    fixture.ctx,
                    10L,
                    new RenameTeamRequest(submittedName, 3)
            );

            assertEquals(renamed, result);

            verify(fixture.teamDao)
                    .rename(fixture.connection, 10L, expectedName, 3);

            verifyNoInteractions(fixture.membershipDao);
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
                        "Invitation must not expire before its expiration time."
                ),
                () -> assertFalse(
                        invitation.isExpired(expiresAt),
                        "Invitation must remain valid exactly at expiration."
                ),
                () -> assertTrue(
                        invitation.isExpired(expiresAt.plusNanos(1)),
                        "Invitation must expire strictly after expiration."
                )
        );
    }

    @Test
    void unit10_acceptInvitationAsLead() throws Exception {
        // Arrange: user 7 is invited as a lead and is not yet a member.
        InvitationFixture fixture = new InvitationFixture();

        Membership existingLead = new Membership(
                100L, 10L, 8L, "Jordan",
                TeamRole.LEAD, CREATED_AT, 1
        );

        Invitation invitation = new Invitation(
                200L,
                10L,
                "Compass Team",
                "Alex@usc.edu",
                TeamRole.LEAD,
                InvitationStatus.PENDING,
                8L,
                CREATED_AT,
                Instant.parse("2026-11-08T12:00:00Z"),
                null
        );

        Membership createdMembership = new Membership(
                101L, 10L, 7L, "Alex",
                TeamRole.LEAD, NOW, 1
        );

        when(fixture.membershipDao.findLeadsForUpdate(
                fixture.connection, 10L
        )).thenReturn(List.of(existingLead));

        when(fixture.invitationDao.findForUpdate(
                fixture.connection, 200L
        )).thenReturn(Optional.of(invitation));

        // First lookup: not a member. Second lookup: inserted membership.
        when(fixture.membershipDao.find(
                fixture.connection, 10L, 7L
        )).thenReturn(
                Optional.empty(),
                Optional.of(createdMembership)
        );

        when(fixture.membershipDao.insert(
                fixture.connection, 10L, 7L, TeamRole.LEAD
        )).thenReturn(101L);

        // Act
        Membership result = fixture.service.accept(
                fixture.ctx, 10L, 200L
        );

        // Assert
        assertAll(
                () -> assertEquals(createdMembership, result),
                () -> assertEquals(TeamRole.LEAD, result.role()),
                () -> assertEquals(7L, result.userId()),
                () -> assertEquals(10L, result.teamId())
        );

        ArgumentCaptor<NotificationRequest> captor =
                ArgumentCaptor.forClass(NotificationRequest.class);

        var order = inOrder(
                fixture.membershipDao,
                fixture.invitationDao,
                fixture.notifications
        );

        order.verify(fixture.membershipDao)
                .findLeadsForUpdate(fixture.connection, 10L);

        order.verify(fixture.invitationDao)
                .findForUpdate(fixture.connection, 200L);

        order.verify(fixture.membershipDao)
                .find(fixture.connection, 10L, 7L);

        order.verify(fixture.membershipDao)
                .insert(fixture.connection, 10L, 7L, TeamRole.LEAD);

        order.verify(fixture.invitationDao).setStatus(
                fixture.connection,
                200L,
                InvitationStatus.ACCEPTED,
                NOW
        );

        order.verify(fixture.notifications).notify(
                eq(fixture.connection), captor.capture()
        );

        order.verify(fixture.membershipDao)
                .find(fixture.connection, 10L, 7L);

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

        verify(fixture.db).inTransaction(any());

        verifyNoMoreInteractions(
                fixture.membershipDao,
                fixture.invitationDao,
                fixture.notifications
        );

        // Acceptance does not require an existing team role or
        // directly enqueue another invitation email.
        verifyNoInteractions(
                fixture.permissions,
                fixture.emailQueue,
                fixture.teamDao
        );
    }

    @Disabled("Not implemented yet")
    @Test
    void unit11_closedInvitationsCannotBeAccepted() {}

    @Disabled("Not implemented yet")
    @Test
    void unit12_invalidInvitationsRejected() {}

    @Disabled("Requires isolated test database")
    @Test
    void reg2_renamingProjectKeepsRelatedRecords() {}

    @Disabled("Dashboard implementation deferred")
    @Test
    void reg14_dashboardIsProjectSpecific() {}

    /**
     * Executes service callbacks using mocks.
     * These fixtures do not test real SQL, commits, rollbacks, or locks.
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
