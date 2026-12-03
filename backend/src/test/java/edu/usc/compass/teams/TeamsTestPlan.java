package edu.usc.compass.teams;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.AppConfig;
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
import edu.usc.compass.teams.dao.AuditDao;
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
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testing Plan cases for teams, memberships, invitations and projects. */
class TeamsTestPlan {

    private static final Instant CREATED_AT =
            Instant.parse("2026-11-01T12:00:00Z");

    private static final Instant NOW =
            Instant.parse("2026-11-04T12:00:00Z");

    @Test
    void wb6_lastLeadGuardBlocksDemoteAndLeave() throws Exception {
        MembershipAction[] actions = {
                MembershipAction.CHANGE_ROLE,
                MembershipAction.LEAVE
        };

        for (MembershipAction action : actions) {
            for (int leadCount : new int[] {1, 2}) {
                MembershipFixture f = new MembershipFixture();

                Membership target = membership(
                        100L, 7L, "Alex", TeamRole.LEAD, 3
                );
                Membership otherLead = membership(
                        102L, 8L, "Jordan", TeamRole.LEAD, 1
                );

                List<Membership> leads = leadCount == 1
                        ? List.of(target)
                        : List.of(target, otherLead);

                when(f.membershipDao.findLeadsForUpdate(
                        f.connection, 10L
                )).thenReturn(leads);

                when(f.membershipDao.findForUpdate(
                        f.connection, 10L, 7L
                )).thenReturn(Optional.of(target));

                TeamRole newRole = action == MembershipAction.CHANGE_ROLE
                        ? TeamRole.MEMBER
                        : null;

                Integer version = action == MembershipAction.CHANGE_ROLE
                        ? Integer.valueOf(3)
                        : null;

                if (leadCount == 1) {
                    ApiException error = assertThrows(
                            ApiException.class,
                            () -> f.service.updateTeamMembership(
                                    f.ctx, 10L, 7L,
                                    action, newRole, version
                            ),
                            "The only lead must not lose their role: " + action
                    );

                    assertApiError(error, 409, ErrorCode.INVALID_STATE);

                    verifyMembershipReads(f, 7L);
                    verifyNoMoreInteractions(f.membershipDao);
                    verifyNoInteractions(f.auditLog, f.notifications);
                } else {
                    assertDoesNotThrow(() ->
                            f.service.updateTeamMembership(
                                    f.ctx, 10L, 7L,
                                    action, newRole, version
                            )
                    );

                    var order = inOrder(
                            f.membershipDao, f.auditLog, f.notifications
                    );

                    order.verify(f.membershipDao)
                            .findLeadsForUpdate(f.connection, 10L);
                    order.verify(f.membershipDao)
                            .findForUpdate(f.connection, 10L, 7L);

                    if (action == MembershipAction.CHANGE_ROLE) {
                        order.verify(f.membershipDao).updateRole(
                                f.connection, 100L, TeamRole.MEMBER, 4
                        );

                        order.verify(f.auditLog).record(
                                f.connection, 10L, 7L, 7L,
                                AuditEventType.ROLE_CHANGED,
                                "Changed role from LEAD to MEMBER."
                        );

                        verifyNoInteractions(f.notifications);
                    } else {
                        ArgumentCaptor<NotificationRequest> captor =
                                ArgumentCaptor.forClass(
                                        NotificationRequest.class
                                );

                        order.verify(f.membershipDao)
                                .delete(f.connection, 100L);

                        order.verify(f.auditLog).record(
                                f.connection, 10L, 7L, 7L,
                                AuditEventType.MEMBER_LEFT,
                                "Alex left team 10."
                        );

                        order.verify(f.notifications).notify(
                                eq(f.connection), captor.capture()
                        );

                        assertNotification(
                                captor.getValue(),
                                List.of(8L),
                                NotificationType.MEMBER_LEFT,
                                "Alex left team 10."
                        );
                    }

                    verifyNoMoreInteractions(
                            f.membershipDao, f.auditLog, f.notifications
                    );
                }

                if (action == MembershipAction.CHANGE_ROLE) {
                    verify(f.permissions).require(
                            f.ctx, Permission.MANAGE_MEMBERS, 10L
                    );
                } else {
                    verifyNoInteractions(f.permissions);
                }
            }
        }
    }

    @Test
    void unit1_promoteMemberToLead() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership actor = membership(
                100L, 7L, "Team Lead", TeamRole.LEAD, 1
        );
        Membership target = membership(
                101L, 8L, "Alex", TeamRole.MEMBER, 3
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

        Membership actor = membership(
                100L, 7L, "Team Lead", TeamRole.LEAD, 1
        );
        Membership current = membership(
                101L, 8L, "Alex", TeamRole.MEMBER, 4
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

        assertApiError(error, 409, ErrorCode.VERSION_CONFLICT);
        assertEquals(current, error.current());

        verify(f.permissions).require(
                f.ctx, Permission.MANAGE_MEMBERS, 10L
        );
        verifyMembershipReads(f, 8L);

        verifyNoMoreInteractions(f.membershipDao);
        verifyNoInteractions(f.auditLog, f.notifications);
    }

    @Test
    void unit3_removingOnlyLeadReturns409() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership onlyLead = membership(
                100L, 7L, "Only Lead", TeamRole.LEAD, 3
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

        assertApiError(error, 409, ErrorCode.INVALID_STATE);

        verify(f.permissions).require(
                f.ctx, Permission.MANAGE_MEMBERS, 10L
        );
        verifyMembershipReads(f, 7L);

        verifyNoMoreInteractions(f.membershipDao);
        verifyNoInteractions(f.auditLog, f.notifications);
    }

    @Test
    void unit4_memberLeavesTeam() throws Exception {
        MembershipFixture f = new MembershipFixture();

        Membership departing = membership(
                101L, 7L, "Alex", TeamRole.MEMBER, 3
        );
        Membership firstLead = membership(
                102L, 8L, "Jordan", TeamRole.LEAD, 1
        );
        Membership secondLead = membership(
                103L, 9L, "Sam", TeamRole.LEAD, 1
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

        assertNotification(
                captor.getValue(),
                List.of(8L, 9L),
                NotificationType.MEMBER_LEFT,
                "Alex left team 10."
        );

        verifyNoInteractions(f.permissions);
        verifyNoMoreInteractions(
                f.membershipDao, f.auditLog, f.notifications
        );
    }

    @Test
    void unit5_invalidRemoveRequests() throws Exception {
        // Permission service denies removal.
        MembershipFixture unauthorized = new MembershipFixture();

        Membership lead = membership(
                102L, 9L, "Team Lead", TeamRole.LEAD, 1
        );
        Membership target = membership(
                101L, 8L, "Alex", TeamRole.MEMBER, 1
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

        assertApiError(forbidden, 403, ErrorCode.FORBIDDEN);

        verify(unauthorized.permissions).require(
                unauthorized.ctx, Permission.MANAGE_MEMBERS, 10L
        );
        verifyMembershipReads(unauthorized, 8L);

        verifyNoMoreInteractions(unauthorized.membershipDao);
        verifyNoInteractions(
                unauthorized.auditLog, unauthorized.notifications
        );

        // Target membership does not exist.
        MembershipFixture missing = new MembershipFixture();

        Membership actorLead = membership(
                100L, 7L, "Team Lead", TeamRole.LEAD, 1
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

        assertApiError(notFound, 404, ErrorCode.NOT_FOUND);
        verifyMembershipReads(missing, 999L);

        verifyNoMoreInteractions(missing.membershipDao);
        verifyNoInteractions(missing.auditLog, missing.notifications);

        // User 7 cannot leave on behalf of user 8.
        MembershipFixture wrongTarget = new MembershipFixture();

        ApiException invalidLeave = assertThrows(
                ApiException.class,
                () -> wrongTarget.service.updateTeamMembership(
                        wrongTarget.ctx, 10L, 8L,
                        MembershipAction.LEAVE, null, null
                )
        );

        assertApiError(invalidLeave, 403, ErrorCode.FORBIDDEN);

        verifyNoInteractions(
                wrongTarget.db,
                wrongTarget.membershipDao,
                wrongTarget.auditLog,
                wrongTarget.notifications,
                wrongTarget.permissions
        );
    }

    @EnabledIfEnvironmentVariable(
            named = "COMPASS_TEST_DB_URL",
            matches = "jdbc:postgresql:.*"
    )
    @Test
    void unit6_auditFailureRollsBackRemoval() throws Exception {
        try (Database realDb = Database.fromConfig(
                AppConfig.from(Map.of(
                        "SUPABASE_DB_URL",
                        System.getenv("COMPASS_TEST_DB_URL")
                ))
        )) {
            MembershipDao realMembershipDao = new MembershipDao();
            AuditDao realAuditDao = new AuditDao();
    
            RollbackSeed seed = seedRollbackFixture(realDb);
    
            try {
                // Confirm the starting membership was committed.
                Membership before = realDb.withConnection(c ->
                        realMembershipDao
                                .find(c, seed.teamId(), seed.targetUserId())
                                .orElseThrow()
                );
    
                assertEquals(
                        seed.targetMembershipId(),
                        before.membershipId()
                );
    
                AuditLogService failingAudit = mock(AuditLogService.class);
                NotificationService notifications =
                        mock(NotificationService.class);
    
                IllegalStateException simulatedFailure =
                        new IllegalStateException(
                                "Simulated audit failure."
                        );
    
                doAnswer(invocation -> {
                    Connection transactionConnection =
                            invocation.getArgument(0);
    
                    // Prove the real DELETE already occurred inside
                    // the transaction before we simulate the failure.
                    assertTrue(
                            realMembershipDao.find(
                                    transactionConnection,
                                    seed.teamId(),
                                    seed.targetUserId()
                            ).isEmpty(),
                            "The membership should be deleted inside the transaction."
                    );
    
                    // Insert a real audit row before throwing. This lets
                    // us verify that this write rolls back as well.
                    realAuditDao.insert(
                            transactionConnection,
                            seed.teamId(),
                            seed.actorUserId(),
                            seed.targetUserId(),
                            AuditEventType.MEMBER_REMOVED,
                            "Rollback test audit entry."
                    );
    
                    throw simulatedFailure;
                }).when(failingAudit).record(
                        any(Connection.class),
                        eq(seed.teamId()),
                        eq(Long.valueOf(seed.actorUserId())),
                        eq(Long.valueOf(seed.targetUserId())),
                        eq(AuditEventType.MEMBER_REMOVED),
                        anyString()
                );
    
                AuthContext actor = mock(AuthContext.class);
    
                when(actor.userId()).thenReturn(seed.actorUserId());
                when(actor.roleIn(seed.teamId()))
                        .thenReturn(Optional.of(TeamRole.LEAD));
    
                // Real transaction manager, membership DAO, and permissions.
                MembershipService service = new MembershipService(
                        realDb,
                        realMembershipDao,
                        failingAudit,
                        notifications,
                        new PermissionService()
                );
    
                IllegalStateException error = assertThrows(
                        IllegalStateException.class,
                        () -> service.updateTeamMembership(
                                actor,
                                seed.teamId(),
                                seed.targetUserId(),
                                MembershipAction.REMOVE,
                                null,
                                null
                        )
                );
    
                assertSame(simulatedFailure, error);
    
                // A fresh connection checkout reads the committed state
                // after Database.inTransaction has rolled back.
                Membership after = realDb.withConnection(c ->
                        realMembershipDao
                                .find(c, seed.teamId(), seed.targetUserId())
                                .orElseThrow()
                );
    
                assertEquals(
                        before,
                        after,
                        "Rollback must restore the original membership."
                );
    
                boolean leadStillExists = realDb.withConnection(c ->
                        realMembershipDao.find(
                                c,
                                seed.teamId(),
                                seed.actorUserId()
                        ).isPresent()
                );
    
                assertTrue(leadStillExists);
    
                long auditCount = realDb.withConnection(c ->
                        realAuditDao.countByTeam(c, seed.teamId())
                );
    
                assertEquals(
                        0L,
                        auditCount,
                        "The audit row inserted before failure must also roll back."
                );
    
                verify(failingAudit).record(
                        any(Connection.class),
                        eq(seed.teamId()),
                        eq(Long.valueOf(seed.actorUserId())),
                        eq(Long.valueOf(seed.targetUserId())),
                        eq(AuditEventType.MEMBER_REMOVED),
                        anyString()
                );
    
                // Audit failed before notification queueing was reached.
                verifyNoInteractions(notifications);
            } finally {
                cleanupRollbackFixture(realDb, seed);
            }
        }
    }

    @Test
    void unit7_teamNameLimits_rejectsInvalidNames() throws Exception {
        String[] invalidNames = {
                null, "", "   ",
                "A".repeat(61),
                "\uD83D\uDE00".repeat(61)
        };

        for (String name : invalidNames) {
            TeamFixture create = new TeamFixture();

            ApiException createError = assertThrows(
                    ApiException.class,
                    () -> create.service.createTeam(
                            create.ctx, new CreateTeamRequest(name)
                    ),
                    "Creation should reject name: " + name
            );

            assertFieldError(createError, "name");
            verifyNoInteractions(create.teamDao, create.membershipDao);

            TeamFixture rename = new TeamFixture();
            Team existing = new Team(
                    10L, "Original Team", 7L, CREATED_AT, 3
            );

            when(rename.teamDao.findById(rename.connection, 10L))
                    .thenReturn(Optional.of(existing));

            ApiException renameError = assertThrows(
                    ApiException.class,
                    () -> rename.service.renameTeam(
                            rename.ctx, 10L,
                            new RenameTeamRequest(name, 3)
                    ),
                    "Rename should reject name: " + name
            );

            assertFieldError(renameError, "name");

            verify(rename.teamDao).findById(rename.connection, 10L);
            verifyNoMoreInteractions(rename.teamDao);
            verifyNoInteractions(rename.membershipDao);
        }
    }

    @Test
    void unit7_teamNameLimits_acceptsValidCreateNames() throws Exception {
        for (String[] testCase : validTeamNames()) {
            String submitted = testCase[0];
            String expected = testCase[1];
            TeamFixture f = new TeamFixture();

            Team saved = new Team(
                    10L, expected, 7L, CREATED_AT, 1
            );

            when(f.teamDao.insert(f.connection, expected, 7L))
                    .thenReturn(10L);
            when(f.teamDao.findById(f.connection, 10L))
                    .thenReturn(Optional.of(saved));

            TeamWithRole result = f.service.createTeam(
                    f.ctx, new CreateTeamRequest(submitted)
            );

            assertEquals(saved, result.team());
            assertEquals(TeamRole.LEAD, result.myRole());

            verify(f.teamDao).insert(f.connection, expected, 7L);
            verify(f.membershipDao).insert(
                    f.connection, 10L, 7L, TeamRole.LEAD
            );
        }
    }

    @Test
    void unit7_teamNameLimits_acceptsValidRenameNames() throws Exception {
        for (String[] testCase : validTeamNames()) {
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

        Membership existingLead = membership(
                100L, 8L, "Jordan", TeamRole.LEAD, 1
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

        assertNotification(
                captor.getValue(),
                List.of(8L),
                NotificationType.MEMBER_JOINED,
                "Alex joined Compass Team."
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

            Membership lead = membership(
                    100L, 8L, "Jordan", TeamRole.LEAD, 1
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
                    .thenReturn(List.of(lead));
            when(f.invitationDao.findForUpdate(f.connection, 200L))
                    .thenReturn(Optional.of(invitation));

            ApiException error = assertThrows(
                    ApiException.class,
                    () -> f.service.accept(f.ctx, 10L, 200L),
                    "Acceptance must reject status " + status
            );

            assertApiError(error, 409, ErrorCode.INVALID_STATE);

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
        // Invalid email input.
        String[] invalidEmails = {
                null, "", "   ", "not-an-email",
                "alex@", "@usc.edu", "alex smith@usc.edu",
                "a".repeat(247) + "@usc.edu"
        };

        for (String email : invalidEmails) {
            InvitationFixture f = new InvitationFixture();

            ApiException error = assertThrows(
                    ApiException.class,
                    () -> f.service.invite(
                            f.ctx, 10L,
                            new InviteRequest(email, TeamRole.MEMBER)
                    ),
                    "Invitation should reject email: " + email
            );

            assertFieldError(error, "email");
            verifyNoInvitationWork(f);
        }

        // Missing role.
        InvitationFixture missingRole = new InvitationFixture();

        ApiException roleError = assertThrows(
                ApiException.class,
                () -> missingRole.service.invite(
                        missingRole.ctx, 10L,
                        new InviteRequest("new@usc.edu", null)
                )
        );

        assertFieldError(roleError, "role");
        verifyNoInvitationWork(missingRole);

        // Missing body.
        InvitationFixture missingBody = new InvitationFixture();

        ApiException bodyError = assertThrows(
                ApiException.class,
                () -> missingBody.service.invite(
                        missingBody.ctx, 10L, null
                )
        );

        assertApiError(bodyError, 400, ErrorCode.VALIDATION_FAILED);
        verifyNoInvitationWork(missingBody);

        Team team = new Team(
                10L, "Compass Team", 7L, CREATED_AT, 1
        );
        Membership lead = membership(
                100L, 7L, "Alex", TeamRole.LEAD, 1
        );

        // Email belongs to an existing team member.
        InvitationFixture member = new InvitationFixture();

        when(member.teamDao.findById(member.connection, 10L))
                .thenReturn(Optional.of(team));
        when(member.membershipDao.findLeadsForUpdate(
                member.connection, 10L
        )).thenReturn(List.of(lead));
        when(member.membershipDao.hasMemberWithEmail(
                member.connection, 10L, "member@usc.edu"
        )).thenReturn(true);

        ApiException memberError = assertThrows(
                ApiException.class,
                () -> member.service.invite(
                        member.ctx, 10L,
                        new InviteRequest("member@usc.edu", TeamRole.MEMBER)
                )
        );

        assertApiError(memberError, 409, ErrorCode.INVALID_STATE);

        verify(member.teamDao).findById(member.connection, 10L);
        verify(member.membershipDao)
                .findLeadsForUpdate(member.connection, 10L);
        verify(member.membershipDao).hasMemberWithEmail(
                member.connection, 10L, "member@usc.edu"
        );

        verifyNoMoreInteractions(member.teamDao, member.membershipDao);
        verifyNoInteractions(
                member.invitationDao, member.emailQueue, member.notifications
        );

        // Unexpired pending invitation already exists.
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
                        duplicate.ctx, 10L,
                        new InviteRequest("new@usc.edu", TeamRole.MEMBER)
                )
        );

        assertApiError(duplicateError, 409, ErrorCode.INVALID_STATE);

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
        verifyNoInteractions(duplicate.emailQueue, duplicate.notifications);

        // Permission service denies invitation creation.
        InvitationFixture unauthorized = new InvitationFixture();

        doThrow(ApiException.forbidden())
                .when(unauthorized.permissions)
                .require(
                        unauthorized.ctx, Permission.MANAGE_MEMBERS, 10L
                );

        ApiException forbidden = assertThrows(
                ApiException.class,
                () -> unauthorized.service.invite(
                        unauthorized.ctx, 10L,
                        new InviteRequest("new@usc.edu", TeamRole.MEMBER)
                )
        );

        assertApiError(forbidden, 403, ErrorCode.FORBIDDEN);

        verify(unauthorized.permissions).require(
                unauthorized.ctx, Permission.MANAGE_MEMBERS, 10L
        );
        verifyNoInvitationWork(unauthorized);
    }

    @Disabled("Requires isolated test database")
    @Test
    void reg2_renamingProjectKeepsRelatedRecords() {}

    @Disabled("Dashboard implementation deferred")
    @Test
    void reg14_dashboardIsProjectSpecific() {}

    // ---- Shared assertion/data helpers ----

    private static Membership membership(
            long membershipId,
            long userId,
            String name,
            TeamRole role,
            int version
    ) {
        return new Membership(
                membershipId, 10L, userId,
                name, role, CREATED_AT, version
        );
    }

    private static void assertApiError(
            ApiException error,
            int status,
            ErrorCode code
    ) {
        assertAll(
                () -> assertEquals(status, error.httpStatus()),
                () -> assertEquals(code, error.code())
        );
    }

    private static void assertFieldError(
            ApiException error,
            String field
    ) {
        assertApiError(error, 400, ErrorCode.VALIDATION_FAILED);
        assertNotNull(error.fields());
        assertTrue(
                error.fields().containsKey(field),
                "Expected a validation error for " + field
        );
    }

    private static void assertNotification(
            NotificationRequest notification,
            List<Long> recipients,
            NotificationType type,
            String message
    ) {
        assertAll(
                () -> assertEquals(
                        recipients, notification.recipientUserIds()
                ),
                () -> assertEquals(type, notification.type()),
                () -> assertNull(notification.projectId()),
                () -> assertNull(notification.taskId()),
                () -> assertEquals(message, notification.message()),
                () -> assertTrue(notification.alsoEmail())
        );
    }

    private static void verifyMembershipReads(
            MembershipFixture f,
            long targetUserId
    ) throws Exception {
        var order = inOrder(f.membershipDao);
        order.verify(f.membershipDao)
                .findLeadsForUpdate(f.connection, 10L);
        order.verify(f.membershipDao)
                .findForUpdate(f.connection, 10L, targetUserId);
    }

    private static void verifyNoInvitationWork(InvitationFixture f) {
        verifyNoInteractions(
                f.db, f.teamDao, f.invitationDao,
                f.membershipDao, f.emailQueue, f.notifications
        );
    }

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

    private record RollbackSeed(
            long teamId,
            long actorUserId,
            long targetUserId,
            long targetMembershipId
    ) {
    }
    
    private static RollbackSeed seedRollbackFixture(Database db) {
        return db.inTransaction(c -> {
            String suffix = UUID.randomUUID().toString();
    
            long actorId = insertRollbackUser(
                    c,
                    "rollback-lead-" + suffix + "@example.test",
                    "Rollback Lead"
            );
    
            long targetId = insertRollbackUser(
                    c,
                    "rollback-member-" + suffix + "@example.test",
                    "Rollback Member"
            );
    
            TeamDao teams = new TeamDao();
            MembershipDao memberships = new MembershipDao();
    
            long teamId = teams.insert(
                    c,
                    "Rollback Test Team",
                    actorId
            );
    
            memberships.insert(
                    c,
                    teamId,
                    actorId,
                    TeamRole.LEAD
            );
    
            long targetMembershipId = memberships.insert(
                    c,
                    teamId,
                    targetId,
                    TeamRole.MEMBER
            );
    
            return new RollbackSeed(
                    teamId,
                    actorId,
                    targetId,
                    targetMembershipId
            );
        });
    }
    
    private static long insertRollbackUser(
            Connection c,
            String email,
            String displayName
    ) throws SQLException {
        String sql = """
                INSERT INTO users (
                    email,
                    display_name,
                    activated
                )
                VALUES (?, ?, TRUE)
                RETURNING user_id
                """;
    
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, email);
            ps.setString(2, displayName);
    
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException(
                            "Creating a rollback-test user returned no ID."
                    );
                }
    
                return rs.getLong("user_id");
            }
        }
    }
    
    private static void cleanupRollbackFixture(
            Database db,
            RollbackSeed seed
    ) {
        db.inTransaction(c -> {
            // Delete only the specific team created by this test.
            // Its memberships and audit rows cascade.
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM teams WHERE team_id = ?"
            )) {
                ps.setLong(1, seed.teamId());
                ps.executeUpdate();
            }
    
            // Delete only the two synthetic accounts created by this test.
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM users WHERE user_id IN (?, ?)"
            )) {
                ps.setLong(1, seed.actorUserId());
                ps.setLong(2, seed.targetUserId());
                ps.executeUpdate();
            }
    
            return null;
        });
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
