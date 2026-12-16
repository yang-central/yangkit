package org.yangcentral.yangkit.model.api.schema;

/** A failed read-only compilation never returns a partially bound schema. */
public final class SchemaCompilationException extends IllegalArgumentException {
    public enum Reason { INVALID_MODEL, UNSUPPORTED }

    private final Reason reason;

    public SchemaCompilationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
