package edu.usc.compass.notifications;

import edu.usc.compass.common.Rules;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.common.jobs.Job;
import edu.usc.compass.notifications.dao.EmailQueueDao;
import edu.usc.compass.notifications.model.NotificationModels.QueuedEmail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Background sender for email_queue. Owner: Raegen. Tests: Stress 6.
 * Each run: claim a batch of PENDING rows whose next_attempt_at has passed (UPDATE ... SET status='SENDING'
 * ... FOR UPDATE SKIP LOCKED so overlapping runs never send twice), send each via Mailer, then mark SENT,
 * or on failure increment attempts and either reschedule (backoff) or mark FAILED after Rules.MAX_EMAIL_ATTEMPTS.
 */
public class EmailSenderJob implements Job {

    private static final Logger log = LoggerFactory.getLogger(EmailSenderJob.class);

    /** Small enough that a whole batch of timed-out sends finishes within Rules.EMAIL_CLAIM_LEASE. */
    static final int BATCH_SIZE = 10;
    private static final int ERROR_LIMIT = 500;

    private final Database db;
    private final EmailQueueDao emailQueueDao;
    private final Mailer mailer;
    private final Clock clock;

    public EmailSenderJob(Database db, EmailQueueDao emailQueueDao, Mailer mailer, Clock clock) {
        this.db = db;
        this.emailQueueDao = emailQueueDao;
        this.mailer = mailer;
        this.clock = clock;
    }

    @Override
    public String name() {
        return "email-sender";
    }

    @Override
    public Duration interval() {
        return Duration.ofSeconds(30);
    }

    @Override
    public void run() {
        // The claim commits before any send, so no row lock or connection is held while talking to SMTP.
        List<QueuedEmail> batch = db.inTransaction(c -> emailQueueDao.claimDue(c, Instant.now(clock), BATCH_SIZE));
        for (QueuedEmail email : batch) {
            if (Thread.currentThread().isInterrupted()) {
                return;   // shutting down; unsent rows are claimed again after the lease
            }
            deliver(email);
        }
    }

    private void deliver(QueuedEmail email) {
        try {
            mailer.send(email.toEmail(), email.subject(), email.bodyText());
        } catch (Exception e) {
            recordFailure(email, e);
            return;
        }
        db.inTransaction(c -> {
            emailQueueDao.markSent(c, email.emailId(), Instant.now(clock));
            return null;
        });
    }

    private void recordFailure(QueuedEmail email, Exception error) {
        int attempt = email.attempts() + 1;
        boolean giveUp = attempt >= Rules.MAX_EMAIL_ATTEMPTS;
        Instant nextAttemptAt = giveUp ? null
                : Instant.now(clock).plus(Rules.EMAIL_RETRY_DELAY.multipliedBy((long) Math.pow(5, attempt - 1)));
        log.warn("Email {} failed on attempt {} of {}{}: {}", email.emailId(), attempt, Rules.MAX_EMAIL_ATTEMPTS,
                giveUp ? "; giving up" : "", error.toString());
        db.inTransaction(c -> {
            emailQueueDao.markFailed(c, email.emailId(), Text.truncate(error.toString(), ERROR_LIMIT),
                    nextAttemptAt, giveUp);
            return null;
        });
    }
}
