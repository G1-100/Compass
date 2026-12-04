package edu.usc.compass.integration;

import edu.usc.compass.auth.AuthService;
import edu.usc.compass.auth.GoogleTokenVerifier;
import edu.usc.compass.auth.LoginLockoutService;
import edu.usc.compass.auth.PasswordHasher;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.SessionManager;
import edu.usc.compass.auth.VerificationCodeService;
import edu.usc.compass.auth.dao.LoginLockoutDao;
import edu.usc.compass.auth.dao.SessionDao;
import edu.usc.compass.auth.dao.UserDao;
import edu.usc.compass.auth.dao.VerificationCodeDao;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.checkins.dao.CheckinDao;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.AppConfig;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.milestones.MilestoneProgressCalculator;
import edu.usc.compass.milestones.MilestoneService;
import edu.usc.compass.milestones.dao.MilestoneDao;
import edu.usc.compass.notifications.EmailQueue;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.dao.NotificationDao;
import edu.usc.compass.projects.DashboardService;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.projects.dao.ProjectDao;
import edu.usc.compass.sprints.SprintService;
import edu.usc.compass.sprints.dao.SprintDao;
import edu.usc.compass.tasks.ActivityService;
import edu.usc.compass.tasks.CommentService;
import edu.usc.compass.tasks.MentionParser;
import edu.usc.compass.tasks.SuggestionService;
import edu.usc.compass.tasks.TaskService;
import edu.usc.compass.tasks.dao.ActivityDao;
import edu.usc.compass.tasks.dao.CommentDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.teams.AuditLogService;
import edu.usc.compass.teams.InvitationService;
import edu.usc.compass.teams.MembershipService;
import edu.usc.compass.teams.dao.AuditDao;
import edu.usc.compass.teams.dao.InvitationDao;
import edu.usc.compass.teams.dao.MembershipDao;
import edu.usc.compass.teams.dao.TeamDao;
import edu.usc.compass.teams.model.TeamRole;
import edu.usc.compass.workload.AlertService;
import edu.usc.compass.workload.DriftDetector;
import edu.usc.compass.workload.LateRiskDetector;
import edu.usc.compass.workload.WorkloadCalculator;
import edu.usc.compass.workload.WorkloadService;
import edu.usc.compass.workload.dao.AlertDao;
import edu.usc.compass.workload.dao.WorkloadDao;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Real Postgres, real schema, every service wired as in AppContext. Each test class gets its own schema,
 * and every test starts from database/seed.sql. Runs when COMPASS_TASKS_TEST_DB_URL is set (CI sets it).
 *
 * <p>Seed: users 1 admin, 2 Lena Lead (LEAD), 3 Alex Smith, 4 Jordan Lee (members of team 1); project 1 with
 * sprint 1 (ACTIVE) and 2 (PLANNED); tasks 1-3 in sprint 1, task 4 in the backlog; milestone 1 links tasks 1-3.
 */
@EnabledIfEnvironmentVariable(named = "COMPASS_TASKS_TEST_DB_URL", matches = "jdbc:postgresql:.*")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresFixture {

    static final AuthContext ADMIN = user(1, "Admin User", SystemRole.SYSTEM_ADMIN, Map.of());
    static final AuthContext LEAD = user(2, "Lena Lead", Map.of(1L, TeamRole.LEAD));
    static final AuthContext ALEX = user(3, "Alex Smith", Map.of(1L, TeamRole.MEMBER));
    static final AuthContext JORDAN = user(4, "Jordan Lee", Map.of(1L, TeamRole.MEMBER));

    /** Frontend request timeout; anything slower would show "Connection problem" to the user. */
    static final Duration CLIENT_TIMEOUT = Duration.ofSeconds(15);

    private final String schema = getClass().getSimpleName().toLowerCase() + "_" + UUID.randomUUID().toString().replace("-", "");
    private String url;
    private String seed;

    final MutableClock clock = new MutableClock(Instant.now());
    Database db;

    final TaskDao taskDao = new TaskDao();
    final CommentDao commentDao = new CommentDao();
    final MembershipDao membershipDao = new MembershipDao();
    final ProjectDao projectDao = new ProjectDao();
    final WorkloadDao workloadDao = new WorkloadDao();
    final CheckinDao checkinDao = new CheckinDao();
    final EmailQueueDao emailQueueDao = new EmailQueueDao();
    final SessionDao sessionDao = new SessionDao();
    final PermissionService permissions = new PermissionService();
    final PasswordHasher hasher = new PasswordHasher();

    ProjectService projects;
    NotificationService notifications;
    AlertService alerts;
    WorkloadService workload;
    LateRiskDetector lateRisk;
    DriftDetector drift;
    ActivityService activity;
    SuggestionService suggestions;
    TaskService tasks;
    CommentService comments;
    SprintService sprints;
    MilestoneService milestones;
    DashboardService dashboard;
    SessionManager sessions;
    AuthService auth;
    MembershipService memberships;
    InvitationService invitations;

    @BeforeAll
    void createSchema() throws Exception {
        url = System.getenv("COMPASS_TASKS_TEST_DB_URL");
        try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        String isolatedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        db = Database.fromConfig(AppConfig.from(Map.of("SUPABASE_DB_URL", isolatedUrl)));
        Path database = Path.of("..", "database");
        execute(Files.readString(database.resolve("schema.sql")));
        seed = Files.readString(database.resolve("seed.sql"));

        EmailQueue emailQueue = new EmailQueue(emailQueueDao);
        projects = new ProjectService(db, projectDao, permissions);
        notifications = new NotificationService(db, new NotificationDao(), emailQueue, projects, "http://localhost:5173");
        alerts = new AlertService(db, new AlertDao(), projects, notifications, projectDao, membershipDao);
        workload = new WorkloadService(db, workloadDao, taskDao, new WorkloadCalculator(), alerts, projects,
                projectDao, membershipDao);
        lateRisk = new LateRiskDetector(checkinDao, workloadDao, taskDao);
        drift = new DriftDetector(taskDao, commentDao, checkinDao, membershipDao, alerts, projectDao);
        activity = new ActivityService(db, new ActivityDao(), taskDao, projects);
        suggestions = new SuggestionService(db, taskDao, projects, permissions, activity, notifications);
        tasks = new TaskService(db, taskDao, projects, permissions, activity, notifications, workload, lateRisk,
                suggestions, clock);
        comments = new CommentService(db, commentDao, taskDao, membershipDao, projects, permissions,
                new MentionParser(), notifications);
        sprints = new SprintService(db, new SprintDao(), taskDao, projects, activity, notifications);
        milestones = new MilestoneService(db, new MilestoneDao(), new MilestoneProgressCalculator(), projects, clock);
        dashboard = new DashboardService(db, projects, taskDao, milestones, clock, membershipDao);
        sessions = new SessionManager(sessionDao, clock);
        auth = new AuthService(db, new UserDao(), membershipDao, hasher, sessions,
                new LoginLockoutService(new LoginLockoutDao(), clock), new VerificationCodeService(new VerificationCodeDao(), clock),
                new GoogleTokenVerifier(""), emailQueue);
        AuditLogService auditLog = new AuditLogService(db, new AuditDao(), permissions);
        memberships = new MembershipService(db, membershipDao, auditLog, notifications, permissions);
        invitations = new InvitationService(db, new TeamDao(), new InvitationDao(), membershipDao, emailQueue,
                notifications, permissions, clock, "http://localhost:5173");
    }

    @AfterAll
    void dropSchema() throws SQLException {
        if (db != null) {
            db.close();
        }
        if (url != null) {
            try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    @BeforeEach
    void reset() {
        clock.set(Instant.now());
        execute("TRUNCATE users, email_queue, login_lockouts, deadline_reminders RESTART IDENTITY CASCADE");
        execute(seed);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    static AuthContext user(long id, String name, Map<Long, TeamRole> roles) {
        return user(id, name, SystemRole.USER, roles);
    }

    static AuthContext user(long id, String name, SystemRole role, Map<Long, TeamRole> roles) {
        return new AuthContext(id, "user" + id + "@usc.edu", name, role, roles);
    }

    /** Adds {@code n} activated members to team 1 named "Member 1".."Member n"; returns their user ids. */
    List<Long> addTeamMembers(int n) {
        long first = count("SELECT COALESCE(MAX(user_id), 0) + 1 FROM users");
        execute("""
                INSERT INTO users (email, display_name, activated)
                SELECT 'member' || g || '@usc.edu', 'Member ' || g, TRUE FROM generate_series(1, %d) g;
                INSERT INTO team_memberships (team_id, user_id, role)
                SELECT 1, user_id, 'MEMBER' FROM users WHERE email LIKE 'member%%@usc.edu';
                """.formatted(n));
        List<Long> ids = new ArrayList<>();
        for (long id = first; id < first + n; id++) {
            ids.add(id);
        }
        return ids;
    }

    static AuthContext member(long userId) {
        return user(userId, "Member " + userId, Map.of(1L, TeamRole.MEMBER));
    }

    /** Runs the calls at the same moment; returns each result or the ApiException code it failed with. */
    static List<Object> race(List<Callable<Object>> calls) throws Exception {
        return race(calls, calls.size());
    }

    static List<Object> race(List<Callable<Object>> calls, int threads) throws Exception {
        CyclicBarrier start = new CyclicBarrier(Math.min(threads, calls.size()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < calls.size(); i++) {
                Callable<Object> call = calls.get(i);
                boolean waits = i < threads;
                futures.add(pool.submit(() -> {
                    if (waits) {
                        start.await(30, TimeUnit.SECONDS);
                    }
                    try {
                        return call.call();
                    } catch (ApiException e) {
                        return e.code();
                    }
                }));
            }
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : futures) {
                out.add(f.get(5, TimeUnit.MINUTES));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    static long countOf(List<Object> outcomes, Object value) {
        return outcomes.stream().filter(value::equals).count();
    }

    static void assertCode(ErrorCode expected, Executable call) {
        assertEquals(expected, assertThrows(ApiException.class, call).code());
    }

    /** Scales stress sizes: COMPASS_STRESS_SCALE=10 runs ten times the CI-sized load. */
    static int scaled(int ciSize) {
        String raw = System.getenv("COMPASS_STRESS_SCALE");
        double scale = raw == null || raw.isBlank() ? 1.0 : Double.parseDouble(raw);
        return Math.max(1, (int) Math.round(ciSize * scale));
    }

    static void record(String what, Object value) {
        System.out.println("[stress] " + what + ": " + value);
    }

    long count(String sql) {
        return db.withConnection(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    List<String> strings(String sql) {
        return db.withConnection(c -> {
            List<String> out = new ArrayList<>();
            try (var st = c.createStatement(); var rs = st.executeQuery(sql)) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
            return out;
        });
    }

    void execute(String sql) {
        db.withConnection(c -> {
            try (var st = c.createStatement()) {
                st.execute(sql);
            }
            return null;
        });
    }

    /** A clock tests can move. */
    static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            now = instant;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
