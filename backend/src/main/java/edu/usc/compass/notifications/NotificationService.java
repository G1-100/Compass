package edu.usc.compass.notifications;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.Rules;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationDtos.CustomNotificationRequest;
import edu.usc.compass.notifications.NotificationDtos.NotificationFilter;
import edu.usc.compass.notifications.NotificationDtos.UpdatePreferencesRequest;
import edu.usc.compass.notifications.dao.NotificationDao;
import edu.usc.compass.notifications.dao.NotificationDao.Recipient;
import edu.usc.compass.notifications.model.NotificationModels.Notification;
import edu.usc.compass.notifications.model.NotificationModels.NotificationPreference;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;

import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** In-app notifications and preferences. Owner: Raegen. Tests: Stress 3, 5, 8. */
public class NotificationService {

    private final Database db;
    private final NotificationDao notificationDao;
    private final EmailQueue emailQueue;
    private final ProjectService projects;
    private final String siteUrl;

    public NotificationService(Database db, NotificationDao notificationDao, EmailQueue emailQueue, ProjectService projects,
                               String siteUrl) {
        this.db = db;
        this.notificationDao = notificationDao;
        this.emailQueue = emailQueue;
        this.projects = projects;
        this.siteUrl = siteUrl;
    }

    /**
     * SHARED CONTRACT — every feature calls this to notify people, inside its own transaction.
     * For each recipient: if in-app is enabled, store a notification; if req.alsoEmail() and email is enabled,
     * enqueue EmailTemplates.fromNotification. Returns quickly (never sends email directly).
     * Repeated recipient ids are notified once; unknown ids are skipped. Long messages are shortened.
     */
    public void notify(Connection c, NotificationRequest req) {
        List<Long> userIds = distinct(req.recipientUserIds());
        if (userIds.isEmpty()) {
            return;
        }
        String message = Text.truncate(req.message(), Rules.NOTIFICATION_MESSAGE_LIMIT);
        for (Recipient recipient : notificationDao.findRecipients(c, userIds)) {
            if (recipient.inAppEnabled()) {
                notificationDao.insert(c, recipient.userId(), req.type(), req.projectId(), req.taskId(), message);
            }
            if (req.alsoEmail() && recipient.emailEnabled()) {
                emailQueue.enqueue(c, recipient.email(), EmailTemplates.fromNotification(message, siteUrl));
            }
        }
    }

    /**
     * Inserts one notifications row (named in the Testing Plan as NotificationService.createNotification()),
     * unless the user turned in-app notifications off.
     */
    public void createNotification(Connection c, long userId, NotificationType type, Long projectId, Long taskId, String message) {
        boolean inAppEnabled = notificationDao.findPreferences(c, userId)
                .map(NotificationPreference::inAppEnabled)
                .orElse(true);
        if (inAppEnabled) {
            notificationDao.insert(c, userId, type, projectId, taskId,
                    Text.truncate(message, Rules.NOTIFICATION_MESSAGE_LIMIT));
        }
    }

    /** GET /api/notifications?read=&projectId=&taskId=. Only the caller's own notifications. Newest first. */
    public Page<Notification> list(AuthContext ctx, NotificationFilter filter, PageRequest page) {
        return db.withConnection(c -> Page.of(
                notificationDao.findForUser(c, ctx.userId(), filter, page),
                page,
                notificationDao.countForUser(c, ctx.userId(), filter)));
    }

    /** GET /api/notifications/unread-count -> {"count": n} */
    public long unreadCount(AuthContext ctx) {
        return db.withConnection(c -> notificationDao.countUnread(c, ctx.userId()));
    }

    /** PATCH /api/notifications/{id}. Only the owner (404 for anyone else). */
    public Notification markRead(AuthContext ctx, long notifId, boolean isRead) {
        return db.inTransaction(c -> {
            if (!notificationDao.setRead(c, notifId, ctx.userId(), isRead)) {
                throw ApiException.notFound();
            }
            return notificationDao.findById(c, notifId, ctx.userId()).orElseThrow(ApiException::notFound);
        });
    }

    /** GET /api/users/me/notification-preferences. Defaults if no row exists. */
    public NotificationPreference getPreferences(AuthContext ctx) {
        return db.withConnection(c -> notificationDao.findPreferences(c, ctx.userId())
                .orElseGet(() -> new NotificationPreference(ctx.userId(), true, true, null)));
    }

    /** PUT /api/users/me/notification-preferences. */
    public NotificationPreference updatePreferences(AuthContext ctx, UpdatePreferencesRequest req) {
        if (req == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        new Validator()
                .range("earlyNotifMinutes", req.earlyNotifMinutes(),
                        Rules.MIN_REMINDER_LEAD_MINUTES, Rules.MAX_REMINDER_LEAD_MINUTES)
                .throwIfInvalid();
        Duration early = req.earlyNotifMinutes() == null ? null : Duration.ofMinutes(req.earlyNotifMinutes());
        NotificationPreference prefs =
                new NotificationPreference(ctx.userId(), req.emailEnabled(), req.inAppEnabled(), early);
        return db.inTransaction(c -> {
            notificationDao.upsertPreferences(c, prefs);
            return prefs;
        });
    }

    /** POST /api/projects/{projectId}/notifications. Team lead sends a custom message to chosen members (or all). */
    public void sendCustom(AuthContext ctx, long projectId, CustomNotificationRequest req) {
        if (req == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        db.inTransaction(c -> {
            long teamId = projects.requirePermission(c, ctx, projectId, Permission.SEND_CUSTOM_NOTIFICATION);
            String message = req.message() == null ? null : req.message().trim();
            new Validator()
                    .required("message", message)
                    .maxLength("message", message, Rules.NOTIFICATION_MESSAGE_LIMIT)
                    .throwIfInvalid();

            List<Long> members = notificationDao.findTeamMemberIds(c, teamId);
            List<Long> chosen = distinct(req.recipientUserIds());
            if (!members.containsAll(chosen)) {
                throw ApiException.validation("recipientUserIds", "Recipients must be members of this project's team.");
            }
            notify(c, new NotificationRequest(chosen.isEmpty() ? members : chosen, NotificationType.CUSTOM,
                    projectId, null, message, req.alsoEmail()));
            return null;
        });
    }

    private static List<Long> distinct(List<Long> userIds) {
        return userIds == null ? List.of() : userIds.stream().filter(Objects::nonNull).distinct().toList();
    }
}
