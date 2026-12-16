package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.Length;
import org.yangcentral.yangkit.model.api.stmt.type.Pattern;

import java.math.BigInteger;
import java.net.URI;
import java.util.Collections;
import java.util.List;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.TYPE;
import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Exactly one public role per wrapper, including the marker interfaces used by codecs. */
final class Metadata {
    private Metadata() {}

    static StatementView create(Declaration d, StatementView parent) {
        switch (d.kind) {
            case NAMESPACE: return new NamespaceView(d, parent);
            case PREFIX: return new PrefixView(d, parent);
            case YANGVERSION: return new VersionView(d, parent);
            case REVISION: return new RevisionView(d, parent);
            case ORGANIZATION: return new OrganizationView(d, parent);
            case CONTACT: return new ContactView(d, parent);
            case DESCRIPTION: return new DescriptionView(d, parent);
            case REFERENCE: return new ReferenceView(d, parent);
            case CONFIG: return new ConfigView(d, parent);
            case MANDATORY: return new MandatoryView(d, parent);
            case DEFAULT: return new DefaultView(d, parent);
            case STATUS: return new StatusView(d, parent);
            case UNITS: return new UnitsView(d, parent);
            case PRESENCE: return new PresenceView(d, parent);
            case TYPE: return new TypeView(d, parent);
            default: throw new IllegalStateException("No metadata view for " + d.kind);
        }
    }

    private static final class NamespaceView extends StatementView implements Namespace {
        NamespaceView(Declaration d, StatementView p) { super(d, p); }
        public URI getUri() { return module().binding.getUri(); }
    }
    private static final class PrefixView extends StatementView implements Prefix {
        PrefixView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class VersionView extends StatementView implements YangVersion {
        VersionView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class RevisionView extends DescribedView implements Revision {
        RevisionView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class OrganizationView extends StatementView implements Organization {
        OrganizationView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class ContactView extends StatementView implements Contact {
        ContactView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class DescriptionView extends StatementView implements Description {
        DescriptionView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class ReferenceView extends StatementView implements Reference {
        ReferenceView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class UnitsView extends StatementView implements Units {
        UnitsView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class PresenceView extends StatementView implements Presence {
        PresenceView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class ConfigView extends StatementView implements Config {
        ConfigView(Declaration d, StatementView p) { super(d, p); }
        public boolean isConfig() { return Boolean.parseBoolean(getArgStr()); }
    }
    private static final class MandatoryView extends StatementView implements Mandatory {
        MandatoryView(Declaration d, StatementView p) { super(d, p); }
        public boolean getValue() { return Boolean.parseBoolean(getArgStr()); }
    }
    private static final class StatusView extends StatementView implements StatusStmt {
        StatusView(Declaration d, StatementView p) { super(d, p); }
        public Status getStatus() { return Status.getStatus(getArgStr()); }
    }
    private static final class DefaultView extends StatementView implements Default {
        DefaultView(Declaration d, StatementView p) { super(d, p); }
        public Object getValue() {
            return "boolean".equals(owner.declaration.find(TYPE).argument)
                    ? Boolean.valueOf(getArgStr()) : getArgStr();
        }
        public void setValue(Object value) { throw readOnly(); }
    }

    private static final class TypeView extends StatementView implements Type {
        TypeView(Declaration d, StatementView p) { super(d, p); }
        public boolean isDerivedType() { return false; }
        public Typedef getDerived() { return null; }
        public Type getBuiltinType() { return this; }
        public Type getBaseType() { return null; }
        public YangStatement getReferenceStatement() { return null; }
        public Restriction<?> getRestriction() {
            return "boolean".equals(getArgStr()) ? BOOLEAN : STRING;
        }
    }

    private static final YangBoolean BOOLEAN = new YangBoolean() {
        public Typedef getDerived() { return null; }
        public boolean evaluate(Boolean value) { return true; }
    };
    private static final YangString STRING = new YangString() {
        public Typedef getDerived() { return null; }
        public boolean evaluate(String value) { return value != null; }
        public Length getLength() { return null; }
        public Length getEffectiveLength() { return null; }
        public List<Pattern> getPatterns() { return Collections.emptyList(); }
        public List<Pattern> getEffectivePatterns() { return Collections.emptyList(); }
        public BigInteger getMaxLength() { return MAX_LENGTH; }
        public BigInteger getMinLength() { return MIN_LENGTH; }
        public ValidatorResult setLength(Length length) { throw readOnly(); }
    };
}
