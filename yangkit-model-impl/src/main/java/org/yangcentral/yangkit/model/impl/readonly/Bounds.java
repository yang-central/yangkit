package org.yangcentral.yangkit.model.impl.readonly;

import org.apache.xerces.impl.xpath.regex.RegularExpression;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.*;

import java.math.BigInteger;
import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;
import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Only immutable expression content is shared. Constraint statements point back to their own type. */
final class Bounds {
    private Bounds() {}

    static final class Regex {
        private final RegularExpression xml;
        final java.util.regex.Pattern javaPattern;
        Regex(Declaration d) {
            try { xml = new RegularExpression(d.argument, "X"); }
            catch (RuntimeException e) { throw invalid("Invalid pattern at " + d.position); }
            java.util.regex.Pattern compiled;
            try {
                compiled = java.util.regex.Pattern.compile(d.argument.replace("\\p{IsBasicLatin}", "\\p{InBasicLatin}")
                        .replace("\\p{IsLatin-1Supplement}", "\\p{InLatin-1Supplement}"));
            } catch (java.util.regex.PatternSyntaxException e) { compiled = null; }
            javaPattern = compiled;
        }
    }
    static final class PatternView extends ConstraintView implements Pattern {
        PatternView(Declaration d, StatementView parent) { super(d, parent); }
        public java.util.regex.Pattern getPattern() { return declaration.regex.javaPattern; }
        public boolean matches(String text) { return declaration.regex.xml.matches(text); }
        public Modifier getModifier() { return null; }
    }
    static final class Text implements YangString {
        private final TypeView type;
        Text(TypeView type) { this.type = type; }
        public Typedef getDerived() { return type.getDerived(); }
        public Length getLength() { return (Length) type.field(LENGTH); }
        public Length getEffectiveLength() {
            for (TypeView t = type; t != null; t = t.getBaseType()) {
                if (t.find(LENGTH) != null) return (Length) t.field(LENGTH);
            }
            return null;
        }
        public BigInteger getMinLength() {
            Length length = getEffectiveLength();
            return length == null ? MIN_LENGTH : (BigInteger) length.getMin();
        }
        public BigInteger getMaxLength() {
            Length length = getEffectiveLength();
            return length == null ? MAX_LENGTH : (BigInteger) length.getMax();
        }
        public List<Pattern> getPatterns() {
            List<Pattern> result = new ArrayList<>();
            for (Declaration d : type.declaration.children) if (d.kind == PATTERN) result.add(new PatternView(d, type));
            return Collections.unmodifiableList(result);
        }
        public List<Pattern> getEffectivePatterns() {
            List<Pattern> result = new ArrayList<>(getPatterns());
            if (type.isDerivedType()) result.addAll(((YangString) type.getBaseType().getRestriction()).getEffectivePatterns());
            return Collections.unmodifiableList(result);
        }
        public ValidatorResult setLength(Length length) { throw readOnly(); }
        public boolean evaluate(String text) {
            if (text == null) return false;
            Length length = getEffectiveLength();
            if (length != null && !length.evaluate(BigInteger.valueOf(text.codePointCount(0, text.length())))) return false;
            for (Pattern pattern : getEffectivePatterns()) if (!pattern.matches(text)) return false;
            return true;
        }
    }

    static YangInteger<?> integer(TypeView type, String name) {
        switch (name) {
            case "int8": return new Int8Value(type);
            case "int16": return new Int16Value(type);
            case "int32": return new Int32Value(type);
            case "int64": return new Int64Value(type);
            case "uint8": return new UInt8Value(type);
            case "uint16": return new UInt16Value(type);
            case "uint32": return new UInt32Value(type);
            case "uint64": return new UInt64Value(type);
            default: throw invalid("Invalid integer type " + name);
        }
    }

    private abstract static class Numeric<N extends Comparable<N>> implements YangInteger<N> {
        final TypeView type;
        final N low;
        final N high;
        Numeric(TypeView type, N low, N high) { this.type = type; this.low = low; this.high = high; }
        public Range getRange() { return (Range) type.field(RANGE); }
        public Range getEffectiveRange() {
            for (TypeView t = type; t != null; t = t.getBaseType()) {
                if (t.find(RANGE) != null) return (Range) t.field(RANGE);
            }
            return null;
        }
        public Typedef getDerived() { return type.getDerived(); }
        public ValidatorResult setRange(Range r) { throw readOnly(); }
        @SuppressWarnings("unchecked")
        public N getMin() { Range r = getEffectiveRange(); return r == null ? low : (N) r.getMin(); }
        @SuppressWarnings("unchecked")
        public N getMax() { Range r = getEffectiveRange(); return r == null ? high : (N) r.getMax(); }
        public boolean evaluate(N n) {
            if (n == null || n.compareTo(low) < 0 || n.compareTo(high) > 0) return false;
            Range range = getEffectiveRange();
            return range == null || range.evaluate(n);
        }
    }
    private static final class Int8Value extends Numeric<Byte> implements Int8 {
        Int8Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class Int16Value extends Numeric<Short> implements Int16 {
        Int16Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class Int32Value extends Numeric<Integer> implements Int32 {
        Int32Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class Int64Value extends Numeric<Long> implements Int64 {
        Int64Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class UInt8Value extends Numeric<Short> implements UInt8 {
        UInt8Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class UInt16Value extends Numeric<Integer> implements UInt16 {
        UInt16Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class UInt32Value extends Numeric<Long> implements UInt32 {
        UInt32Value(TypeView type) { super(type, MIN, MAX); }
    }
    private static final class UInt64Value extends Numeric<BigInteger> implements UInt64 {
        UInt64Value(TypeView type) { super(type, MIN, MAX); }
    }

    static final class LengthView extends Sections implements Length {
        LengthView(Declaration d, StatementView parent) { super(d, parent); }
    }
    static final class RangeView extends Sections implements Range {
        RangeView(Declaration d, StatementView parent) { super(d, parent); }
    }

    private abstract static class Sections extends ConstraintView implements SectionExpression {
        private final List<Section> sections;
        Sections(Declaration d, StatementView parent) {
            super(d, parent);
            TypeView t = (TypeView) parent;
            TypeView base = t.isDerivedType() ? t.getBaseType() : t;
            Comparable min, max;
            if (d.kind == LENGTH) {
                YangString text = t.isDerivedType() ? (YangString) base.getRestriction() : Metadata.STRING;
                min = text.getMinLength();
                max = text.getMaxLength();
            } else {
                Numeric<?> number = (Numeric<?>) integer(base, t.getBuiltinType().getArgStr());
                min = t.isDerivedType() ? number.getMin() : number.low;
                max = t.isDerivedType() ? number.getMax() : number.high;
            }
            sections = parse(d, min, max);
            if (t.isDerivedType()) {
                SectionExpression inherited = d.kind == LENGTH
                        ? ((YangString) base.getRestriction()).getEffectiveLength()
                        : ((YangInteger<?>) base.getRestriction()).getEffectiveRange();
                if (inherited != null && !isSubSet(inherited)) throw invalid("Interval outside base type at " + getElementPosition());
            }
        }

        @SuppressWarnings("unchecked")
        private List<Section> parse(Declaration d, Comparable min, Comparable max) {
            List<Section> result = new ArrayList<>();
            try {
                for (String part : d.argument.split("\\|", -1)) {
                    String[] ends = part.split("\\.\\.", -1);
                    Comparable lo = value(ends[0].trim(), min, max);
                    Comparable hi = ends.length == 1 ? lo : value(ends[1].trim(), min, max);
                    if (ends.length > 2 || lo.compareTo(hi) > 0 || min.compareTo(lo) > 0 || max.compareTo(hi) < 0
                            || (!result.isEmpty() && result.get(result.size() - 1).getMax().compareTo(lo) >= 0)) {
                        throw new IllegalArgumentException();
                    }
                    result.add(new Section(hi, lo));
                }
            } catch (IllegalArgumentException e) { throw invalid("Invalid interval at " + getElementPosition()); }
            return Collections.unmodifiableList(result);
        }
        private static Comparable value(String text, Comparable min, Comparable max) {
            if ("min".equals(text)) return min;
            if ("max".equals(text)) return max;
            if (min instanceof Byte) return Byte.valueOf(text);
            if (min instanceof Short) return Short.valueOf(text);
            if (min instanceof Integer) return Integer.valueOf(text);
            if (min instanceof Long) return Long.valueOf(text);
            return new BigInteger(text);
        }
        public List<Section> getSections() { return sections; }
        public boolean evaluate(Comparable value) {
            for (Section section : sections) if (section.evaluate(value)) return true;
            return false;
        }
        public Comparable getMin() { return sections.get(0).getMin(); }
        public Comparable getMax() { return sections.get(sections.size() - 1).getMax(); }
        public boolean isSubSet(SectionExpression other) {
            for (Section s : sections) {
                if (other.getSections().stream().noneMatch(s::isSubSection)) return false;
            }
            return true;
        }
        public void setBound(Comparable high, Comparable low) { throw readOnly(); }
    }
}
