package edu.usc.compass.notifications;

import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.model.NotificationModels.EmailMessage;

import java.sql.Connection;

/**
 * SHARED CONTRACT — the only way any feature sends email. Inserts an email_queue row inside the caller's
 * transaction and returns immediately; EmailSenderJob delivers it later. A failed send never affects the
 * original request. Owner: Raegen.
 */
public class EmailQueue {

    /** email_queue.subject is VARCHAR(300). */
    private static final int SUBJECT_LIMIT = 300;

    private final EmailQueueDao emailQueueDao;

    public EmailQueue(EmailQueueDao emailQueueDao) {
        this.emailQueueDao = emailQueueDao;
    }

    /** Queue one email. Nothing is logged here: bodies can contain activation and reset codes. */
    public void enqueue(Connection c, String toEmail, EmailMessage message) {
        emailQueueDao.insert(c, toEmail, Text.truncate(message.subject(), SUBJECT_LIMIT), message.body());
    }
}
