package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.stmt.*;
import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

final class LeafListView extends DataView implements LeafList {
    LeafListView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
    public Type getType() { return (Type) field(TYPE); }
    public Units getUnits() { return (Units) field(UNITS); }
    public ValidatorResult setType(Type type) { throw readOnly(); }
    public void setUnits(Units units) { throw readOnly(); }
    public MinElements getMinElements() { return (MinElements) field(MINELEMENTS); }
    public MaxElements getMaxElements() { return (MaxElements) field(MAXELEMENTS); }
    public OrderedBy getOrderedBy() { return (OrderedBy) field(ORDEREDBY); }
    public void setMinElements(MinElements min) { throw readOnly(); }
    public void setMaxElements(MaxElements max) { throw readOnly(); }
    public boolean isMandatory() { return getMinElements() != null && getMinElements().getValue() > 0; }
    public boolean hasDefault() { return find(DEFAULT) != null; }
    public List<Default> getDefaults() {
        List<Default> values = new ArrayList<>();
        for (Declaration d : declaration.children) if (d.kind == DEFAULT) values.add((Default) child(d));
        return Collections.unmodifiableList(values);
    }
    public List<Default> getEffectiveDefaults() {
        if (hasDefault() || isMandatory()) return getDefaults();
        Default value = ((TypeView) getType()).inheritedDefault(this);
        return value == null ? Collections.emptyList() : Collections.singletonList(value);
    }
    public Default getDefault(String arg) {
        for (Default value : getDefaults()) if (value.getArgStr().equals(arg)) return value;
        return null;
    }
    public void setDefaults(List<Default> values) { throw readOnly(); }
    public ValidatorResult addDefault(Default value) { throw readOnly(); }
    public ValidatorResult updateDefault(Default value) { throw readOnly(); }
    public void removeDefault(String value) { throw readOnly(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> values = new ArrayList<>(getEffectiveDefaults());
        values.add(effective(Declaration.MIN_ZERO));
        values.add(effective(Declaration.MAX_UNBOUNDED));
        values.add(effective(Declaration.SYSTEM));
        ((TypeView) getType()).appendTo(values, getUnits());
        appendMetadata(values);
        return Collections.unmodifiableList(values);
    }
}
