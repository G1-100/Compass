package edu.usc.compass.integration;

import edu.usc.compass.auth.AuthDtos.LoginRequest;
import edu.usc.compass.auth.AuthDtos.LoginResult;
import edu.usc.compass.auth.AuthDtos.PasswordResetRequest;
import edu.usc.compass.auth.AuthDtos.ResendCodeRequest;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.web.RequestContext;
import edu.usc.compass.milestones.model.MilestoneModels.DeadlineStatus;
import edu.usc.compass.milestones.model.MilestoneModels.MilestoneView;
import edu.usc.compass.notifications.EmailSenderJob;
import edu.usc.compass.notifications.NotificationDtos.NotificationFilter;
import edu.usc.compass.sprints.SprintDtos.CompleteSprintRequest;
import edu.usc.compass.sprints.model.SprintModels.SprintCompletionResult;
import edu.usc.compass.tasks.TaskDtos.AddCommentRequest;
import edu.usc.compass.tasks.TaskDtos.CreateTaskRequest;
import edu.usc.compass.tasks.TaskDtos.TaskFilter;
import edu.usc.compass.tasks.TaskDtos.UpdateStatusRequest;
import edu.usc.compass.tasks.TaskDtos.UpdateTaskRequest;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.ActivityEntry;
import edu.usc.compass.tasks.model.TaskModels.Comment;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.tasks.model.TaskModels.TaskStatus;
import edu.usc.compass.teams.TeamDtos.InviteRequest;
import edu.usc.compass.teams.model.TeamModels.Invitation;
import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamModels.MembershipAction;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.RiskDetectionJob;
import edu.usc.compass.workload.model.WorkloadModels.MemberWorkload;
import edu.usc.compass.workload.model.WorkloadModels.WorkloadResult;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Testing Plan stress cases, run against a real Postgres through the real services. Sizes are scaled so CI
 * finishes in minutes; set COMPASS_STRESS_SCALE (e.g. 10) to run closer to the plan's full numbers. Each test
 * checks the plan's correctness conditions exactly and prints the measured timings as "[stress] ..." lines,
 * which is what the plan asks to be recorded. (Stress 7, 10 and 16 live with their features.)
 */
class StressPostgresTest extends PostgresFixture {

    private static final String PASSWORD = "Compass-Stress-1";

    // ---- Stress 1: same-task version conflict ---------------------------------------------------------------

    @Test
    void stress1_onlyOneOfFiftySimultaneousStatusChangesWins() throws Exception {
        Task before = tasks.get(ALEX, 2);
        TaskStatus[] targets = {TaskStatus.NOT_STARTED, TaskStatus.BLOCKED, TaskStatus.DONE};
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            AuthContext who = i % 2 == 0 ? ALEX : LEAD;
            TaskStatus status = targets[i % 3];
            calls.add(() -> tasks.updateStatus(who, 2, new UpdateStatusRequest(status, before.version())));
        }
        List<Object> outcomes = race(calls);

        List<Task> winners = outcomes.stream().filter(Task.class::isInstance).map(Task.class::cast).toList();
        assertEquals(1, winners.size());
        assertEquals(49, countOf(outcomes, ErrorCode.VERSION_CONFLICT));
        Task after = tasks.get(LEAD, 2);
        assertEquals(before.version() + 1, after.version());
        assertEquals(winners.get(0).status(), after.status());
        assertEquals(1, count("SELECT COUNT(*) FROM task_activity WHERE task_id = 2 AND activity_type = 'STATUS_CHANGED'"));
    }

    // ---- Stress 2: mixed-workload ramp ----------------------------------------------------------------------

    @Test
    void stress2_mixedWorkloadRampLosesNoUpdates() throws Exception {
        int[] steps = {scaled(10), scaled(25), scaled(50)};
        int maxUsers = steps[steps.length - 1];
        List<Long> users = addTeamMembers(maxUsers);
        Map<Long, Long> taskOf = new HashMap<>();
        for (long userId : users) {
            Task t = tasks.create(LEAD, 1, new CreateTaskRequest("Load task " + userId, null, null, EffortLevel.MINOR, 1L));
            execute("INSERT INTO task_assignees (task_id, user_id) VALUES (" + t.taskId() + ", " + userId + ")");
            taskOf.put(userId, t.taskId());
        }
        Map<Long, TaskStatus> lastSet = new ConcurrentHashMap<>();
        Map<Long, AtomicInteger> commentsPosted = new ConcurrentHashMap<>();
        TaskStatus[] cycle = {TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED, TaskStatus.DONE};

        for (int step : steps) {
            List<Long> latencies = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger requests = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            List<Callable<Object>> virtualUsers = new ArrayList<>();
            for (long userId : users.subList(0, step)) {
                AuthContext me = member(userId);
                long taskId = taskOf.get(userId);
                virtualUsers.add(() -> {
                    for (int round = 0; round < 3; round++) {
                        int i = round;
                        TaskStatus next = cycle[(i + (int) userId) % cycle.length];
                        timed(latencies, requests, errors, () -> dashboard.getDashboard(me, 1));
                        timed(latencies, requests, errors, () -> {
                            Task current = tasks.get(me, taskId);
                            if (current.status() != next) {
                                tasks.updateStatus(me, taskId, new UpdateStatusRequest(next, current.version()));
                            }
                            lastSet.put(taskId, next);
                            return null;
                        });
                        timed(latencies, requests, errors, () -> {
                            comments.add(me, taskId, new AddCommentRequest("Progress " + i));
                            commentsPosted.computeIfAbsent(taskId, k -> new AtomicInteger()).incrementAndGet();
                            return null;
                        });
                        timed(latencies, requests, errors, () -> tasks.list(me, 1,
                                new TaskFilter(null, null, null, false, false, "Load", null, false), PageRequest.first()));
                    }
                    return "done";
                });
            }
            race(virtualUsers);
            List<Long> sorted = new ArrayList<>(latencies);
            Collections.sort(sorted);
            long p95 = sorted.get((int) Math.floor(sorted.size() * 0.95) - 1);
            long max = sorted.get(sorted.size() - 1);
            record("Stress 2 at " + step + " users", requests.get() + " requests, p95 " + p95 + " ms, max " + max
                    + " ms, errors " + errors.get());
            assertTrue(errors.get() * 100 < requests.get(), "error rate stays under 1%");
            assertTrue(max < CLIENT_TIMEOUT.toMillis(), "no request reached the 15-second timeout");
        }

        for (var e : lastSet.entrySet()) {
            assertEquals(e.getValue().name(), strings("SELECT status FROM tasks WHERE task_id = " + e.getKey()).get(0),
                    "no saved status update was lost");
        }
        for (var e : commentsPosted.entrySet()) {
            assertEquals(e.getValue().get(), count("SELECT COUNT(*) FROM task_comments WHERE task_id = " + e.getKey()),
                    "no comment was lost");
        }
    }

    private static void timed(List<Long> latencies, AtomicInteger requests, AtomicInteger errors, Callable<?> call) {
        long start = System.nanoTime();
        requests.incrementAndGet();
        try {
            call.call();
        } catch (Exception e) {
            errors.incrementAndGet();
        } finally {
            latencies.add((System.nanoTime() - start) / 1_000_000);
        }
    }

    // ---- Stress 3: comment and mention flood ----------------------------------------------------------------

    @Test
    void stress3_thousandCommentsAllSavedAndEachMentionNotifiedOnce() throws Exception {
        int authors = 50;
        int perAuthor = scaled(20);
        List<Long> users = addTeamMembers(authors);
        List<Callable<Object>> calls = new ArrayList<>();
        for (long userId : users) {
            AuthContext me = member(userId);
            calls.add(() -> {
                for (int j = 0; j < perAuthor; j++) {
                    String text = "Comment " + j + " from " + userId + (j % 5 == 0 ? " cc @JordanLee" : "");
                    comments.add(me, 2, new AddCommentRequest(text));
                }
                return "done";
            });
        }
        long start = System.nanoTime();
        assertTrue(race(calls).stream().allMatch("done"::equals));
        record("Stress 3 duration", (System.nanoTime() - start) / 1_000_000 + " ms for " + authors * perAuthor + " comments");

        assertEquals((long) authors * perAuthor, count("SELECT COUNT(*) FROM task_comments WHERE task_id = 2"));
        assertEquals((long) authors * perAuthor, count("SELECT COUNT(DISTINCT comment_text) FROM task_comments WHERE task_id = 2"),
                "none missing or duplicated");
        long mentions = (long) authors * ((perAuthor + 4) / 5);
        assertEquals(mentions, count("SELECT COUNT(*) FROM notifications WHERE notif_type = 'MENTION' AND user_id = 4"),
                "exactly one MENTION per @mention");
        assertEquals(0, count("SELECT COUNT(*) FROM notifications WHERE notif_type = 'MENTION' AND user_id <> 4"));
    }

    // ---- Stress 4: login lockout brute force ----------------------------------------------------------------

    @Test
    void stress4_lockoutHoldsUnderBruteForceIncludingParallelAttemptsOnOneAccount() throws Exception {
        String hash = hasher.hash(PASSWORD);
        execute("""
                INSERT INTO users (email, password_hash, display_name, activated)
                SELECT 'acct' || g || '@usc.edu', '%s', 'Account ' || g, TRUE FROM generate_series(0, 20) g;
                """.formatted(hash));
        AtomicInteger attempts = new AtomicInteger();

        // 25 wrong passwords on one account at the same moment: at most 5 are processed.
        List<Callable<Object>> parallel = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            parallel.add(() -> {
                attempts.incrementAndGet();
                return auth.login(new LoginRequest("acct0@usc.edu", "wrong"));
            });
        }
        List<Object> outcomes = race(parallel);
        assertEquals(5, countOf(outcomes, ErrorCode.UNAUTHENTICATED), "exactly five checked before the lock: " + outcomes);
        assertEquals(20, countOf(outcomes, ErrorCode.LOCKED_OUT));

        // Accounts 1-19 and one unregistered email, each action in sequence, accounts in parallel.
        List<String> emails = new ArrayList<>();
        for (int i = 1; i < 20; i++) {
            emails.add("acct" + i + "@usc.edu");
        }
        emails.add("nobody@usc.edu");
        List<Callable<Object>> accounts = new ArrayList<>();
        for (String email : emails) {
            accounts.add(() -> {
                List<String> seen = new ArrayList<>();
                for (int i = 0; i < 9; i++) {
                    attempts.incrementAndGet();
                    String password = i == 8 ? PASSWORD : "wrong";
                    seen.add("login " + outcome(() -> auth.login(new LoginRequest(email, password))));
                }
                for (int i = 0; i < 8; i++) {
                    attempts.incrementAndGet();
                    seen.add("resend " + outcome(() -> auth.resendCode(new ResendCodeRequest(email))));
                }
                for (int i = 0; i < 8; i++) {
                    attempts.incrementAndGet();
                    seen.add("reset " + outcome(() -> auth.requestPasswordReset(new PasswordResetRequest(email))));
                }
                return seen;
            });
        }
        List<Object> perAccount = race(accounts, 8);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            expected.add(i < 5 ? "login UNAUTHENTICATED Incorrect email or password."
                    : "login LOCKED_OUT Too many login attempts. Try again in 30 minutes. retry-after");
        }
        for (int i = 0; i < 8; i++) {
            expected.add(i < 5 ? "resend ok" : "resend LOCKED_OUT Too many code requests. Try again in 30 minutes. retry-after");
        }
        for (int i = 0; i < 8; i++) {
            expected.add(i < 5 ? "reset ok" : "reset LOCKED_OUT Too many password reset requests. Try again in 30 minutes. retry-after");
        }
        for (Object seen : perAccount) {
            assertEquals(expected, seen, "6th attempt is locked even with the right password; unknown email looks the same");
        }
        record("Stress 4 attempts", attempts.get());

        // An account nobody attacked still signs in.
        assertInstanceOf(LoginResult.class, auth.login(new LoginRequest("acct20@usc.edu", PASSWORD)));
        assertEquals(0, count("SELECT COUNT(*) FROM login_lockouts WHERE email = 'acct20@usc.edu'"));
    }

    private static String outcome(ThrowingRunnable call) {
        try {
            call.run();
            return "ok";
        } catch (ApiException e) {
            return e.code() + " " + e.getMessage() + (e.retryAfterSeconds() != null && e.retryAfterSeconds() > 0 ? " retry-after" : "");
        } catch (Exception e) {
            return e.toString();
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // ---- Stress 5: notification fan-out burst ---------------------------------------------------------------

    @Test
    void stress5_dueDateFanOutCreatesExactlyOneNotificationPerAssigneePerChange() throws Exception {
        int taskCount = scaled(100);
        int assigneesPerTask = 50;
        List<Long> members = addTeamMembers(assigneesPerTask);
        execute("""
                INSERT INTO tasks (project_id, title, effort, created_by, due_date)
                SELECT 1, 'Fan-out ' || g, 'MINOR', 2, CURRENT_DATE + 20 FROM generate_series(1, %d) g;
                INSERT INTO task_assignees (task_id, user_id)
                SELECT t.task_id, u.user_id FROM tasks t CROSS JOIN users u
                WHERE t.title LIKE 'Fan-out %%' AND u.email LIKE 'member%%@usc.edu';
                """.formatted(taskCount));
        List<Long> ids = strings("SELECT task_id FROM tasks WHERE title LIKE 'Fan-out %' ORDER BY task_id")
                .stream().map(Long::valueOf).toList();

        AtomicBoolean done = new AtomicBoolean();
        AtomicLong slowestRead = new AtomicLong();
        ExecutorService readers = Executors.newFixedThreadPool(4);
        List<Future<?>> readerFutures = new ArrayList<>();
        for (int r = 0; r < 4; r++) {
            AuthContext reader = member(members.get(r));
            readerFutures.add(readers.submit(() -> {
                while (!done.get()) {
                    long start = System.nanoTime();
                    notifications.list(reader, new NotificationFilter(false, null, null), PageRequest.first());
                    notifications.unreadCount(reader);
                    slowestRead.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                }
                return null;
            }));
        }

        List<Long> patchTimes = Collections.synchronizedList(new ArrayList<>());
        List<Callable<Object>> edits = new ArrayList<>();
        for (long id : ids) {
            edits.add(() -> {
                long start = System.nanoTime();
                tasks.update(LEAD, id, new UpdateTaskRequest(null, null, LocalDate.now(clock).plusDays(25), null,
                        null, null, null, 1));
                patchTimes.add((System.nanoTime() - start) / 1_000_000);
                return "ok";
            });
        }
        long start = System.nanoTime();
        assertTrue(race(edits, 4).stream().allMatch("ok"::equals));
        long total = (System.nanoTime() - start) / 1_000_000;
        done.set(true);
        for (Future<?> f : readerFutures) {
            f.get(1, TimeUnit.MINUTES);
        }
        readers.shutdown();

        long expected = (long) taskCount * assigneesPerTask;
        record("Stress 5", expected + " notifications in " + total + " ms; slowest PATCH "
                + Collections.max(patchTimes) + " ms; slowest inbox read " + slowestRead.get() + " ms");
        assertEquals(expected, count("SELECT COUNT(*) FROM notifications WHERE notif_type = 'TASK_UPDATED'"));
        assertEquals(expected, count("SELECT COUNT(DISTINCT (user_id, task_id)) FROM notifications WHERE notif_type = 'TASK_UPDATED'"),
                "exactly one per assignee per change");
        assertTrue(Collections.max(patchTimes) < CLIENT_TIMEOUT.toMillis(), "PATCH never waits on email delivery");
        assertTrue(slowestRead.get() < CLIENT_TIMEOUT.toMillis(), "the inbox stays responsive");
    }

    // ---- Stress 6: email outage and retry -------------------------------------------------------------------

    @Test
    void stress6_emailsRetryThreeTimesDuringAnOutageAndSendOnceAfterRecovery() throws Exception {
        int emails = scaled(500);
        Map<String, AtomicInteger> tries = new ConcurrentHashMap<>();
        AtomicBoolean providerDown = new AtomicBoolean(true);
        EmailSenderJob job = new EmailSenderJob(db, emailQueueDao, (to, subject, body) -> {
            tries.computeIfAbsent(to, k -> new AtomicInteger()).incrementAndGet();
            if (providerDown.get()) {
                throw new IllegalStateException("provider unavailable");
            }
        }, clock);

        queueEmails("down", emails);
        long apiStart = System.nanoTime();
        drain(job);
        notifications.unreadCount(ALEX);
        record("Stress 6 outage drain", (System.nanoTime() - apiStart) / 1_000_000 + " ms for " + emails + " emails");
        assertEquals(emails, count("SELECT COUNT(*) FROM email_queue WHERE status = 'FAILED' AND attempts = 3"),
                "each failed email is tried MAX_EMAIL_ATTEMPTS times, then marked failed");
        assertTrue(tries.values().stream().allMatch(n -> n.get() == 3));

        providerDown.set(false);
        tries.clear();
        queueEmails("up", emails);
        List<Callable<Object>> overlapping = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            overlapping.add(() -> {
                // The clock stays put here: moving it mid-send would expire another run's claim lease.
                while (dueEmails() > 0) {
                    job.run();
                }
                return "ok";
            });
        }
        race(overlapping);
        drain(job);
        assertEquals(emails, count("SELECT COUNT(*) FROM email_queue WHERE status = 'SENT'"), "the queue drains");
        assertEquals(emails, tries.size());
        assertTrue(tries.values().stream().allMatch(n -> n.get() == 1), "no email is sent twice after recovery");
        assertEquals(0, count("SELECT COUNT(*) FROM email_queue WHERE status IN ('PENDING', 'SENDING')"));
    }

    private void queueEmails(String prefix, int n) {
        execute("""
                INSERT INTO email_queue (to_email, subject, body_text, next_attempt_at)
                SELECT '%s' || g || '@usc.edu', 'Subject', 'Body', now() - INTERVAL '1 minute' FROM generate_series(1, %d) g;
                """.formatted(prefix, n));
    }

    /** Runs the sender until nothing is due, moving the clock past each retry delay between rounds. */
    private void drain(EmailSenderJob job) {
        for (int round = 0; round < 20; round++) {
            while (dueEmails() > 0) {
                job.run();
            }
            if (count("SELECT COUNT(*) FROM email_queue WHERE status IN ('PENDING', 'SENDING')") == 0) {
                return;
            }
            clock.advance(Duration.ofDays(1));
        }
    }

    private long dueEmails() {
        return db.withConnection(c -> {
            try (var ps = c.prepareStatement("SELECT COUNT(*) FROM email_queue WHERE status IN ('PENDING', 'SENDING') AND next_attempt_at <= ?")) {
                ps.setObject(1, java.time.OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC));
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getLong(1);
                }
            }
        });
    }

    // ---- Stress 8: large inbox ------------------------------------------------------------------------------

    @Test
    void stress8_largeInboxStaysFastAccurateAndPrivate() throws Exception {
        int size = scaled(50_000);
        execute("""
                INSERT INTO notifications (user_id, notif_type, project_id, message, is_read, created_at)
                SELECT 3, 'CUSTOM', CASE WHEN g %% 3 = 0 THEN NULL ELSE 1 END, 'Message ' || g, g %% 2 = 0,
                       now() - g * INTERVAL '1 second'
                FROM generate_series(1, %d) g;
                INSERT INTO notifications (user_id, notif_type, message) VALUES (4, 'CUSTOM', 'Jordan''s');
                ANALYZE notifications;
                """.formatted(size));
        List<Long> alexIds = strings("SELECT notif_id FROM notifications WHERE user_id = 3 AND NOT is_read ORDER BY notif_id LIMIT 200")
                .stream().map(Long::valueOf).toList();
        long jordansId = Long.parseLong(strings("SELECT notif_id FROM notifications WHERE user_id = 4").get(0));

        AtomicLong slowest = new AtomicLong();
        AtomicInteger marked = new AtomicInteger();
        List<Callable<Object>> users = new ArrayList<>();
        for (int u = 0; u < 20; u++) {
            int worker = u;
            users.add(() -> {
                for (int i = 0; i < 10; i++) {
                    long start = System.nanoTime();
                    notifications.list(ALEX, new NotificationFilter(i % 2 == 0 ? Boolean.FALSE : null, i % 3 == 0 ? 1L : null, null),
                            new PageRequest(1 + (worker * 7 + i) % 40, 25));
                    notifications.unreadCount(ALEX);
                    notifications.markRead(ALEX, alexIds.get(worker * 10 + i), true);
                    marked.incrementAndGet();
                    slowest.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                }
                return "ok";
            });
        }
        assertTrue(race(users).stream().allMatch("ok"::equals));
        record("Stress 8 slowest list+count+mark", slowest.get() + " ms with " + size + " notifications");
        assertTrue(slowest.get() < 2_000, "paged responses return in under 2 seconds");

        assertEquals(count("SELECT COUNT(*) FROM notifications WHERE user_id = 3 AND NOT is_read"), notifications.unreadCount(ALEX),
                "the unread count is accurate");
        assertEquals(size / 2 + size % 2 - marked.get(), notifications.unreadCount(ALEX));
        assertCode(ErrorCode.NOT_FOUND, () -> notifications.markRead(ALEX, jordansId, true));
        assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE user_id = 4 AND NOT is_read"),
                "users can only change their own notifications");
    }

    // ---- Stress 9: last-lead and invitation races -----------------------------------------------------------

    @Test
    void stress9_teamKeepsALeadAndAnInvitationCreatesOneMembershipUnderRaces() throws Exception {
        execute("""
                INSERT INTO users (email, display_name, activated) VALUES ('lead2@usc.edu', 'Second Lead', TRUE);
                INSERT INTO team_memberships (team_id, user_id, role) VALUES (1, 5, 'LEAD');
                """);
        AuthContext secondLead = user(5, "Second Lead", Map.of(1L, TeamRole.LEAD));

        // Two leads demote each other at the same moment.
        List<Object> demotions = race(List.of(
                () -> demote(LEAD, 5), () -> demote(secondLead, 2)));
        assertEquals(1, countOf(demotions, "ok"), demotions.toString());
        // The loser is rejected: either it is no longer a lead (FORBIDDEN) or it would remove the last lead.
        assertEquals(1, countOf(demotions, ErrorCode.FORBIDDEN) + countOf(demotions, ErrorCode.INVALID_STATE),
                demotions.toString());
        assertEquals(1, count("SELECT COUNT(*) FROM team_memberships WHERE team_id = 1 AND role = 'LEAD'"),
                "the team keeps exactly one lead");

        // Both leads leave at the same moment.
        execute("UPDATE team_memberships SET role = 'LEAD' WHERE team_id = 1 AND user_id IN (2, 5)");
        List<Object> leaving = race(List.of(() -> leave(LEAD), () -> leave(secondLead)));
        assertEquals(1, countOf(leaving, "ok"), leaving.toString());
        assertEquals(1, countOf(leaving, ErrorCode.INVALID_STATE));
        assertEquals(1, count("SELECT COUNT(*) FROM team_memberships WHERE team_id = 1 AND role = 'LEAD'"));
        AuthContext remainingLead = Long.parseLong(strings(
                "SELECT user_id FROM team_memberships WHERE team_id = 1 AND role = 'LEAD'").get(0)) == 2 ? LEAD : secondLead;

        // A double-clicked invite creates one invitation.
        List<Object> invites = race(List.of(
                () -> invitations.invite(remainingLead, 1, new InviteRequest("invitee@usc.edu", TeamRole.MEMBER)),
                () -> invitations.invite(remainingLead, 1, new InviteRequest("invitee@usc.edu", TeamRole.MEMBER))));
        assertEquals(1, invites.stream().filter(Invitation.class::isInstance).count(), invites.toString());
        assertEquals(1, count("SELECT COUNT(*) FROM team_invitations WHERE lower(invitee_email) = 'invitee@usc.edu'"));
        long invitationId = invites.stream().filter(Invitation.class::isInstance).map(Invitation.class::cast)
                .findFirst().orElseThrow().invitationId();

        // 20 simultaneous accepts create one membership.
        execute("INSERT INTO users (email, display_name, activated) VALUES ('invitee@usc.edu', 'Invitee', TRUE)");
        long inviteeId = count("SELECT user_id FROM users WHERE email = 'invitee@usc.edu'");
        AuthContext invitee = new AuthContext(inviteeId, "invitee@usc.edu", "Invitee", SystemRole.USER, Map.of());
        List<Callable<Object>> accepts = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            accepts.add(() -> invitations.accept(invitee, 1, invitationId));
        }
        List<Object> accepted = race(accepts);
        assertEquals(1, accepted.stream().filter(Membership.class::isInstance).count(), accepted.toString());
        assertEquals(19, accepted.stream().filter(ErrorCode.class::isInstance).count());
        assertEquals(1, count("SELECT COUNT(*) FROM team_memberships WHERE user_id = " + inviteeId));
        assertEquals("ACCEPTED", strings("SELECT status FROM team_invitations WHERE invitation_id = " + invitationId).get(0));
    }

    private Object demote(AuthContext actor, long target) {
        int version = (int) count("SELECT version FROM team_memberships WHERE team_id = 1 AND user_id = " + target);
        memberships.updateTeamMembership(actor, 1, target, MembershipAction.CHANGE_ROLE, TeamRole.MEMBER, version);
        return "ok";
    }

    private Object leave(AuthContext actor) {
        int version = (int) count("SELECT version FROM team_memberships WHERE team_id = 1 AND user_id = " + actor.userId());
        memberships.updateTeamMembership(actor, 1, actor.userId(), MembershipAction.LEAVE, null, version);
        return "ok";
    }

    // ---- Stress 11: oversized sprint completion -------------------------------------------------------------

    @Test
    void stress11_largeSprintCompletesInOneTransactionKeepingAssigneesAndComments() throws Exception {
        int size = scaled(5_000);
        execute("""
                INSERT INTO tasks (project_id, sprint_id, title, effort, created_by)
                SELECT 1, 1, 'Bulk ' || g, 'MINOR', 2 FROM generate_series(1, %d) g;
                INSERT INTO task_assignees (task_id, user_id) SELECT task_id, 3 FROM tasks WHERE title LIKE 'Bulk %%';
                INSERT INTO task_comments (task_id, author_id, comment_text) SELECT task_id, 3, 'note' FROM tasks WHERE title LIKE 'Bulk %%';
                INSERT INTO projects (team_id, name, created_by) VALUES (1, 'Other project', 2);
                """.formatted(size));
        long assigneesBefore = count("SELECT COUNT(*) FROM task_assignees");
        long commentsBefore = count("SELECT COUNT(*) FROM task_comments");
        int version = (int) count("SELECT version FROM sprints WHERE sprint_id = 1");

        AtomicBoolean done = new AtomicBoolean();
        AtomicLong slowestOther = new AtomicLong();
        ExecutorService other = Executors.newSingleThreadExecutor();
        Future<?> otherRequests = other.submit(() -> {
            while (!done.get()) {
                long start = System.nanoTime();
                dashboard.getDashboard(LEAD, 2);
                slowestOther.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
            }
            return null;
        });

        long start = System.nanoTime();
        SprintCompletionResult result = sprints.completeSprint(LEAD, 1, new CompleteSprintRequest(2L, version));
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        done.set(true);
        otherRequests.get(1, TimeUnit.MINUTES);
        other.shutdown();
        record("Stress 11", size + " tasks moved in " + elapsed + " ms; slowest other-project request " + slowestOther.get() + " ms");

        assertEquals(size + 2, result.movedTaskIds().size());
        assertEquals(size + 2, new HashSet<>(result.movedTaskIds()).size(), "each task moves exactly once");
        assertEquals(size + 2, count("SELECT COUNT(*) FROM tasks WHERE sprint_id = 2"));
        assertEquals(1, count("SELECT COUNT(*) FROM tasks WHERE sprint_id = 1"), "only the Done task stays");
        assertEquals(assigneesBefore, count("SELECT COUNT(*) FROM task_assignees"));
        assertEquals(commentsBefore, count("SELECT COUNT(*) FROM task_comments"));
        assertEquals("COMPLETED", strings("SELECT status FROM sprints WHERE sprint_id = 1").get(0));
        assertTrue(elapsed < CLIENT_TIMEOUT.toMillis(), "completes within the 15-second timeout at this size");
        assertTrue(slowestOther.get() < CLIENT_TIMEOUT.toMillis(), "other projects keep responding");
    }

    // ---- Stress 12: competing sprint completions ------------------------------------------------------------

    @Test
    void stress12_onlyOneCompletionWinsAndConcurrentStatusChangesAreSavedOrRejected() throws Exception {
        int size = scaled(200);
        execute("""
                INSERT INTO tasks (project_id, sprint_id, title, effort, created_by)
                SELECT 1, 1, 'Race ' || g, 'MINOR', 2 FROM generate_series(1, %d) g;
                INSERT INTO task_assignees (task_id, user_id) SELECT task_id, 3 FROM tasks WHERE title LIKE 'Race %%';
                """.formatted(size));
        long totalTasks = count("SELECT COUNT(*) FROM tasks");
        int version = (int) count("SELECT version FROM sprints WHERE sprint_id = 1");
        List<Long> raceTasks = strings("SELECT task_id FROM tasks WHERE title LIKE 'Race %' ORDER BY task_id LIMIT 50")
                .stream().map(Long::valueOf).toList();

        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Long target = i % 2 == 0 ? 2L : null;
            calls.add(() -> sprints.completeSprint(LEAD, 1, new CompleteSprintRequest(target, version)));
        }
        for (int i = 0; i < raceTasks.size(); i++) {
            long taskId = raceTasks.get(i);
            TaskStatus status = i % 2 == 0 ? TaskStatus.DONE : TaskStatus.BLOCKED;
            calls.add(() -> tasks.updateStatus(ALEX, taskId, new UpdateStatusRequest(status, 1)));
        }
        List<Object> outcomes = race(calls);

        List<Object> completions = outcomes.subList(0, 20);
        List<SprintCompletionResult> winners = completions.stream().filter(SprintCompletionResult.class::isInstance)
                .map(SprintCompletionResult.class::cast).toList();
        assertEquals(1, winners.size(), completions.toString());
        assertTrue(completions.stream().filter(o -> !(o instanceof SprintCompletionResult))
                .allMatch(o -> o == ErrorCode.VERSION_CONFLICT || o == ErrorCode.INVALID_STATE), completions.toString());
        for (Object o : outcomes.subList(20, outcomes.size())) {
            assertTrue(o instanceof Task || o == ErrorCode.VERSION_CONFLICT, "status change saved or 409: " + o);
        }

        Long destination = winners.get(0).targetSprintId();
        String where = destination == null ? "sprint_id IS NULL" : "sprint_id = " + destination;
        assertEquals(0, count("SELECT COUNT(*) FROM tasks WHERE sprint_id = 1 AND status <> 'DONE'"), "nothing unfinished left behind");
        assertEquals(0, count("SELECT COUNT(*) FROM tasks WHERE title LIKE 'Race %' AND status <> 'DONE' AND NOT (" + where + ")"),
                "no tasks split between destinations");
        assertEquals(totalTasks, count("SELECT COUNT(*) FROM tasks"));
        for (int i = 0; i < raceTasks.size(); i++) {
            Object o = outcomes.get(20 + i);
            if (o instanceof Task saved) {
                assertEquals(saved.status().name(), strings("SELECT status FROM tasks WHERE task_id = " + raceTasks.get(i)).get(0),
                        "a saved status change is not overwritten");
            }
        }
    }

    // ---- Stress 13: workload calculation at team scale ------------------------------------------------------

    @Test
    void stress13_workloadTotalsMatchAnIndependentCalculationAfterConcurrentUpdates() throws Exception {
        int memberCount = scaled(100);
        int taskCount = scaled(5_000);
        List<Long> members = addTeamMembers(memberCount);
        long firstMember = members.get(0);
        execute("""
                INSERT INTO member_availability (project_id, user_id, hours_per_week)
                SELECT 1, user_id, 5 + user_id %% 20 FROM users WHERE email LIKE 'member%%@usc.edu';
                INSERT INTO tasks (project_id, title, effort, created_by)
                SELECT 1, 'Scale ' || g, (ARRAY['MINOR','MODERATE','HIGH','EXTREME'])[1 + g %% 4], 2 FROM generate_series(1, %d) g;
                -- 70%% single owner; 30%% shared by 2-4 members, half split equally and half 70/30, 40/30/30 or 25x4.
                INSERT INTO task_assignees (task_id, user_id, allocation_percent)
                SELECT t.task_id, %d + ((t.task_id + k * 37) %% %d),
                       CASE WHEN t.task_id %% 10 < 7 OR t.task_id %% 2 = 0 THEN NULL
                            WHEN 2 + t.task_id %% 3 = 2 THEN (ARRAY[70, 30])[k + 1]
                            WHEN 2 + t.task_id %% 3 = 3 THEN (ARRAY[40, 30, 30])[k + 1]
                            ELSE 25 END
                FROM tasks t
                CROSS JOIN LATERAL generate_series(0, CASE WHEN t.task_id %% 10 < 7 THEN 0 ELSE 1 + t.task_id %% 3 END) k
                WHERE t.title LIKE 'Scale %%';
                """.formatted(taskCount, firstMember, memberCount));
        List<Long> scaleTasks = strings("SELECT task_id FROM tasks WHERE title LIKE 'Scale %' ORDER BY task_id")
                .stream().map(Long::valueOf).toList();

        AtomicBoolean updating = new AtomicBoolean(true);
        AtomicLong slowestCalc = new AtomicLong();
        ExecutorService calculators = Executors.newFixedThreadPool(3);
        List<Future<?>> calcs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            calcs.add(calculators.submit(() -> {
                while (updating.get()) {
                    long start = System.nanoTime();
                    WorkloadResult partial = workload.getWorkload(LEAD, 1);
                    assertFalse(partial.insufficientData());
                    slowestCalc.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                }
                return null;
            }));
        }
        List<Callable<Object>> updates = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            long taskId = scaleTasks.get((i * 53) % scaleTasks.size());
            updates.add(() -> {
                Task t = tasks.get(LEAD, taskId);
                return tasks.updateStatus(LEAD, taskId, new UpdateStatusRequest(
                        t.status() == TaskStatus.DONE ? TaskStatus.IN_PROGRESS : TaskStatus.DONE, t.version()));
            });
        }
        List<Object> results = race(updates, 10);
        updating.set(false);
        for (Future<?> f : calcs) {
            f.get(2, TimeUnit.MINUTES);
        }
        calculators.shutdown();
        assertTrue(results.stream().allMatch(o -> o instanceof Task || o == ErrorCode.VERSION_CONFLICT));

        long start = System.nanoTime();
        WorkloadResult result = workload.getWorkload(LEAD, 1);
        record("Stress 13", taskCount + " tasks, " + memberCount + " members: final calculation "
                + (System.nanoTime() - start) / 1_000_000 + " ms, slowest during updates " + slowestCalc.get() + " ms");

        Map<Long, Double> expected = independentPoints();
        double totalPoints = expected.values().stream().mapToDouble(Double::doubleValue).sum();
        for (MemberWorkload m : result.members()) {
            assertEquals(expected.getOrDefault(m.userId(), 0.0), m.assignedPoints(), 1e-6, "points for " + m.userId());
            assertEquals(expected.getOrDefault(m.userId(), 0.0) / totalPoints, m.assignedShare(), 1e-9);
        }
        assertEquals(1.0, result.members().stream().mapToDouble(MemberWorkload::assignedShare).sum(), 1e-6);
        assertEquals(1.0, result.members().stream().mapToDouble(MemberWorkload::expectedShare).sum(), 1e-6);
        assertTrue(slowestCalc.get() < CLIENT_TIMEOUT.toMillis());
    }

    /** Each member's open effort points, computed from the tables without WorkloadCalculator. */
    private Map<Long, Double> independentPoints() {
        Map<Long, Double> points = new HashMap<>();
        for (String row : strings("""
                SELECT a.user_id || ',' ||
                       (CASE t.effort WHEN 'MINOR' THEN 1 WHEN 'MODERATE' THEN 3 WHEN 'HIGH' THEN 5 ELSE 8 END) *
                       COALESCE(a.allocation_percent / 100.0, 1.0 / COUNT(*) OVER (PARTITION BY t.task_id))
                FROM tasks t JOIN task_assignees a ON a.task_id = t.task_id
                WHERE t.project_id = 1 AND t.status <> 'DONE'
                  AND (t.suggestion_status IS NULL OR t.suggestion_status = 'APPROVED')
                """)) {
            String[] parts = row.split(",");
            points.merge(Long.parseLong(parts[0]), Double.parseDouble(parts[1]), Double::sum);
        }
        return points;
    }

    // ---- Stress 14: overlapping risk detection sweeps -------------------------------------------------------

    @Test
    void stress14_overlappingSweepsRaiseExactlyTheSeededDriftAndLateRiskAlerts() throws Exception {
        int projectsCount = scaled(50);
        int perTeam = 20;
        execute("""
                DO $$
                DECLARE p int; m int; tid bigint; pid bigint; uid bigint; task bigint; cid bigint; upd bigint;
                BEGIN
                  FOR p IN 1..%d LOOP
                    INSERT INTO teams (name, created_by) VALUES ('Risk ' || p, 2) RETURNING team_id INTO tid;
                    INSERT INTO projects (team_id, name, created_by) VALUES (tid, 'Risk ' || p, 2) RETURNING project_id INTO pid;
                    INSERT INTO checkins (team_id, scheduled_at, status, created_by)
                      VALUES (tid, now() - INTERVAL '2 days', 'COMPLETED', 2) RETURNING checkin_id INTO cid;
                    FOR m IN 1..%d LOOP
                      INSERT INTO users (email, display_name, activated)
                        VALUES ('r' || p || '_' || m || '@usc.edu', 'R' || p || '_' || m, TRUE) RETURNING user_id INTO uid;
                      INSERT INTO team_memberships (team_id, user_id, role, joined_at) VALUES (tid, uid, 'MEMBER', now() - INTERVAL '30 days');
                      INSERT INTO member_availability (project_id, user_id, hours_per_week) VALUES (pid, uid, 80);
                      IF m %% 4 = 0 THEN
                        -- Drift: a task due in 10 days and no activity since joining 30 days ago.
                        INSERT INTO tasks (project_id, title, effort, created_by, due_date)
                          VALUES (pid, 'drift', 'MINOR', 2, CURRENT_DATE + 10) RETURNING task_id INTO task;
                        INSERT INTO task_assignees (task_id, user_id) VALUES (task, uid);
                      ELSE
                        -- Active (check-in update 2 days ago). One task due in 3 days with an open blocker (at risk),
                        -- one due in 3 days without (on track).
                        INSERT INTO checkin_updates (checkin_id, user_id, completed_work, submitted_at)
                          VALUES (cid, uid, 'w', now() - INTERVAL '2 days') RETURNING update_id INTO upd;
                        INSERT INTO tasks (project_id, title, effort, created_by, due_date)
                          VALUES (pid, 'blocked', 'MINOR', 2, CURRENT_DATE + 3) RETURNING task_id INTO task;
                        INSERT INTO task_assignees (task_id, user_id) VALUES (task, uid);
                        INSERT INTO checkin_blockers (update_id, description, severity, task_id) VALUES (upd, 'stuck', 'HIGH', task);
                        INSERT INTO tasks (project_id, title, effort, created_by, due_date)
                          VALUES (pid, 'on track', 'MINOR', 2, CURRENT_DATE + 3) RETURNING task_id INTO task;
                        INSERT INTO task_assignees (task_id, user_id) VALUES (task, uid);
                      END IF;
                      INSERT INTO tasks (project_id, title, effort, created_by, due_date)
                        SELECT pid, 'filler ' || uid, 'MINOR', 2, CURRENT_DATE + 30 FROM generate_series(1, 7);
                      INSERT INTO task_assignees (task_id, user_id)
                        SELECT task_id, uid FROM tasks WHERE project_id = pid AND title = 'filler ' || uid;
                    END LOOP;
                  END LOOP;
                END $$;
                ANALYZE;
                """.formatted(projectsCount, perTeam));
        long driftMembers = (long) projectsCount * (perTeam / 4);
        long atRiskTasks = count("SELECT COUNT(*) FROM tasks WHERE title = 'blocked'");
        record("Stress 14 seed", count("SELECT COUNT(*) FROM tasks WHERE project_id > 1") + " open tasks in " + projectsCount + " projects");

        RiskDetectionJob job = new RiskDetectionJob(db, workloadDao, drift, lateRisk, alerts, clock, taskDao);
        AtomicLong slowestApi = new AtomicLong();
        AtomicBoolean sweeping = new AtomicBoolean(true);
        ExecutorService api = Executors.newSingleThreadExecutor();
        Future<?> apiCalls = api.submit(() -> {
            while (sweeping.get()) {
                long start = System.nanoTime();
                dashboard.getDashboard(ALEX, 1);
                slowestApi.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
            }
            return null;
        });
        List<Long> durations = new CopyOnWriteArrayList<>();
        List<Callable<Object>> runs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            runs.add(() -> {
                long start = System.nanoTime();
                job.run();
                durations.add((System.nanoTime() - start) / 1_000_000);
                return "ok";
            });
        }
        assertTrue(race(runs).stream().allMatch("ok"::equals));
        sweeping.set(false);
        apiCalls.get(1, TimeUnit.MINUTES);
        api.shutdown();
        record("Stress 14 run durations (ms)", durations + "; slowest API request " + slowestApi.get() + " ms");

        assertEquals(driftMembers, count("SELECT COUNT(*) FROM workload_alerts WHERE project_id > 1 AND alert_type = 'WORKLOAD_DRIFT' AND status <> 'RESOLVED'"));
        assertEquals(driftMembers, count("SELECT COUNT(DISTINCT user_id) FROM workload_alerts WHERE project_id > 1 AND alert_type = 'WORKLOAD_DRIFT'"),
                "no duplicates");
        assertEquals(atRiskTasks, count("SELECT COUNT(*) FROM workload_alerts WHERE project_id > 1 AND alert_type = 'LATE_RISK' AND status <> 'RESOLVED'"));
        assertEquals(0, count("""
                SELECT COUNT(*) FROM workload_alerts a JOIN tasks t ON t.task_id = a.task_id
                WHERE a.project_id > 1 AND a.alert_type = 'LATE_RISK' AND t.title <> 'blocked'
                """), "only the seeded tasks are at risk");
        assertTrue(slowestApi.get() < CLIENT_TIMEOUT.toMillis());
    }

    // ---- Stress 15: milestone progress under concurrent completion ------------------------------------------

    @Test
    void stress15_milestoneProgressNeverDecreasesAndEndsAtExactlyOneHundred() throws Exception {
        int size = scaled(2_000);
        execute("""
                INSERT INTO milestones (project_id, name, target_date) VALUES (1, 'Big milestone', CURRENT_DATE + 30);
                INSERT INTO tasks (project_id, title, effort, created_by)
                SELECT 1, 'MS ' || g, (ARRAY['MINOR','MODERATE','HIGH','EXTREME'])[1 + g %% 4], 2 FROM generate_series(1, %d) g;
                INSERT INTO milestone_tasks (milestone_id, task_id) SELECT 2, task_id FROM tasks WHERE title LIKE 'MS %%';
                """.formatted(size));
        List<Long> ids = strings("SELECT task_id FROM tasks WHERE title LIKE 'MS %' ORDER BY task_id").stream().map(Long::valueOf).toList();

        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicLong slowestRead = new AtomicLong();
        AtomicInteger reads = new AtomicInteger();
        List<String> problems = new CopyOnWriteArrayList<>();
        ExecutorService readers = Executors.newFixedThreadPool(5);
        List<Future<?>> readerFutures = new ArrayList<>();
        for (int r = 0; r < 5; r++) {
            readerFutures.add(readers.submit(() -> {
                double last = -1;
                while (writing.get()) {
                    long start = System.nanoTime();
                    MilestoneView view = milestones.get(ALEX, 2);
                    slowestRead.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                    reads.incrementAndGet();
                    double progress = view.progress().progressPercent();
                    if (progress < last) problems.add("decreased " + last + " -> " + progress);
                    if (progress >= 100.0 && count("SELECT COUNT(*) FROM tasks WHERE title LIKE 'MS %' AND status <> 'DONE'") > 0) {
                        problems.add("100% before the last task was done");
                    }
                    last = progress;
                }
                return null;
            }));
        }
        List<Callable<Object>> writers = new ArrayList<>();
        for (int w = 0; w < 20; w++) {
            int worker = w;
            writers.add(() -> {
                for (int i = worker; i < ids.size(); i += 20) {
                    tasks.updateStatus(LEAD, ids.get(i), new UpdateStatusRequest(TaskStatus.DONE, 1));
                }
                return "ok";
            });
        }
        long start = System.nanoTime();
        assertTrue(race(writers).stream().allMatch("ok"::equals));
        writing.set(false);
        for (Future<?> f : readerFutures) {
            f.get(1, TimeUnit.MINUTES);
        }
        readers.shutdown();
        record("Stress 15", size + " completions in " + (System.nanoTime() - start) / 1_000_000 + " ms; "
                + reads.get() + " reads, slowest " + slowestRead.get() + " ms");

        assertEquals(List.of(), problems);
        MilestoneView done = milestones.get(ALEX, 2);
        assertEquals(100.0, done.progress().progressPercent());
        assertEquals(DeadlineStatus.COMPLETE, done.progress().deadlineStatus());
        assertTrue(slowestRead.get() < 2_000, "each progress read returns in under 2 seconds");
    }

    // ---- Stress 17: long-lived task history -----------------------------------------------------------------

    @Test
    void stress17_taskWithYearsOfHistoryOpensFastAndPagesWithoutGapsOrDuplicates() throws Exception {
        int commentCount = scaled(5_000);
        int activityCount = scaled(10_000);
        execute("""
                INSERT INTO task_comments (task_id, author_id, comment_text, created_at)
                SELECT 4, 3, 'History ' || g, now() - (%d - g) * INTERVAL '1 hour' FROM generate_series(1, %d) g;
                INSERT INTO task_activity (task_id, actor_user_id, activity_type, new_value, created_at)
                SELECT 4, 2, 'TASK_EDITED', 'v' || g, now() - (%d - g) * INTERVAL '30 minutes' FROM generate_series(1, %d) g;
                ANALYZE task_comments; ANALYZE task_activity;
                """.formatted(commentCount, commentCount, activityCount, activityCount));
        long commentsBefore = count("SELECT COUNT(*) FROM task_comments");
        long activityBefore = count("SELECT COUNT(*) FROM task_activity");

        AtomicLong slowestOpen = new AtomicLong();
        List<Callable<Object>> opens = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            opens.add(() -> {
                long start = System.nanoTime();
                tasks.get(JORDAN, 4);
                comments.list(JORDAN, 4, PageRequest.first());
                activity.list(JORDAN, 4, PageRequest.first());
                slowestOpen.accumulateAndGet((System.nanoTime() - start) / 1_000_000, Math::max);
                return "ok";
            });
        }
        assertTrue(race(opens).stream().allMatch("ok"::equals));

        long start = System.nanoTime();
        List<Callable<Object>> scrollers = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            scrollers.add(() -> {
                List<Comment> allComments = new ArrayList<>();
                for (int page = 1; ; page++) {
                    List<Comment> items = comments.list(JORDAN, 4, new PageRequest(page, 100)).items();
                    if (items.isEmpty()) break;
                    allComments.addAll(items);
                }
                List<ActivityEntry> allActivity = new ArrayList<>();
                for (int page = 1; ; page++) {
                    List<ActivityEntry> items = activity.list(JORDAN, 4, new PageRequest(page, 100)).items();
                    if (items.isEmpty()) break;
                    allActivity.addAll(items);
                }
                assertEquals(commentCount, allComments.size());
                assertEquals(commentCount, allComments.stream().map(Comment::commentId).distinct().count(), "no duplicates between pages");
                for (int k = 1; k < allComments.size(); k++) {
                    assertFalse(allComments.get(k).createdAt().isBefore(allComments.get(k - 1).createdAt()), "chronological");
                }
                assertEquals(activityCount, allActivity.size());
                assertEquals(activityCount, allActivity.stream().map(ActivityEntry::activityId).distinct().count());
                for (int k = 1; k < allActivity.size(); k++) {
                    assertFalse(allActivity.get(k).createdAt().isBefore(allActivity.get(k - 1).createdAt()));
                }
                return "ok";
            });
        }
        assertTrue(race(scrollers).stream().allMatch("ok"::equals));
        record("Stress 17", commentCount + " comments + " + activityCount + " activity: slowest open "
                + slowestOpen.get() + " ms; 5 full scrolls in " + (System.nanoTime() - start) / 1_000_000 + " ms");

        assertTrue(slowestOpen.get() < 2_000, "the task opens in under 2 seconds");
        assertEquals(commentsBefore, count("SELECT COUNT(*) FROM task_comments"), "viewing creates no records");
        assertEquals(activityBefore, count("SELECT COUNT(*) FROM task_activity"));
    }

    // ---- Stress 18: oversized input flood -------------------------------------------------------------------

    @Test
    void stress18_extremeInputsAreSavedIntactOrRejectedWholeUnderLoad() throws Exception {
        int users = scaled(20);
        String emoji = "🚀";   // one code point, two UTF-16 chars, four UTF-8 bytes
        String titleAtLimit = emoji.repeat(100) + "t".repeat(100);
        String descriptionAtLimit = emoji.repeat(5_000);
        String commentAtLimit = emoji.repeat(1_000) + "c".repeat(1_000);
        long tasksBefore = count("SELECT COUNT(*) FROM tasks");
        long commentsBefore = count("SELECT COUNT(*) FROM task_comments");
        Runtime rt = Runtime.getRuntime();
        System.gc();
        long heapBefore = rt.totalMemory() - rt.freeMemory();

        List<Callable<Object>> calls = new ArrayList<>();
        for (int u = 0; u < users; u++) {
            calls.add(() -> {
                List<Object> out = new ArrayList<>();
                out.add(tasks.create(LEAD, 1, new CreateTaskRequest(titleAtLimit, descriptionAtLimit, null, EffortLevel.MINOR, null)));
                out.add(outcome(() -> tasks.create(LEAD, 1, new CreateTaskRequest(titleAtLimit + "x", null, null, EffortLevel.MINOR, null))));
                out.add(outcome(() -> tasks.create(LEAD, 1, new CreateTaskRequest("ok", descriptionAtLimit + "x", null, EffortLevel.MINOR, null))));
                out.add(comments.add(ALEX, 2, new AddCommentRequest(commentAtLimit)));
                out.add(outcome(() -> comments.add(ALEX, 2, new AddCommentRequest(commentAtLimit + "x"))));
                out.add(outcome(() -> parseBody(10 * 1024 * 1024, true)));
                out.add(outcome(() -> parseBody(10 * 1024 * 1024, false)));
                out.add(dashboard.getDashboard(JORDAN, 1) != null);   // other users keep succeeding
                return out;
            });
        }
        for (Object result : race(calls, Math.min(users, 20))) {
            List<?> out = (List<?>) result;
            Task saved = (Task) out.get(0);
            assertEquals(titleAtLimit, tasks.get(LEAD, saved.taskId()).title(), "at-limit emoji title saved intact");
            assertEquals(descriptionAtLimit, tasks.get(LEAD, saved.taskId()).description());
            assertTrue(((String) out.get(1)).startsWith("VALIDATION_FAILED"));
            assertTrue(((String) out.get(2)).startsWith("VALIDATION_FAILED"));
            assertEquals(commentAtLimit, ((Comment) out.get(3)).commentText());
            assertTrue(((String) out.get(4)).startsWith("VALIDATION_FAILED"));
            assertEquals("VALIDATION_FAILED Request body is too large.", out.get(5));
            assertEquals("VALIDATION_FAILED Request body is too large.", out.get(6));
            assertEquals(true, out.get(7));
        }
        assertEquals(tasksBefore + users, count("SELECT COUNT(*) FROM tasks"), "no partial records");
        assertEquals(commentsBefore + users, count("SELECT COUNT(*) FROM task_comments"));
        System.gc();
        record("Stress 18 heap", "before " + heapBefore / 1_048_576 + " MB, after "
                + (rt.totalMemory() - rt.freeMemory()) / 1_048_576 + " MB");
    }

    /** Feeds a body of {@code bytes} to RequestContext.body, with or without a Content-Length header. */
    private static Object parseBody(int bytes, boolean declareLength) throws Exception {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getContentLengthLong()).thenReturn(declareLength ? (long) bytes : -1L);
        AtomicInteger read = new AtomicInteger();
        InputStream source = new InputStream() {
            @Override
            public int read() {
                return read.getAndIncrement() < bytes ? 'a' : -1;
            }
        };
        when(req.getInputStream()).thenReturn(new ServletInputStream() {
            @Override
            public int read() throws java.io.IOException {
                return source.read();
            }

            @Override
            public boolean isFinished() {
                return read.get() >= bytes;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
            }
        });
        new RequestContext(req, mock(HttpServletResponse.class), Map.of()).body(AddCommentRequest.class);
        assertTrue(read.get() <= RequestContext.MAX_BODY_BYTES + 1, "never reads past the limit");
        return "parsed";
    }

    // ---- Stress 19: valid login and session surge -----------------------------------------------------------

    @Test
    void stress19_loginSurgeCreatesOneSessionEachAndNoValidSessionIsRejected() throws Exception {
        int logins = scaled(50);
        int sessionCount = scaled(500);
        String hash = hasher.hash(PASSWORD);
        execute("""
                INSERT INTO users (email, password_hash, display_name, activated)
                SELECT 'surge' || g || '@usc.edu', '%s', 'Surge ' || g, TRUE FROM generate_series(1, %d) g;
                """.formatted(hash, logins));
        List<Long> userIds = strings("SELECT user_id FROM users WHERE email LIKE 'surge%' ORDER BY user_id")
                .stream().map(Long::valueOf).toList();
        List<String> existing = new ArrayList<>();
        for (int i = 0; i < sessionCount; i++) {
            long userId = userIds.get(i % userIds.size());
            existing.add(db.inTransaction(c -> sessions.createSession(c, userId)));
        }
        long sessionsBefore = count("SELECT COUNT(*) FROM sessions");

        AtomicInteger rejected = new AtomicInteger();
        AtomicBoolean surging = new AtomicBoolean(true);
        ExecutorService me = Executors.newFixedThreadPool(8);
        List<Future<?>> meCalls = new ArrayList<>();
        AtomicInteger meRequests = new AtomicInteger();
        for (int t = 0; t < 8; t++) {
            int offset = t;
            meCalls.add(me.submit(() -> {
                for (int i = offset; surging.get() || i < existing.size(); i += 8) {
                    if (auth.authenticate(existing.get(i % existing.size())).isEmpty()) {
                        rejected.incrementAndGet();
                    }
                    meRequests.incrementAndGet();
                    if (!surging.get() && i >= existing.size()) break;
                }
                return null;
            }));
        }
        List<Callable<Object>> surge = new ArrayList<>();
        for (int i = 1; i <= logins; i++) {
            String email = "surge" + i + "@usc.edu";
            surge.add(() -> auth.login(new LoginRequest(email, PASSWORD)));
        }
        long start = System.nanoTime();
        List<Object> results = race(surge);
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        surging.set(false);
        for (Future<?> f : meCalls) {
            f.get(2, TimeUnit.MINUTES);
        }
        me.shutdown();
        record("Stress 19", logins + " logins in " + elapsed + " ms (" + (logins * 1000L / Math.max(1, elapsed))
                + "/s) alongside " + meRequests.get() + " session checks");

        assertTrue(results.stream().allMatch(LoginResult.class::isInstance), results.toString());
        assertEquals(logins, results.stream().map(r -> ((LoginResult) r).rawSessionId()).distinct().count());
        assertEquals(sessionsBefore + logins, count("SELECT COUNT(*) FROM sessions"), "exactly one session per login");
        assertEquals(0, rejected.get(), "no valid session received 401");
        assertEquals(0, count("SELECT COUNT(*) FROM login_lockouts"), "no lockout entries");
        assertTrue(elapsed < 60_000);
    }

    // ---- Stress 20: database connection exhaustion and recovery ---------------------------------------------

    @Test
    void stress20_requestsFailCleanlyWhenEveryConnectionIsBusyAndRecoverWithoutRestart() throws Exception {
        long tasksBefore = count("SELECT COUNT(*) FROM tasks");
        CountDownLatch holding = new CountDownLatch(10);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService hogs = Executors.newFixedThreadPool(10);
        List<Future<?>> held = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            held.add(hogs.submit(() -> db.withConnection(c -> {
                holding.countDown();
                try {
                    release.await(2, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            })));
        }
        assertTrue(holding.await(30, TimeUnit.SECONDS), "every pooled connection is busy");

        long start = System.nanoTime();
        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> tasks.create(LEAD, 1, new CreateTaskRequest("During outage", null, null, EffortLevel.MINOR, null)));
        long waited = (System.nanoTime() - start) / 1_000_000;
        record("Stress 20 over-limit request failed after", waited + " ms: " + failure);
        assertTrue(waited < CLIENT_TIMEOUT.toMillis(), "fails before the frontend's 15-second timeout instead of hanging");

        release.countDown();
        for (Future<?> f : held) {
            f.get(1, TimeUnit.MINUTES);
        }
        hogs.shutdown();
        assertEquals(tasksBefore, count("SELECT COUNT(*) FROM tasks"), "no partial write");

        List<Callable<Object>> normal = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            normal.add(() -> dashboard.getDashboard(ALEX, 1));
        }
        assertTrue(race(normal).stream().noneMatch(o -> o instanceof ErrorCode), "normal requests succeed without a restart");
        assertEquals("After outage", tasks.create(LEAD, 1, new CreateTaskRequest("After outage", null, null, EffortLevel.MINOR, null)).title());
    }
}
