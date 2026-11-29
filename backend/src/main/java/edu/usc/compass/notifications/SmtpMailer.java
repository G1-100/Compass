package edu.usc.compass.notifications;

import edu.usc.compass.common.AppConfig;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.util.Properties;

/**
 * Sends email over SMTP with Jakarta Mail (org.eclipse.angus:angus-mail is in pom.xml).
 * Locally point SMTP_HOST/SMTP_PORT at Mailpit (localhost:1025) and view mail at http://localhost:8025.
 * Port 465 uses TLS from the first byte; other ports use STARTTLS, which is mandatory when signing in.
 * Owner: Raegen.
 */
public class SmtpMailer implements Mailer {

    private static final int IMPLICIT_TLS_PORT = 465;
    private static final String TIMEOUT_MILLIS = "10000";

    private final AppConfig config;

    public SmtpMailer(AppConfig config) {
        this.config = config;
    }

    /** Build a jakarta.mail.Session from config (host, port, auth if username set, STARTTLS), then Transport.send. */
    @Override
    public void send(String toEmail, String subject, String body) throws Exception {
        MimeMessage message = new MimeMessage(session());
        message.setFrom(new InternetAddress(config.emailFrom()));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(toEmail, true));
        message.setSubject(Text.singleLine(subject), "UTF-8");
        message.setText(body, "UTF-8");
        Transport.send(message);
    }

    Session session() {
        boolean signIn = config.smtpUsername() != null && !config.smtpUsername().isBlank();
        Properties properties = new Properties();
        properties.put("mail.smtp.host", config.smtpHost());
        properties.put("mail.smtp.port", String.valueOf(config.smtpPort()));
        properties.put("mail.smtp.auth", String.valueOf(signIn));
        properties.put("mail.smtp.connectiontimeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.timeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.writetimeout", TIMEOUT_MILLIS);
        properties.put("mail.smtp.ssl.checkserveridentity", "true");
        if (config.smtpPort() == IMPLICIT_TLS_PORT) {
            properties.put("mail.smtp.ssl.enable", "true");
        } else {
            properties.put("mail.smtp.starttls.enable", "true");
            properties.put("mail.smtp.starttls.required", String.valueOf(signIn));
        }
        if (!signIn) {
            return Session.getInstance(properties);
        }
        return Session.getInstance(properties, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(config.smtpUsername(), config.smtpPassword());
            }
        });
    }
}
