package docagent.dsl.ast;

import java.util.Objects;

/**
 * What a rule does when its condition is true. Each action is an immutable record.
 */
public sealed interface Action {

    /** @param message why the document needs a human reviewer */
    record Escalate(String message) implements Action {
        /** Checks the message is present. */
        public Escalate {
            Objects.requireNonNull(message);
        }
    }

    /** @param message a warning that does not by itself stop approval */
    record Flag(String message) implements Action {
        /** Checks the message is present. */
        public Flag {
            Objects.requireNonNull(message);
        }
    }

    /** @param message why the document is rejected outright */
    record Reject(String message) implements Action {
        /** Checks the message is present. */
        public Reject {
            Objects.requireNonNull(message);
        }
    }

    /** @param message optional note recorded with the approval; "" if none */
    record Accept(String message) implements Action {
        /** Checks the message is present. */
        public Accept {
            Objects.requireNonNull(message);
        }
    }

    /**
     * Ask the agent to run another extraction tool for a field.
     *
     * @param field the field to re-extract
     * @param tool  the tool to use
     */
    record Retry(String field, String tool) implements Action {
        /** Checks both names are present. */
        public Retry {
            Objects.requireNonNull(field);
            Objects.requireNonNull(tool);
        }
    }

    /**
     * Compute a derived value.
     *
     * @param target name of the derived value
     * @param expr   expression to evaluate
     */
    record SetVar(String target, Expr expr) implements Action {
        /** Checks both parts are present. */
        public SetVar {
            Objects.requireNonNull(target);
            Objects.requireNonNull(expr);
        }
    }

    /** @param message an informational message for the audit trail */
    record Log(String message) implements Action {
        /** Checks the message is present. */
        public Log {
            Objects.requireNonNull(message);
        }
    }
}
