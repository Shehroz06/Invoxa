package docagent.notify;

import docagent.google.GmailClient;

import java.util.Objects;

/**
 * Sends notifications as plain-text emails through the Gmail API (scope gmail.send only).
 */
public final class EmailNotificationService implements NotificationService {

    private final GmailClient gmail;
    private final String to;

    /**
     * @param gmail Gmail client authorized with gmail.send; not null
     * @param to    recipient address; must look like an email address
     */
    public EmailNotificationService(GmailClient gmail, String to) {
        this.gmail = Objects.requireNonNull(gmail, "gmail");
        if (to == null || !to.matches("[^@\\s,;<>]+@[^@\\s,;<>]+\\.[^@\\s,;<>]+")) {
            throw new IllegalArgumentException("DOCAGENT_NOTIFY_EMAIL_TO is not a valid email address");
        }
        this.to = to;
    }

    @Override
    public String channel() {
        return "gmail";
    }

    @Override
    public void deliver(Notification n) throws Exception {
        String prefix = n.priority() == Notification.Priority.HIGH ? "[URGENT] " : "";
        gmail.send(to, prefix + "[DocAgent] " + n.subject(), n.body()
                + "\n\n--\nSent automatically by the document agent. It never approves or pays anything;"
                + " please act in the review queue.");
    }
}
