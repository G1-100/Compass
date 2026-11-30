package edu.usc.compass.teams;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.db.SqlWork;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.teams.TeamDtos.CreateTeamRequest;
import edu.usc.compass.teams.TeamDtos.RenameTeamRequest;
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

import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testing Plan cases for teams, memberships, invitations and projects. */
class TeamsTestPlan {

    @Disabled("Not implemented yet")
    @Test
    void wb6_lastLeadGuardBlocksDemoteAndLeave() {}

    @Test
    void unit1_promoteMemberToLead() throws Exception {
        // Arrange
        Database db = mock(Database.class);
        Connection connection = mock(Connection.class);
        MembershipDao membershipDao = mock(MembershipDao.class);
        AuditLogService auditLog = mock(AuditLogService.class);
        NotificationService notifications = mock(NotificationService.class);
        PermissionService permissions = mock(PermissionService.class);
        AuthContext ctx = mock(AuthContext.class);

        MembershipService service = new MembershipService(
                db,
                membershipDao,
                auditLog,
                notifications,
                permissions
        );

        Instant joinedAt = Instant.parse("2026-11-01T12:00:00Z");

        Membership actor = new Membership(
                100L,
                10L,
                7L,
                "Team Lead",
                TeamRole.LEAD,
                joinedAt,
                1
        );

        Membership target = new Membership(
                101L,
                10L,
                8L,
                "Alex",
                TeamRole.MEMBER,
                joinedAt,
                3
        );

        when(ctx.userId()).thenReturn(7L);

        when(membershipDao.findLeadsForUpdate(connection, 10L))
                .thenReturn(List.of(actor));

        when(membershipDao.findForUpdate(connection, 10L, 8L))
                .thenReturn(Optional.of(target));

        doAnswer(invocation -> {
            SqlWork<?> work = invocation.getArgument(0);
            return work.run(connection);
        }).when(db).inTransaction(any());

        // Act
        service.updateTeamMembership(
                ctx,
                10L,
                8L,
                MembershipAction.CHANGE_ROLE,
                TeamRole.LEAD,
                3
        );

        // Assert
        verify(permissions).require(
                ctx,
                Permission.MANAGE_MEMBERS,
                10L
        );

        var order = inOrder(membershipDao, auditLog);

        order.verify(membershipDao)
                .findLeadsForUpdate(connection, 10L);

        order.verify(membershipDao)
                .findForUpdate(connection, 10L, 8L);

        order.verify(membershipDao)
                .updateRole(connection, 101L, TeamRole.LEAD, 4);

        order.verify(auditLog).record(
                connection,
                10L,
                7L,
                8L,
                AuditEventType.ROLE_CHANGED,
                "Changed role from MEMBER to LEAD."
        );

        verifyNoMoreInteractions(membershipDao, auditLog);
        verifyNoInteractions(notifications);
    }

    @Test
    void unit2_roleChangeWithStaleVersionReturns409() throws Exception {
        // Arrange
        Database db = mock(Database.class);
        Connection connection = mock(Connection.class);
        MembershipDao membershipDao = mock(MembershipDao.class);
        AuditLogService auditLog = mock(AuditLogService.class);
        NotificationService notifications = mock(NotificationService.class);
        PermissionService permissions = mock(PermissionService.class);
        AuthContext ctx = mock(AuthContext.class);

        MembershipService service = new MembershipService(
                db,
                membershipDao,
                auditLog,
                notifications,
                permissions
        );

        Instant joinedAt = Instant.parse("2026-11-01T12:00:00Z");

        Membership actor = new Membership(
                100L,
                10L,
                7L,
                "Team Lead",
                TeamRole.LEAD,
                joinedAt,
                1
        );

        Membership current = new Membership(
                101L,
                10L,
                8L,
                "Alex",
                TeamRole.MEMBER,
                joinedAt,
                4
        );

        when(ctx.userId()).thenReturn(7L);

        when(membershipDao.findLeadsForUpdate(connection, 10L))
                .thenReturn(List.of(actor));

        when(membershipDao.findForUpdate(connection, 10L, 8L))
                .thenReturn(Optional.of(current));

        doAnswer(invocation -> {
            SqlWork<?> work = invocation.getArgument(0);
            return work.run(connection);
        }).when(db).inTransaction(any());

        // Act: submit version 3 while the stored version is 4.
        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTeamMembership(
                        ctx,
                        10L,
                        8L,
                        MembershipAction.CHANGE_ROLE,
                        TeamRole.LEAD,
                        3
                )
        );

        // Assert
        assertAll(
                () -> assertEquals(409, error.httpStatus()),
                () -> assertEquals(
                        ErrorCode.VERSION_CONFLICT,
                        error.code()
                ),
                () -> assertEquals(current, error.current())
        );

        verify(permissions).require(
                ctx,
                Permission.MANAGE_MEMBERS,
                10L
        );

        var order = inOrder(membershipDao);

        order.verify(membershipDao)
                .findLeadsForUpdate(connection, 10L);

        order.verify(membershipDao)
                .findForUpdate(connection, 10L, 8L);

        verifyNoMoreInteractions(membershipDao);
        verifyNoInteractions(auditLog, notifications);
    }

    @Disabled("Not implemented yet")
    @Test
    void unit3_removingOnlyLeadReturns409() {}

    @Disabled("Not implemented yet")
    @Test
    void unit4_memberLeavesTeam() {}

    @Disabled("Not implemented yet")
    @Test
    void unit5_invalidRemoveRequests() {}

    @Disabled("Requires database-backed rollback test")
    @Test
    void unit6_auditFailureRollsBackRemoval() {}

    @Test
    void unit7_teamNameLimits_rejectsInvalidNames() throws Exception {
        String[] invalidNames = {
                null,
                "",
                "   ",
                "A".repeat(61),
                "\uD83D\uDE00".repeat(61)
        };

        for (String name : invalidNames) {
            // Creation must reject invalid input before writing.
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
                    createFixture.teamDao,
                    createFixture.membershipDao
            );

            // Rename reads the team before validating its new name.
            TeamFixture renameFixture = new TeamFixture();

            Team existing = new Team(
                    10L,
                    "Original Team",
                    7L,
                    Instant.parse("2026-11-01T12:00:00Z"),
                    3
            );

            when(renameFixture.teamDao.findById(
                    renameFixture.connection,
                    10L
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

            verify(renameFixture.teamDao).findById(
                    renameFixture.connection,
                    10L
            );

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
                    10L,
                    expectedName,
                    7L,
                    Instant.parse("2026-11-01T12:00:00Z"),
                    1
            );

            when(fixture.teamDao.insert(
                    fixture.connection,
                    expectedName,
                    7L
            )).thenReturn(10L);

            when(fixture.teamDao.findById(
                    fixture.connection,
                    10L
            )).thenReturn(Optional.of(savedTeam));

            TeamWithRole result = fixture.service.createTeam(
                    fixture.ctx,
                    new CreateTeamRequest(submittedName)
            );

            assertEquals(savedTeam, result.team());
            assertEquals(TeamRole.LEAD, result.myRole());

            verify(fixture.teamDao).insert(
                    fixture.connection,
                    expectedName,
                    7L
            );

            verify(fixture.membershipDao).insert(
                    fixture.connection,
                    10L,
                    7L,
                    TeamRole.LEAD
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
            Instant createdAt = Instant.parse("2026-11-01T12:00:00Z");

            Team existing = new Team(
                    10L,
                    "Original Team",
                    7L,
                    createdAt,
                    3
            );

            Team renamed = new Team(
                    10L,
                    expectedName,
                    7L,
                    createdAt,
                    4
            );

            when(fixture.teamDao.findById(
                    fixture.connection,
                    10L
            )).thenReturn(
                    Optional.of(existing),
                    Optional.of(renamed)
            );

            when(fixture.teamDao.rename(
                    fixture.connection,
                    10L,
                    expectedName,
                    3
            )).thenReturn(true);

            Team result = fixture.service.renameTeam(
                    fixture.ctx,
                    10L,
                    new RenameTeamRequest(submittedName, 3)
            );

            assertEquals(renamed, result);

            verify(fixture.teamDao).rename(
                    fixture.connection,
                    10L,
                    expectedName,
                    3
            );

            verifyNoInteractions(fixture.membershipDao);
        }
    }

    @Disabled("Requires isolated test database")
    @Test
    void unit8_deletingTeamRemovesOnlyItsRecords() {}

    @Test
    void unit9_invitationExpiryBoundary() {
        Instant createdAt = Instant.parse("2026-11-01T12:00:00Z");
        Instant expiresAt = Instant.parse("2026-11-08T12:00:00Z");

        Invitation invitation = new Invitation(
                100L,
                10L,
                "Compass Team",
                "alex@usc.edu",
                TeamRole.MEMBER,
                InvitationStatus.PENDING,
                2L,
                createdAt,
                expiresAt,
                null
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

    @Disabled("Not implemented yet")
    @Test
    void unit10_acceptInvitationAsLead() {}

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
     * Fresh mocked dependencies for team-service scenarios.
     * Executes callbacks but does not test real SQL, commits,
     * rollbacks, or database locking.
     */
    private static class TeamFixture {

        final Database db = mock(Database.class);
        final Connection connection = mock(Connection.class);
        final TeamDao teamDao = mock(TeamDao.class);
        final MembershipDao membershipDao = mock(MembershipDao.class);
        final PermissionService permissions = mock(PermissionService.class);
        final AuthContext ctx = mock(AuthContext.class);

        final TeamService service = new TeamService(
                db,
                teamDao,
                membershipDao,
                permissions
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
}
