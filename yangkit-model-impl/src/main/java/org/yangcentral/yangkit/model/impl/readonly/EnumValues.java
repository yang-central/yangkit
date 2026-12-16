package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.restriction.Enumeration;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.Value;
import org.yangcentral.yangkit.model.api.stmt.type.YangEnum;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

/** Numeric values are declaration data. The public member views belong to the mounted type. */
final class EnumValues implements Enumeration {
    static final class Table {
        final Map<String, Integer> numbers;
        final int highest;

        Table(Declaration type) {
            Map<String, Integer> values = new LinkedHashMap<>();
            Set<Integer> assigned = new HashSet<>();
            int max = Integer.MIN_VALUE;
            for (Declaration member : type.children) {
                if (member.kind != ENUM) continue;
                Declaration explicit = member.find(VALUE);
                int number;
                try {
                    number = explicit == null ? (values.isEmpty() ? 0 : Math.addExact(max, 1))
                            : Integer.parseInt(explicit.argument);
                } catch (ArithmeticException | NumberFormatException e) {
                    throw invalid("Invalid enumeration value at " + member.position);
                }
                if (!assigned.add(number) || values.put(member.argument, number) != null) {
                    throw invalid("Duplicate enum name or value at " + member.position);
                }
                max = Math.max(max, number);
            }
            if (values.isEmpty()) throw invalid("Missing enum at " + type.position);
            numbers = Collections.unmodifiableMap(values);
            highest = max;
        }
    }

    private final TypeView type;
    private final Typedef derived;
    EnumValues(TypeView origin) {
        type = origin.getBuiltinType();
        derived = origin.getDerived();
    }
    public Typedef getDerived() { return derived; }
    public Integer getHighestValue() { return type.declaration.enumValues.highest; }
    public Integer getEnumActualValue(String name) { return type.declaration.enumValues.numbers.get(name); }
    public boolean evaluate(String value) { return getEnumActualValue(value) != null; }
    public List<YangEnum> getEnums() { return derived == null ? getEffectiveEnums() : Collections.emptyList(); }
    public List<YangEnum> getEffectiveEnums() {
        List<YangEnum> result = new ArrayList<>();
        for (Declaration child : type.declaration.children) {
            if (child.kind == ENUM) result.add(new Member(child, type));
        }
        return Collections.unmodifiableList(result);
    }


    static final class Member extends EntityView implements YangEnum {
        Member(Declaration d, StatementView parent) { super(d, parent); }
        public Value getValue() { return (Value) field(VALUE); }
        public List<IfFeature> getIfFeatures() { return Collections.emptyList(); }
        public IfFeature getIfFeature(String name) { return null; }
        public boolean evaluateFeatures() { return true; }
        public ValidatorResult addIfFeature(IfFeature feature) { throw readOnly(); }
        public IfFeature removeIfFeature(String name) { throw readOnly(); }
        public void setIfFeatures(List<IfFeature> features) { throw readOnly(); }
        public List<YangStatement> getEffectiveSubStatements() {
            List<YangStatement> result = new ArrayList<>();
            Value value = getValue();
            if (value == null && owner instanceof TypeView) {
                Integer number = owner.declaration.enumValues.numbers.get(getArgStr());
                value = new Number(Declaration.implicit(VALUE, number.toString()), this);
            }
            if (value != null) result.add(value);
            appendMetadata(result);
            return Collections.unmodifiableList(result);
        }
    }

    static final class Number extends StatementView implements Value {
        Number(Declaration d, StatementView owner) { super(d, owner); }
        public int getValue() { return Integer.parseInt(getArgStr()); }
    }
}
