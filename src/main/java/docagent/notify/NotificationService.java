package docagent.notify;

/**
 * A channel that delivers {@link Notification}s (email, console, chat, ...). Implementations may
 * fail; {@link NotificationCenter} catches every failure so processing never stops because of a
 * notification.
 */
public interface NotificationService {

    /** @return channel name for the audit trail, e.g. "gmail" */
    String channel();

    /**
     * Delivers one notification.
     *
     * @param n the notification; not null
     * @throws Exception if delivery failed
     */
    void deliver(Notification n) throws Exception;

    /** @return a channel that delivers nothing; the audit entry is the only record */
    static NotificationService auditOnly() {
        return new NotificationService() {
            @Override
            public String channel() {
                return "audit-only";
            }

            @Override
            public void deliver(Notification n) {
            }
        };
    }
}
