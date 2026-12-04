package edu.usc.compass.notifications;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.auth.model.SystemRole;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.AppConfig;
import edu.usc.compass.common.ErrorCode;
import edu.usc.compass.common.Json;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.db.SqlWork;
import edu.usc.compass.notifications.NotificationDtos.CustomNotificationRequest;
import edu.usc.compass.notifications.NotificationDtos.MarkReadRequest;
import edu.usc.compass.notifications.NotificationDtos.UpdatePreferencesRequest;
import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.dao.NotificationDao;
import edu.usc.compass.notifications.dao.NotificationDao.Recipient;
import edu.usc.compass.notifications.model.NotificationModels.EmailMessage;
import edu.usc.compass.notifications.model.NotificationModels.EmailStatus;
import edu.usc.compass.notifications.model.NotificationModels.Notification;
import edu.usc.compass.notifications.model.NotificationModels.NotificationPreference;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.notifications.model.NotificationModels.QueuedEmail;
import edu.usc.compass.projects.ProjectService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Testing Plan cases for notifications and email. Owner: Raegen.
 * The SQL itself (including SKIP LOCKED) is covered by NotificationsPostgresTest.
 */
class NotificationsTestPlan {

    private static final Instant NOW = Instant.parse("2026-11-28T18:00:00Z");
    private static final String SITE = "https://compass.example.com";
    private static final AuthContext ALEX =
            new AuthContext(3, "alex@usc.edu", "Alex", SystemRole.USER, Map.of());

    private final Connection conn = mock(Connection.class);
    private final Database db = mock(Database.class);
    private final NotificationDao dao = mock(NotificationDao.class);
    private final EmailQueueDao queueDao = mock(EmailQueueDao.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final Mailer mailer = mock(Mailer.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private NotificationService service;
    private EmailSenderJob job;

    @BeforeEach
    void setUp() {
        when(db.inTransaction(any())).thenAnswer(inv -> ((SqlWork<?>) inv.getArgument(0)).run(conn));
        when(db.withConnection(any())).thenAnswer(inv -> ((SqlWork<?>) inv.getArgument(0)).run(conn));
        service = new NotificationService(db, dao, new EmailQueue(queueDao), projects, SITE);
        job = new EmailSenderJob(db, queueDao, mailer, clock);
    }

    // ---- Sender job (Stress 6) -------------------------------------------

    @Test
    void failedEmailRetriedUpToThreeTimesThenFailed() throws Exception {
        doThrow(new IllegalStateException("SMTP down")).when(mailer).send(anyString(), anyString(), anyString());
        when(queueDao.claimDue(any(), eq(NOW), anyInt()))
                .thenReturn(List.of(queued(1, 0)), List.of(queued(1, 1)), List.of(queued(1, 2)), List.of());

        job.run();
        job.run();
        job.run();
        job.run();

        verify(mailer, times(3)).send(anyString(), anyString(), anyString());
        verify(queueDao).markFailed(conn, 1, "java.lang.IllegalStateException: SMTP down",
                NOW.plus(Duration.ofMinutes(1)), false);
        verify(queueDao).markFailed(conn, 1, "java.lang.IllegalStateException: SMTP down",
                NOW.plus(Duration.ofMinutes(5)), false);
        verify(queueDao).markFailed(eq(conn), eq(1L), anyString(), isNull(), eq(true));
        verify(queueDao, never()).markSent(any(), anyLong(), any());
    }

    @Test
    void oneFailureDoesNotStopTheRestOfTheBatch() throws Exception {
        when(queueDao.claimDue(any(), any(), anyInt())).thenReturn(List.of(queued(1, 0), queued(2, 0)));
        doThrow(new IllegalStateException("bad address")).when(mailer).send(eq("user1@usc.edu"), anyString(), anyString());

        job.run();

        verify(queueDao).markFailed(eq(conn), eq(1L), anyString(), any(), eq(false));
        verify(queueDao).markSent(conn, 2, NOW);
    }

    // ---- Ownership (Stress 8) --------------------------------------------

    @Test
    void usersCanOnlyChangeTheirOwnNotifications() {
        when(dao.setRead(conn, 50, ALEX.userId(), true)).thenReturn(false);   // someone else's notification

        ApiException e = assertThrows(ApiException.class, () -> service.markRead(ALEX, 50, true));

        assertEquals(ErrorCode.NOT_FOUND, e.code());
        verify(dao, never()).findById(any(), anyLong(), anyLong());
    }

    @Test
    void markReadReturnsTheSavedNotification() {
        Notification saved = new Notification(51, 3, NotificationType.CUSTOM, 1L, null, "Hi", true, NOW, null, NOW);
        when(dao.setRead(conn, 51, 3, true)).thenReturn(true);
        when(dao.findById(conn, 51, 3)).thenReturn(Optional.of(saved));

        assertEquals(saved, service.markRead(ALEX, 51, true));
    }

    @Test
    void listAndUnreadCountAreScopedToTheCaller() {
        var filter = new NotificationDtos.NotificationFilter(false, null, null);
        when(dao.countForUser(conn, 3, filter)).thenReturn(30L);
        when(dao.countUnread(conn, 3)).thenReturn(30L);

        var page = service.list(ALEX, filter, new PageRequest(2, 25));

        assertEquals(30, page.total());
        assertEquals(2, page.page());
        assertEquals(30, service.unreadCount(ALEX));
        verify(dao).findForUser(conn, 3, filter, new PageRequest(2, 25));
    }

    // ---- Preferences (Stress 5) ------------------------------------------

    @Test
    void preferencesDisableInAppOrEmail() {
        when(dao.findRecipients(conn, List.of(1L, 2L, 3L))).thenReturn(List.of(
                new Recipient(1, "both@usc.edu", true, true),
                new Recipient(2, "noapp@usc.edu", true, false),
                new Recipient(3, "noemail@usc.edu", false, true)));

        service.notify(conn, new NotificationRequest(List.of(1L, 2L, 3L, 1L), NotificationType.TASK_ASSIGNED,
                7L, 9L, "You were assigned.", true));

        verify(dao).insert(conn, 1, NotificationType.TASK_ASSIGNED, 7L, 9L, "You were assigned.");
        verify(dao, never()).insert(any(), eq(2L), any(), any(), any(), anyString());
        verify(dao).insert(conn, 3, NotificationType.TASK_ASSIGNED, 7L, 9L, "You were assigned.");
        verify(queueDao).insert(eq(conn), eq("both@usc.edu"), anyString(), anyString());
        verify(queueDao).insert(eq(conn), eq("noapp@usc.edu"), anyString(), anyString());
        verify(queueDao, never()).insert(any(), eq("noemail@usc.edu"), anyString(), anyString());
    }

    @Test
    void notifyWithoutAlsoEmailQueuesNothing() {
        when(dao.findRecipients(conn, List.of(1L))).thenReturn(List.of(new Recipient(1, "a@usc.edu", true, true)));

        service.notify(conn, new NotificationRequest(List.of(1L), NotificationType.MENTION, null, null, "Hi", false));

        verifyNoInteractions(queueDao);
    }

    @Test
    void createNotificationRespectsInAppPreferenceAndShortensLongMessages() {
        when(dao.findPreferences(conn, 2)).thenReturn(Optional.of(new NotificationPreference(2, true, false, null)));
        service.createNotification(conn, 2, NotificationType.CUSTOM, null, null, "Hi");
        verify(dao, never()).insert(any(), anyLong(), any(), any(), any(), anyString());

        service.createNotification(conn, 3, NotificationType.CUSTOM, null, null, "x".repeat(1_500));
        verify(dao).insert(eq(conn), eq(3L), any(), isNull(), isNull(), argThat(m -> m.length() == 1_000));
    }

    @Test
    void defaultPreferencesAndLeadTimeValidation() {
        assertEquals(new NotificationPreference(3, true, true, null), service.getPreferences(ALEX));

        var saved = service.updatePreferences(ALEX, new UpdatePreferencesRequest(false, true, 120));
        assertEquals(Duration.ofHours(2), saved.earlyNotifTime());
        verify(dao).upsertPreferences(conn, saved);

        ApiException e = assertThrows(ApiException.class,
                () -> service.updatePreferences(ALEX, new UpdatePreferencesRequest(true, true, 0)));
        assertTrue(e.fields().containsKey("earlyNotifMinutes"));
    }

    // ---- Custom lead notification (Stress 8) -----------------------------

    @Test
    void customNotificationGoesToEveryMemberWhenNoneAreChosen() throws Exception {
        when(projects.requirePermission(conn, ALEX, 7, Permission.SEND_CUSTOM_NOTIFICATION)).thenReturn(4L);
        when(dao.findTeamMemberIds(conn, 4)).thenReturn(List.of(3L, 5L));
        when(dao.findRecipients(conn, List.of(3L, 5L))).thenReturn(List.of(
                new Recipient(3, "a@usc.edu", true, true), new Recipient(5, "b@usc.edu", true, true)));

        service.sendCustom(ALEX, 7, new CustomNotificationRequest("  Demo Friday  ", List.of(), false));

        verify(dao).insert(conn, 3, NotificationType.CUSTOM, 7L, null, "Demo Friday");
        verify(dao).insert(conn, 5, NotificationType.CUSTOM, 7L, null, "Demo Friday");
    }

    @Test
    void customNotificationRejectsOutsidersBlankMessagesAndNonLeads() throws Exception {
        when(projects.requirePermission(conn, ALEX, 7, Permission.SEND_CUSTOM_NOTIFICATION)).thenReturn(4L);
        when(projects.requirePermission(conn, ALEX, 8, Permission.SEND_CUSTOM_NOTIFICATION))
                .thenThrow(ApiException.forbidden());
        when(dao.findTeamMemberIds(conn, 4)).thenReturn(List.of(3L));

        ApiException outsider = assertThrows(ApiException.class,
                () -> service.sendCustom(ALEX, 7, new CustomNotificationRequest("Hi", List.of(99L), true)));
        ApiException blank = assertThrows(ApiException.class,
                () -> service.sendCustom(ALEX, 7, new CustomNotificationRequest("   ", null, true)));
        ApiException member = assertThrows(ApiException.class,
                () -> service.sendCustom(ALEX, 8, new CustomNotificationRequest("Hi", null, true)));

        assertTrue(outsider.fields().containsKey("recipientUserIds"));
        assertTrue(blank.fields().containsKey("message"));
        assertEquals(ErrorCode.FORBIDDEN, member.code());
        verify(dao, never()).insert(any(), anyLong(), any(), any(), any(), anyString());
        verifyNoInteractions(queueDao);
    }

    // ---- JSON contract with frontend/src/api/types.ts --------------------

    @Test
    void jsonMatchesTheFrontendTypes() throws Exception {
        var notification = new Notification(1, 3, NotificationType.CUSTOM, null, null, "Hi", true, NOW, null, NOW);
        var json = Json.MAPPER.readTree(Json.toString(notification));
        assertTrue(json.get("isRead").booleanValue());
        assertFalse(json.has("read"));

        var prefs = Json.MAPPER.readTree(Json.toString(
                new NotificationPreference(3, true, true, Duration.ofHours(48))));
        assertEquals("PT48H", prefs.get("earlyNotifTime").textValue());

        assertTrue(Json.read("{\"isRead\":true}", MarkReadRequest.class).isRead());
    }

    // ---- Templates and SMTP ----------------------------------------------

    @Test
    void templatesCarryCodesAndSiteLinks() {
        assertTrue(EmailTemplates.activationCode("123456").body()
                .startsWith("Your Compass activation code is 123456. It expires in 1 hour."));
        assertTrue(EmailTemplates.passwordResetCode("654321").body().contains("654321"));

        EmailMessage invite = EmailTemplates.invitation("Team\r\nBcc: x@y.z", "Lena", SITE + "/");
        assertFalse(invite.subject().contains("\n"));
        assertTrue(invite.body().contains(SITE + "/invitations"));

        EmailMessage reminder = EmailTemplates.checkinReminder("CSCI 201", NOW, null, SITE);
        assertTrue(reminder.body().contains("Saturday, Nov 28, 2026 at 6:00 PM UTC"));
        assertFalse(reminder.body().contains("Location"));

        assertTrue(EmailTemplates.fromNotification("Hello", SITE).body().contains(SITE + "/settings/notifications"));
    }

    @Test
    void smtpUsesImplicitTlsOn465AndRequiresStartTlsWhenSigningInElsewhere() {
        var resend = new SmtpMailer(smtp("smtp.resend.com", "465", "resend")).session().getProperties();
        assertEquals("true", resend.get("mail.smtp.ssl.enable"));
        assertEquals("true", resend.get("mail.smtp.auth"));

        var submission = new SmtpMailer(smtp("smtp.example.com", "587", "user")).session().getProperties();
        assertEquals("true", submission.get("mail.smtp.starttls.required"));

        var mailpit = new SmtpMailer(smtp("localhost", "1025", "")).session().getProperties();
        assertEquals("false", mailpit.get("mail.smtp.auth"));
        assertEquals("false", mailpit.get("mail.smtp.starttls.required"));
    }

    @Test
    void resendUsesAuthenticatedStartTlsOnRenderCompatiblePort() {
        for (String port : List.of("465", "587")) {
            AppConfig config = AppConfig.from(Map.of("RENDER", "true", "SMTP_HOST", "smtp.resend.com",
                    "SMTP_PORT", port, "SMTP_USERNAME", "resend", "SMTP_PASSWORD", "secret"));

            var properties = new SmtpMailer(config).session().getProperties();
            assertEquals("2587", properties.get("mail.smtp.port"));
            assertEquals("true", properties.get("mail.smtp.auth"));
            assertEquals("true", properties.get("mail.smtp.starttls.required"));
            assertEquals("true", properties.get("mail.smtp.ssl.checkserveridentity"));
        }
    }

    @Test
    void smtpMailerDeliversToAPlainSmtpServer() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<List<String>> received = CompletableFuture.supplyAsync(() -> serveOneMessage(server));
            var mailer = new SmtpMailer(smtp("127.0.0.1", String.valueOf(server.getLocalPort()), ""));

            assertDoesNotThrow(() -> mailer.send("alex@usc.edu", "Hello", "Body text"));

            List<String> lines = received.get(5, TimeUnit.SECONDS);
            assertTrue(lines.contains("Subject: Hello"));
            assertTrue(lines.contains("To: alex@usc.edu"));
            assertTrue(lines.contains("Body text"));
        }
    }

    // ---- helpers ----------------------------------------------------------

    private static QueuedEmail queued(long id, int attempts) {
        return new QueuedEmail(id, "user" + id + "@usc.edu", "Subject", "Body", EmailStatus.SENDING, attempts, NOW, null);
    }

    private static AppConfig smtp(String host, String port, String username) {
        return AppConfig.from(Map.of("SMTP_HOST", host, "SMTP_PORT", port, "SMTP_USERNAME", username,
                "SMTP_PASSWORD", "secret"));
    }

    /** Just enough SMTP to accept one message; returns every line sent after DATA. */
    private static List<String> serveOneMessage(ServerSocket server) {
        try (Socket socket = server.accept();
             var in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             var out = new PrintWriter(socket.getOutputStream(), false, StandardCharsets.UTF_8)) {
            List<String> data = new ArrayList<>();
            reply(out, "220 test");
            boolean inData = false;
            for (String line; (line = in.readLine()) != null; ) {
                if (inData) {
                    if (line.equals(".")) {
                        inData = false;
                        reply(out, "250 ok");
                    } else {
                        data.add(line);
                    }
                } else if (line.startsWith("DATA")) {
                    inData = true;
                    reply(out, "354 go");
                } else if (line.startsWith("QUIT")) {
                    reply(out, "221 bye");
                    break;
                } else {
                    reply(out, "250 ok");
                }
            }
            return data;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void reply(PrintWriter out, String line) {
        out.print(line + "\r\n");
        out.flush();
    }
}
