package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.base.YangStatementLocation;
import org.yangcentral.yangkit.model.api.codec.YangCodecException;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.restriction.Enumeration;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.*;
import org.yangcentral.yangkit.model.impl.codec.StringValueCodecFactory;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

final class TypedefView extends EntityView implements Typedef {
    private final List<YangStatement> references = new ArrayList<>();

    TypedefView(Declaration d, ModuleView parent) { super(d, parent); }
    public Type getType() { return (Type) field(TYPE); }
    public Units getUnits() { return (Units) field(UNITS); }
    public Default getDefault() { return (Default) field(DEFAULT); }
    public Default getEffectiveDefault() {
        return getDefault() != null ? getDefault() : ((TypeView) getType()).inheritedDefault(this);
    }
    void record(Type reference) { references.add(reference); }
    public List<YangStatement> getReferencedBy() { return Collections.unmodifiableList(references); }
    public void addReference(YangStatement reference) { throw readOnly(); }
    public void delReference(YangStatement reference) { throw readOnly(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        result.add(getType());
        if (getUnits() != null) result.add(getUnits());
        if (getDefault() != null) result.add(getDefault());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

/** The declaration supplies the lexical module. A derived type also carries the
 * typed node on which relative paths and inherited defaults must be evaluated. */
final class TypeView extends StatementView implements Type {
    final TypedDataNode site;

    TypeView(Declaration d, StatementView parent) {
        this(d, parent, parent instanceof TypeView ? ((TypeView) parent).site
                : parent instanceof TypedDataNode ? (TypedDataNode) parent : null);
    }
    private TypeView(Declaration d, StatementView parent, TypedDataNode site) {
        super(d, parent);
        this.site = site;
    }
    static boolean supports(String name) {
        switch (name) {
            case "string": case "boolean": case "enumeration": case "leafref": case "union":
            case "uint8": case "uint16": case "uint32": case "uint64":
            case "int8": case "int16": case "int32": case "int64": return true;
            default: return false;
        }
    }
    @Override public Position getElementPosition() {
        // Clones have a statement path in the defining module. clonedBy()
        // still exposes the declaration's original filename and coordinates.
        if (site != null && site.clonedBy() != null && clonedBy() != null) {
            ModuleView source = module();
            return new Position(source.getArgStr() + "@" + source.getCurRevisionDate().orElse(""),
                    new YangStatementLocation(this));
        }
        return super.getElementPosition();
    }
    @Override ModuleView effectiveModule() {
        return site == null ? super.effectiveModule() : ((StatementView) site).effectiveModule();
    }
    public boolean isDerivedType() { return !supports(getArgStr()); }
    public TypedefView getDerived() {
        if (!isDerivedType()) return null;
        String name = getArgStr();
        TypedefView typedef = module().resolve(name, null).typedefs.get(name.substring(name.indexOf(':') + 1));
        if (typedef == null) throw invalid("Unknown typedef " + name + " at " + getElementPosition());
        return typedef;
    }
    public TypeView getBaseType() {
        TypedefView derived = getDerived();
        return derived == null ? null : new TypeView(derived.find(TYPE), derived, site);
    }
    public TypeView getBuiltinType() {
        TypeView current = this;
        while (current.isDerivedType()) current = current.getBaseType();
        return current;
    }
    public YangStatement getReferenceStatement() { return getDerived(); }
    void appendTo(List<YangStatement> result, Units units) {
        result.add(this);
        for (TypeView t = this; units == null && t.isDerivedType(); t = t.getBaseType()) {
            units = t.getDerived().getUnits();
        }
        if (units != null) result.add(units);
    }

    Default inheritedDefault(StatementView target) {
        for (TypeView t = this; t.isDerivedType(); t = t.getBaseType()) {
            Declaration d = t.getDerived().find(DEFAULT);
            if (d != null) return (Default) Metadata.create(d, target);
        }
        return null;
    }

    void checkRestrictions(Restriction<?> restriction) {
        if (isDerivedType() && find(ENUM) != null) {
            if (!(restriction instanceof Enumeration) || !"1.1".equals(module().getEffectiveYangVersion())) {
                throw invalid("Invalid enumeration restriction at " + getElementPosition());
            }
            Enumeration base = (Enumeration) restriction;
            Set<String> names = new HashSet<>();
            for (Declaration member : declaration.children) {
                if (member.kind != ENUM) continue;
                Integer number = base.getEnumActualValue(member.argument);
                Declaration explicit = member.find(VALUE);
                try {
                    if (!names.add(member.argument) || number == null
                            || explicit != null && !number.equals(Integer.valueOf(explicit.argument))) {
                        throw invalid("Invalid derived enum at " + positionOf(member));
                    }
                } catch (NumberFormatException e) {
                    throw invalid("Invalid derived enum value at " + positionOf(member));
                }
            }
            throw DeclarationContext.unsupported("Derived enumeration subset at " + getElementPosition());
        }
        if (find(RANGE) != null) {
            if (!(restriction instanceof YangInteger)) throw invalid("Unexpected range at " + getElementPosition());
            ((YangInteger<?>) restriction).getRange();
        }
        if (find(LENGTH) != null || find(PATTERN) != null) {
            if (!(restriction instanceof YangString)) throw invalid("Expected string at " + getElementPosition());
            ((YangString) restriction).getLength();
        }
        if (find(REQUIREINSTANCE) != null && !(restriction instanceof LeafRef)
                || find(PATH) != null && (isDerivedType() || !(restriction instanceof LeafRef))
                || find(TYPE) != null && (isDerivedType() || !(restriction instanceof Union))) {
            throw invalid("Unexpected type restriction at " + getElementPosition());
        }
    }

    public Restriction<?> getRestriction() {
        String name = getBuiltinType().getArgStr();
        switch (name) {
            case "boolean": return isDerivedType() ? new BooleanValue(this) : Metadata.BOOLEAN;
            case "string": return !isDerivedType() && find(LENGTH) == null && find(PATTERN) == null
                    ? Metadata.STRING : new Bounds.Text(this);
            case "enumeration": return new EnumValues(this);
            case "union": return new Members(this);
            case "leafref": return new ReferenceValue(this);
            default: return Bounds.integer(this, name);
        }
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        Restriction<?> r = getRestriction();
        if (r instanceof Enumeration) result.addAll(((Enumeration) r).getEffectiveEnums());
        if (r instanceof Union) result.addAll(((Union) r).getActualTypes());
        if (r instanceof LeafRef) {
            result.add(((LeafRef) r).getEffectivePath());
            result.add(((LeafRef) r).getEffectiveRequireInstance());
        }
        if (r instanceof YangInteger) {
            Range range = ((YangInteger<?>) r).getEffectiveRange();
            if (range != null) result.add(range);
        }
        if (r instanceof YangString) {
            Length length = ((YangString) r).getEffectiveLength();
            if (length != null) result.add(length);
            result.addAll(((YangString) r).getEffectivePatterns());
        }
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }

    static Object decode(StatementView owner, String text) {
        if (owner instanceof ChangeView) {
            SchemaNode target = owner instanceof RefineView ? ((RefineView) owner).getTarget() : ((DeviateView) owner).getTarget();
            if (!(target instanceof TypedDataNode)) return text;
            owner = (StatementView) target;
        }
        if (owner instanceof Choice) return text;
        Type type = (Type) owner.field(TYPE);
        try {
            return decode(type.getRestriction(), text);
        } catch (YangCodecException | IllegalArgumentException e) {
            throw invalid("Invalid default for " + type.getArgStr() + " at " + owner.getElementPosition());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object decode(Restriction restriction, String text) throws YangCodecException {
        if (restriction instanceof LeafRef) {
            TypedDataNode target = ((LeafRef) restriction).getReferencedNode();
            return target == null ? text : decode(target.getType().getRestriction(), text);
        }
        if (restriction instanceof Union) {
            for (Type member : ((Union) restriction).getActualTypes()) {
                try { return decode(member.getRestriction(), text); }
                catch (YangCodecException | IllegalArgumentException ignored) { /* try the next branch */ }
            }
            throw new IllegalArgumentException("No matching union member");
        }
        if (restriction instanceof YangBoolean && !"true".equals(text) && !"false".equals(text)) {
            throw new IllegalArgumentException("Invalid boolean");
        }
        return StringValueCodecFactory.getInstance().getStringValueCodec(restriction).deserialize(restriction, text);
    }

    private static final class BooleanValue implements YangBoolean {
        private final TypeView type;
        BooleanValue(TypeView type) { this.type = type; }
        public Typedef getDerived() { return type.getDerived(); }
        public boolean evaluate(Boolean value) { return value != null; }
    }

    private static final class Members implements Union {
        private final TypeView type;
        Members(TypeView type) { this.type = type; }
        public Typedef getDerived() { return type.getDerived(); }
        public List<Type> getTypes() {
            List<Type> members = new ArrayList<>();
            for (Declaration d : type.declaration.children) {
                if (d.kind == TYPE) members.add(new TypeView(d, type));
            }
            return Collections.unmodifiableList(members);
        }
        public List<Type> getActualTypes() {
            return type.isDerivedType() ? new Members(type.getBuiltinType()).getTypes() : getTypes();
        }
        public boolean evaluate(Object value) {
            for (Type t : getActualTypes()) if (accepts(t.getRestriction(), value)) return true;
            return false;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean accepts(Restriction restriction, Object value) {
        try { return restriction.evaluate(value); }
        catch (ClassCastException ignored) { return false; }
    }
}
