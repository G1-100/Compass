package edu.usc.compass.notifications;

import edu.usc.compass.common.AppConfig;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.Rules;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationDtos.NotificationFilter;
import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.dao.NotificationDao;
import edu.usc.compass.notifications.model.NotificationModels.NotificationPreference;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.notifications.model.NotificationModels.QueuedEmail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The notification SQL against a real PostgreSQL. Skipped unless COMPASS_NOTIFICATION_TEST_DB_URL is a
 * DEVELOPMENT database JDBC URL with permission to create a schema. The suite creates and drops its own
 * randomly named schema. Owner: Raegen.
 */
@EnabledIfEnvironmentVariable(named = "COMPASS_NOTIFICATION_TEST_DB_URL", matches = "jdbc:postgresql:.*")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NotificationsPostgresTest {

    private final String schema = "notification_test_" + UUID.randomUUID().toString().replace("-", "");
    private final EmailQueueDao queue = new EmailQueueDao();
    private final NotificationDao notifications = new NotificationDao();
    private String url;
    private Database db;
    private String seed;

    @BeforeAll
    void createSchema() throws Exception {
        url = System.getenv("COMPASS_NOTIFICATION_TEST_DB_URL");
        try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        String isolatedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        db = Database.fromConfig(AppConfig.from(Map.of("SUPABASE_DB_URL", isolatedUrl)));
        Path database = Path.of("..", "database");
        execute(Files.readString(database.resolve("schema.sql")));
        seed = Files.readString(database.resolve("seed.sql"));
    }

    @AfterAll
    void dropSchema() throws SQLException {
        if (db != null) db.close();
        if (url != null) {
            try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }

    @BeforeEach
    void reset() {
        execute("TRUNCATE users, email_queue RESTART IDENTITY CASCADE");
        execute(seed);
    }

    @Test
    void overlappingSenderRunsNeverSendTwice() throws Exception {
        int total = EmailSenderJob.BATCH_SIZE * 2;
        for (int i = 0; i < total; i++) {
            insertEmail("user" + i + "@usc.edu");
        }
        List<String> sent = new ArrayList<>();
        CountDownLatch firstIsSending = new CountDownLatch(1);
        CountDownLatch secondFinished = new CountDownLatch(1);
        Mailer slow = (to, subject, body) -> {
            firstIsSending.countDown();
            assertTrue(secondFinished.await(10, TimeUnit.SECONDS));
            synchronized (sent) { sent.add(to); }
        };
        Mailer fast = (to, subject, body) -> {
            synchronized (sent) { sent.add(to); }
        };
        Clock clock = Clock.fixed(Instant.now().plusSeconds(60), ZoneOffset.UTC);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> new EmailSenderJob(db, queue, slow, clock).run());
            assertTrue(firstIsSending.await(10, TimeUnit.SECONDS));
            new EmailSenderJob(db, queue, fast, clock).run();   // runs while the first is mid-send
            secondFinished.countDown();
            first.get(10, TimeUnit.SECONDS);
        }

        assertEquals(total, sent.size());
        assertEquals(total, sent.stream().distinct().count());
        assertEquals(total, count("SELECT count(*) FROM email_queue WHERE status = 'SENT' AND sent_at IS NOT NULL"));
    }

    @Test
    void claimSkipsRowsLockedByAnotherTransaction() throws Exception {
        insertEmail("a@usc.edu");
        insertEmail("b@usc.edu");
        Instant now = Instant.now().plusSeconds(60);
        try (Connection first = open(); Connection second = open()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            List<QueuedEmail> a = queue.claimDue(first, now, 1);
            List<QueuedEmail> b = queue.claimDue(second, now, 10);   // first has not committed yet
            first.commit();
            second.commit();
            assertEquals(1, a.size());
            assertEquals(1, b.size());
            assertFalse(a.get(0).emailId() == b.get(0).emailId());
        }
    }

    @Test
    void failedEmailIsRescheduledThenMarkedFailed() {
        insertEmail("a@usc.edu");
        Instant start = Instant.now().plusSeconds(60);
        int[] attempts = {0};
        Mailer broken = (to, subject, body) -> {
            attempts[0]++;
            throw new IllegalStateException("down");
        };

        runAt(start, broken);
        runAt(start.plusSeconds(30), broken);   // still backing off
        assertEquals(1, attempts[0]);
        runAt(start.plus(Duration.ofMinutes(2)), broken);
        runAt(start.plus(Duration.ofMinutes(10)), broken);
        runAt(start.plus(Duration.ofDays(1)), broken);

        assertEquals(Rules.MAX_EMAIL_ATTEMPTS, attempts[0]);
        assertEquals(1, count("SELECT count(*) FROM email_queue WHERE status = 'FAILED' AND attempts = 3 "
                + "AND last_error LIKE '%down%'"));
    }

    @Test
    void abandonedClaimIsPickedUpAfterTheLease() {
        insertEmail("a@usc.edu");
        Instant now = Instant.now().plusSeconds(60);
        assertEquals(1, db.inTransaction(c -> queue.claimDue(c, now, 10)).size());   // server stops here

        assertEquals(0, db.inTransaction(c -> queue.claimDue(c, now.plusSeconds(60), 10)).size());
        assertEquals(1, db.inTransaction(c -> queue.claimDue(c, now.plus(Rules.EMAIL_CLAIM_LEASE), 10)).size());
    }

    @Test
    void listFiltersCountsAndReadStateAreScopedToTheOwner() {
        db.inTransaction(c -> {
            long first = notifications.insert(c, 3, NotificationType.TASK_ASSIGNED, 1L, 2L, "one");
            notifications.insert(c, 3, NotificationType.CUSTOM, 1L, null, "two");
            notifications.insert(c, 3, NotificationType.CHECKIN_REMINDER, null, null, "three");
            notifications.insert(c, 4, NotificationType.CUSTOM, null, null, "not alex's");

            assertEquals(3, notifications.countUnread(c, 3));
            assertFalse(notifications.setRead(c, first, 4, true));
            assertTrue(notifications.findById(c, first, 4).isEmpty());
            assertTrue(notifications.setRead(c, first, 3, true));
            assertTrue(notifications.findById(c, first, 3).orElseThrow().readAt() != null);
            assertEquals(2, notifications.countUnread(c, 3));

            var all = new NotificationFilter(null, null, null);
            assertEquals(List.of("three", "two"), notifications.findForUser(c, 3, all, new PageRequest(1, 2))
                    .stream().map(n -> n.message()).toList());
            assertEquals(2, notifications.countForUser(c, 3, new NotificationFilter(null, 1L, null)));
            assertEquals(1, notifications.countForUser(c, 3, new NotificationFilter(true, 1L, 2L)));
            assertEquals(0, notifications.countForUser(c, 3, new NotificationFilter(false, null, 2L)));

            assertTrue(notifications.setRead(c, first, 3, false));
            assertTrue(notifications.findById(c, first, 3).orElseThrow().readAt() == null);
            return null;
        });
    }

    @Test
    void preferencesUpsertAndRecipientDefaults() {
        db.inTransaction(c -> {
            assertTrue(notifications.findPreferences(c, 3).isEmpty());
            var prefs = new NotificationPreference(3, false, true, Duration.ofHours(48));
            notifications.upsertPreferences(c, prefs);
            assertEquals(prefs, notifications.findPreferences(c, 3).orElseThrow());
            var cleared = new NotificationPreference(3, true, false, null);
            notifications.upsertPreferences(c, cleared);
            assertEquals(cleared, notifications.findPreferences(c, 3).orElseThrow());

            var found = notifications.findRecipients(c, List.of(3L, 4L, 999L));
            assertEquals(List.of(3L, 4L), found.stream().map(r -> r.userId()).toList());
            assertFalse(found.get(0).inAppEnabled());
            assertTrue(found.get(1).inAppEnabled() && found.get(1).emailEnabled());
            assertEquals(List.of(2L, 3L, 4L), notifications.findTeamMemberIds(c, 1));
            return null;
        });
    }

    private void insertEmail(String to) {
        db.inTransaction(c -> {
            queue.insert(c, to, "Subject", "Body");
            return null;
        });
    }

    private void runAt(Instant now, Mailer mailer) {
        new EmailSenderJob(db, queue, mailer, Clock.fixed(now, ZoneOffset.UTC)).run();
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
    }

    private void execute(String sql) {
        db.withConnection(c -> {
            try (var statement = c.createStatement()) {
                statement.execute(sql);
                return null;
            }
        });
    }

    private long count(String sql) {
        return db.withConnection(c -> {
            try (var statement = c.createStatement(); var rs = statement.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }
}
