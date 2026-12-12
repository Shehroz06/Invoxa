package docagent.google;

import java.util.ArrayList;
import java.util.List;

/**
 * Least-privilege OAuth scopes: only what the enabled features need is requested.
 */
public final class GoogleScopes {

    /** Read mail and attachments; cannot send, delete or change anything. */
    public static final String GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly";
    /** Send notification emails only; cannot read the mailbox. */
    public static final String GMAIL_SEND = "https://www.googleapis.com/auth/gmail.send";
    /** Read Drive files the user can see; cannot change or delete them. */
    public static final String DRIVE_READONLY = "https://www.googleapis.com/auth/drive.readonly";

    private GoogleScopes() {
    }

    /**
     * @param gmail  Gmail trigger enabled
     * @param drive  Drive trigger enabled
     * @param notify email notifications enabled
     * @return the scopes to request, in a fixed order (empty if nothing is enabled)
     */
    public static List<String> forFeatures(boolean gmail, boolean drive, boolean notify) {
        List<String> s = new ArrayList<>();
        if (gmail) {
            s.add(GMAIL_READONLY);
        }
        if (notify) {
            s.add(GMAIL_SEND);
        }
        if (drive) {
            s.add(DRIVE_READONLY);
        }
        return List.copyOf(s);
    }
}
