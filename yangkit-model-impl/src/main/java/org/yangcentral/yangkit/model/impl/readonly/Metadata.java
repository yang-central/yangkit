package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.Length;
import org.yangcentral.yangkit.model.api.stmt.type.Pattern;
import org.yangcentral.yangkit.model.api.stmt.type.Range;

import java.math.BigInteger;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.TYPE;
import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Exactly one public role per wrapper, including the marker interfaces used by codecs. */
final class Metadata {
    private Metadata() {}

    static StatementView create(Declaration d, StatementView parent) {
        switch (d.kind) {
            case WHEN: return new SiblingWhen(d, parent);
            case ENUM: return new EnumValues.Member(d, parent);
            case VALUE: return new EnumValues.Number(d, parent);
            case MINELEMENTS: return new MinView(d, parent);
            case MAXELEMENTS: return new MaxView(d, parent);
            case ORDEREDBY: return new OrderView(d, parent);
            case ARGUMENT: return new ArgumentView(d, parent);
            case YINELEMENT: return new YinView(d, parent);
            case REVISIONDATE: return new RevisionDateView(d, parent);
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

    private static final class MinView extends StatementView implements MinElements {
        MinView(Declaration d, StatementView p) { super(d, p); }
        public Integer getValue() { return Integer.valueOf(getArgStr()); }
    }
    private static final class MaxView extends StatementView implements MaxElements {
        MaxView(Declaration d, StatementView p) { super(d, p); }
        public boolean isUnbounded() { return "unbounded".equals(getArgStr()); }
        public Integer getValue() { return isUnbounded() ? null : Integer.valueOf(getArgStr()); }
    }
    private static final class OrderView extends StatementView implements OrderedBy {
        OrderView(Declaration d, StatementView p) { super(d, p); }
        public OrderBy getOrderedBy() { return OrderBy.getOrderBy(getArgStr()); }
    }
    private static final class RevisionDateView extends StatementView implements RevisionDate {
        RevisionDateView(Declaration d, StatementView p) { super(d, p); }
    }
    private static final class YinView extends StatementView implements YinElement {
        YinView(Declaration d, StatementView p) { super(d, p); }
        public boolean value() { return Boolean.parseBoolean(getArgStr()); }
    }
    private static final class ArgumentView extends StatementView implements Argument {
        ArgumentView(Declaration d, StatementView p) { super(d, p); }
        public YinElement getYinElement() { return (YinElement) field(Declaration.YIN_FALSE.kind); }
        public boolean isYinElement() { return getYinElement() != null && getYinElement().value(); }
        public List<YangStatement> getEffectiveSubStatements() {
            List<YangStatement> result = new ArrayList<>();
            result.add(effective(Declaration.YIN_FALSE));
            result.addAll(getUnknowns());
            return Collections.unmodifiableList(result);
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
            switch (owner.declaration.find(TYPE).argument) {
                case "boolean": return Boolean.valueOf(getArgStr());
                case "uint32": return uint32(declaration);
                default: return getArgStr();
            }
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
            switch (getArgStr()) {
                case "boolean": return BOOLEAN;
                case "string": return STRING;
                case "uint32": return UINT32;
                case "enumeration": return new EnumValues(this);
                default: throw new IllegalStateException(getArgStr());
            }
        }
        public List<YangStatement> getEffectiveSubStatements() {
            if (declaration.enumValues == null) return super.getEffectiveSubStatements();
            List<YangStatement> result = new ArrayList<>(new EnumValues(this).getEnums());
            result.addAll(getUnknowns());
            return Collections.unmodifiableList(result);
        }
    }

    static Long uint32(Declaration d) {
        try {
            Long number = Long.valueOf(d.argument);
            if (UINT32.evaluate(number)) return number;
        } catch (NumberFormatException ignored) {
            // Report lexical and range errors at the default statement.
        }
        throw DeclarationContext.invalid("Invalid uint32 default at " + d.position);
    }

    private static final UInt32 UINT32 = new UInt32() {
        public Typedef getDerived() { return null; }
        public boolean evaluate(Long value) { return value != null && value >= MIN && value <= MAX; }
        public Long getMax() { return MAX; }
        public Long getMin() { return MIN; }
        public Range getRange() { return null; }
        public Range getEffectiveRange() { return null; }
        public ValidatorResult setRange(Range range) { throw readOnly(); }
    };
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
