package edu.usc.compass.milestones;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.milestones.MilestoneDtos.CreateMilestoneRequest;
import edu.usc.compass.milestones.MilestoneDtos.ReplaceMilestoneTasksRequest;
import edu.usc.compass.milestones.MilestoneDtos.UpdateMilestoneRequest;
import edu.usc.compass.milestones.dao.MilestoneDao;
import edu.usc.compass.milestones.model.MilestoneModels.DeadlineStatus;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTask;
import edu.usc.compass.milestones.model.MilestoneModels.LinkedTaskRow;
import edu.usc.compass.milestones.model.MilestoneModels.Milestone;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneView;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static edu.usc.compass.sprints.TestSupport.LEAD_ID;
import static edu.usc.compass.sprints.TestSupport.PROJECT_ID;
import static edu.usc.compass.sprints.TestSupport.transactionalDatabase;
import static edu.usc.compass.sprints.TestSupport.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for MilestoneService with the DAO and permission check mocked. Owner: Siya. */
class MilestoneServiceTest {

    private static final long MILESTONE_ID = 7L;
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 22);
    private static final LocalDate TARGET = TODAY.plusDays(30);

    private final AuthContext lead = user(LEAD_ID);

    private Connection conn;
    private MilestoneDao dao;
    private ProjectService projects;
    private MilestoneService service;

    @BeforeEach
    void setUp() throws Exception {
        conn = mock(Connection.class);
        dao = mock(MilestoneDao.class);
        projects = mock(ProjectService.class);
        Clock clock = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        service = new MilestoneService(transactionalDatabase(conn), dao, new MilestoneProgressCalculator(),
                projects, clock);
    }

    private static Milestone milestone(long id, long projectId, int version) {
        return new Milestone(id, projectId, "Beta", "Ship the beta", TARGET, Instant.EPOCH, version);
    }

    private void givenMilestone(Milestone milestone, List<LinkedTask> tasks) throws SQLException {
        when(dao.findById(any(), eq(milestone.milestoneId()))).thenReturn(Optional.of(milestone));
        when(dao.findForUpdate(any(), eq(milestone.milestoneId()))).thenReturn(Optional.of(milestone));
        when(dao.findLinkedTasks(any(), eq(milestone.milestoneId()))).thenReturn(tasks);
    }

    private void denyEveryone() throws SQLException {
        when(projects.requirePermission(any(), any(), anyLong(), any())).thenThrow(ApiException.forbidden());
    }

    // ---- listForProject ----------------------------------------------------

    @Test
    void listForProjectUsesTwoQueriesHoweverManyMilestonesThereAre() throws Exception {
        when(dao.findByProject(any(), eq(PROJECT_ID))).thenReturn(List.of(
                milestone(1L, PROJECT_ID, 1), milestone(2L, PROJECT_ID, 1), milestone(3L, PROJECT_ID, 1)));
        when(dao.findLinkedTaskRowsByProject(any(), eq(PROJECT_ID))).thenReturn(List.of(
                new LinkedTaskRow(1L, 10L, EffortLevel.MINOR, TaskStatus.DONE),
                new LinkedTaskRow(1L, 11L, EffortLevel.EXTREME, TaskStatus.IN_PROGRESS),
                new LinkedTaskRow(2L, 12L, EffortLevel.HIGH, TaskStatus.DONE)));

        List<MilestoneView> views = service.listForProject(conn, PROJECT_ID, TODAY);

        assertEquals(3, views.size());
        assertEquals(11.11, views.get(0).progress().progressPercent());
        assertEquals(List.of(10L, 11L), views.get(0).linkedTaskIds());
        assertEquals(100.0, views.get(1).progress().progressPercent());
        assertEquals(DeadlineStatus.COMPLETE, views.get(1).progress().deadlineStatus());
        assertNull(views.get(2).progress().progressPercent());
        assertTrue(views.get(2).linkedTaskIds().isEmpty());
        verify(dao, times(1)).findByProject(any(), eq(PROJECT_ID));
        verify(dao, times(1)).findLinkedTaskRowsByProject(any(), eq(PROJECT_ID));
        verify(dao, never()).findLinkedTasks(any(), anyLong());
    }

    @Test
    void listForProjectWrapsADatabaseError() throws Exception {
        when(dao.findLinkedTaskRowsByProject(any(), anyLong())).thenThrow(new SQLException("down"));

        assertThrows(IllegalStateException.class, () -> service.listForProject(conn, PROJECT_ID, TODAY));
    }

    @Test
    void listChecksTheViewPermission() throws Exception {
        service.list(lead, PROJECT_ID);

        verify(projects).requirePermission(any(), eq(lead), eq(PROJECT_ID), eq(Permission.VIEW_WORKSPACE));
    }

    @Test
    void listForANonMemberIsForbidden() throws Exception {
        denyEveryone();

        ApiException e = assertThrows(ApiException.class, () -> service.list(user(9L), PROJECT_ID));

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        verify(dao, never()).findByProject(any(), anyLong());
    }

    // ---- create ------------------------------------------------------------

    @Test
    void createTrimsTextDropsBlankDescriptionAndLinksEachTaskOnce() throws Exception {
        when(dao.findTaskIdsInProject(any(), eq(PROJECT_ID), eq(List.of(10L, 11L)))).thenReturn(List.of(10L, 11L));
        when(dao.insert(any(), eq(PROJECT_ID), eq("Beta"), any(), eq(TARGET))).thenReturn(MILESTONE_ID);
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 1), List.of());

        service.create(lead, PROJECT_ID, new CreateMilestoneRequest("  Beta  ", "   ", TARGET, List.of(10L, 11L, 10L)));

        verify(dao).insert(any(), eq(PROJECT_ID), eq("Beta"), isNull(), eq(TARGET));
        verify(dao).linkTasks(any(), eq(MILESTONE_ID), eq(List.of(10L, 11L)));
        verify(projects).requirePermission(any(), eq(lead), eq(PROJECT_ID), eq(Permission.MANAGE_MILESTONES));
    }

    @Test
    void createRejectsMissingNameAndTargetDate() throws Exception {
        ApiException e = assertThrows(ApiException.class,
                () -> service.create(lead, PROJECT_ID, new CreateMilestoneRequest("", null, null, List.of())));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertTrue(e.fields().containsKey("name"));
        assertTrue(e.fields().containsKey("targetDate"));
        verify(dao, never()).insert(any(), anyLong(), any(), any(), any());
    }

    @Test
    void createRejectsATaskFromAnotherProject() throws Exception {
        when(dao.findTaskIdsInProject(any(), eq(PROJECT_ID), any())).thenReturn(List.of(10L));

        ApiException e = assertThrows(ApiException.class,
                () -> service.create(lead, PROJECT_ID, new CreateMilestoneRequest("Beta", null, TARGET, List.of(10L, 99L))));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.code());
        assertTrue(e.fields().containsKey("taskIds"));
        verify(dao, never()).insert(any(), anyLong(), any(), any(), any());
        verify(dao, never()).linkTasks(any(), anyLong(), any());
    }

    @Test
    void createWithNoTasksSkipsTheProjectCheck() throws Exception {
        when(dao.insert(any(), eq(PROJECT_ID), any(), any(), any())).thenReturn(MILESTONE_ID);
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 1), List.of());

        MilestoneView view = service.create(lead, PROJECT_ID, new CreateMilestoneRequest("Beta", null, TARGET, null));

        assertNull(view.progress().progressPercent());
        verify(dao, never()).findTaskIdsInProject(any(), anyLong(), any());
    }

    @Test
    void createByANonLeadIsForbiddenAndWritesNothing() throws Exception {
        denyEveryone();

        ApiException e = assertThrows(ApiException.class,
                () -> service.create(user(3L), PROJECT_ID, new CreateMilestoneRequest("Beta", null, TARGET, List.of())));

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        verify(dao, never()).insert(any(), anyLong(), any(), any(), any());
    }

    // ---- get ---------------------------------------------------------------

    @Test
    void getComputesProgressFromTheLinkedTasks() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 1), List.of(
                new LinkedTask(EffortLevel.MINOR, TaskStatus.DONE), new LinkedTask(EffortLevel.EXTREME, TaskStatus.NOT_STARTED)));
        when(dao.findLinkedTaskIds(any(), eq(MILESTONE_ID))).thenReturn(List.of(10L, 11L));

        MilestoneView view = service.get(lead, MILESTONE_ID);

        assertEquals(11.11, view.progress().progressPercent());
        assertEquals(DeadlineStatus.ON_SCHEDULE, view.progress().deadlineStatus());
        assertEquals(List.of(10L, 11L), view.linkedTaskIds());
    }

    @Test
    void getOfAnUnknownMilestoneIsNotFound() throws Exception {
        when(dao.findById(any(), anyLong())).thenReturn(Optional.empty());

        ApiException e = assertThrows(ApiException.class, () -> service.get(lead, 404L));

        assertEquals(ErrorCode.NOT_FOUND, e.code());
    }

    // ---- update ------------------------------------------------------------

    @Test
    void updateKeepsFieldsThatWereNotSent() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());
        LocalDate newTarget = TARGET.plusDays(5);
        when(dao.update(any(), eq(MILESTONE_ID), any(), any(), any(), eq(2))).thenReturn(true);

        service.update(lead, MILESTONE_ID, new UpdateMilestoneRequest(null, null, newTarget, 2));

        verify(dao).update(any(), eq(MILESTONE_ID), eq("Beta"), eq("Ship the beta"), eq(newTarget), eq(2));
    }

    @Test
    void updateWithAStaleVersionReturnsTheLatestView() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 3), List.of());
        when(dao.update(any(), eq(MILESTONE_ID), any(), any(), any(), eq(2))).thenReturn(false);

        ApiException e = assertThrows(ApiException.class,
                () -> service.update(lead, MILESTONE_ID, new UpdateMilestoneRequest("Renamed", null, null, 2)));

        assertEquals(ErrorCode.VERSION_CONFLICT, e.code());
        MilestoneView current = (MilestoneView) e.current();
        assertEquals(3, current.milestone().version());
    }

    @Test
    void updateRejectsATooLongNameBeforeWriting() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());

        ApiException e = assertThrows(ApiException.class,
                () -> service.update(lead, MILESTONE_ID, new UpdateMilestoneRequest("x".repeat(101), null, null, 2)));

        assertTrue(e.fields().containsKey("name"));
        verify(dao, never()).update(any(), anyLong(), any(), any(), any(), anyInt());
    }

    // ---- replaceTasks ------------------------------------------------------

    @Test
    void replaceTasksSwapsTheLinksAndKeepsEachTaskOnce() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());
        when(dao.findTaskIdsInProject(any(), eq(PROJECT_ID), eq(List.of(10L, 12L)))).thenReturn(List.of(10L, 12L));

        service.replaceTasks(lead, MILESTONE_ID, new ReplaceMilestoneTasksRequest(List.of(10L, 12L, 12L), 2));

        verify(dao).replaceLinkedTasks(any(), eq(MILESTONE_ID), eq(List.of(10L, 12L)));
    }

    @Test
    void replaceTasksWithAnEmptyListUnlinksEverything() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());

        service.replaceTasks(lead, MILESTONE_ID, new ReplaceMilestoneTasksRequest(List.of(), 2));

        verify(dao).replaceLinkedTasks(any(), eq(MILESTONE_ID), eq(List.of()));
    }

    @Test
    void replaceTasksRejectsAMissingListAStaleVersionAndAForeignTask() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());
        when(dao.findTaskIdsInProject(any(), eq(PROJECT_ID), any())).thenReturn(List.of());

        ApiException missing = assertThrows(ApiException.class,
                () -> service.replaceTasks(lead, MILESTONE_ID, new ReplaceMilestoneTasksRequest(null, 2)));
        ApiException stale = assertThrows(ApiException.class,
                () -> service.replaceTasks(lead, MILESTONE_ID, new ReplaceMilestoneTasksRequest(List.of(10L), 1)));
        ApiException foreign = assertThrows(ApiException.class,
                () -> service.replaceTasks(lead, MILESTONE_ID, new ReplaceMilestoneTasksRequest(List.of(10L), 2)));

        assertEquals(ErrorCode.VALIDATION_FAILED, missing.code());
        assertEquals(ErrorCode.VERSION_CONFLICT, stale.code());
        assertEquals(ErrorCode.VALIDATION_FAILED, foreign.code());
        assertTrue(stale.current() instanceof MilestoneView);
        verify(dao, never()).replaceLinkedTasks(any(), anyLong(), any());
    }

    // ---- delete ------------------------------------------------------------

    @Test
    void deleteRemovesOnlyTheMilestone() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());

        service.delete(lead, MILESTONE_ID);

        verify(dao).delete(any(), eq(MILESTONE_ID));
        verify(dao, never()).replaceLinkedTasks(any(), anyLong(), any());
    }

    @Test
    void deleteByANonLeadIsForbidden() throws Exception {
        givenMilestone(milestone(MILESTONE_ID, PROJECT_ID, 2), List.of());
        denyEveryone();

        ApiException e = assertThrows(ApiException.class, () -> service.delete(user(3L), MILESTONE_ID));

        assertEquals(ErrorCode.FORBIDDEN, e.code());
        verify(dao, never()).delete(any(), anyLong());
    }
}
