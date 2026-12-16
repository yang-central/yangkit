package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

final class ListView extends CompositeView implements YangList {
    private final KeyView key;
    private final List<Unique> uniques;

    ListView(Declaration d, StatementView owner, ListView original) {
        super(d, owner, original);
        Declaration k = d.find(KEY);
        key = k == null ? null : new KeyView(k, this);
        if (scope() == null && isConfig() && key == null) throw invalid("Missing key at " + getSchemaPath());
        List<Unique> constraints = new ArrayList<>();
        for (Declaration child : d.children) {
            if (child.kind == UNIQUE) constraints.add(new UniqueView(child, this));
        }
        uniques = Collections.unmodifiableList(constraints);
        MinElements min = getMinElements();
        MaxElements max = getMaxElements();
        if (min != null && max != null && !max.isUnbounded() && min.getValue() > max.getValue()) {
            throw invalid("min-elements exceeds max-elements at " + d.position);
        }
    }

    @Override
    StatementView child(Declaration d) {
        if (d.kind == KEY) return key;
        if (d.kind == UNIQUE) {
            for (Unique item : uniques) if (((UniqueView) item).declaration == d) return (UniqueView) item;
        }
        return super.child(d);
    }

    // A default inside a list never creates a list entry.
    public boolean hasDefault() { return false; }
    public Key getKey() { return key; }
    boolean isKey(Leaf leaf) { return key != null && key.leaves.contains(leaf); }
    public List<Unique> getUniques() { return uniques; }
    public Unique getUnique(String value) {
        for (Unique unique : uniques) if (unique.getArgStr().equals(value)) return unique;
        return null;
    }
    public ValidatorResult addUnique(Unique unique) { throw readOnly(); }
    public ValidatorResult updateUnique(Unique unique) { throw readOnly(); }
    public void removeUnique(String value) { throw readOnly(); }
    public MinElements getMinElements() { return (MinElements) field(MINELEMENTS); }
    public MaxElements getMaxElements() { return (MaxElements) field(MAXELEMENTS); }
    public OrderedBy getOrderedBy() { return (OrderedBy) field(ORDEREDBY); }
    public void setMinElements(MinElements min) { throw readOnly(); }
    public void setMaxElements(MaxElements max) { throw readOnly(); }
    public boolean isMandatory() { return getMinElements() != null && getMinElements().getValue() > 0; }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (key != null) result.add(key);
        result.add(effective(Declaration.MIN_ZERO));
        result.add(effective(Declaration.MAX_UNBOUNDED));
        result.add(effective(Declaration.SYSTEM));
        result.addAll(uniques);
        result.addAll(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }

    // These links are local to a mounted list. A grouping declaration has no effective key nodes.
    private abstract static class Constraint extends StatementView {
        final List<Leaf> leaves;

        Constraint(Declaration d, ListView list) {
            super(d, list);
            if (list.scope() != null) {
                leaves = Collections.emptyList();
                return;
            }
            List<Leaf> resolved = new ArrayList<>();
            for (String path : d.argument.trim().split("\\s+")) {
                DataNode node = list;
                for (String step : path.split("/", -1)) {
                    if (node != list && (d.kind == KEY || !(node instanceof Container))) throw badPath(path);
                    String local = step;
                    if (step.contains(":")) {
                        if (module().resolve(step, null) != module()) throw badPath(path);
                        local = step.substring(step.indexOf(':') + 1);
                    }
                    node = ((SchemaNodeContainer) node).getDataNodeChild(new QName(list.getIdentifier().getNamespace(), local));
                    if (node == null) throw badPath(path);
                }
                if (!(node instanceof Leaf) || resolved.contains(node)) throw badPath(path);
                if (d.kind == KEY && (node.isConfig() != list.isConfig() || node.getWhen() != null)) throw badPath(path);
                if (!resolved.isEmpty() && resolved.get(0).isConfig() != node.isConfig()) throw badPath(path);
                resolved.add((Leaf) node);
            }
            leaves = Collections.unmodifiableList(resolved);
        }

        private RuntimeException badPath(String path) {
            return invalid("Invalid " + declaration.kind.getKeyword() + " " + path + " at "
                    + ((ListView) owner).getSchemaPath() + " (" + getElementPosition() + ")");
        }
    }

    private static final class KeyView extends Constraint implements Key {
        KeyView(Declaration d, ListView list) { super(d, list); }
        public List<Leaf> getkeyNodes() { return leaves; }
        public Leaf getKeyNode(QName name) {
            for (Leaf node : leaves) if (node.getIdentifier().equals(name)) return node;
            return null;
        }
        public boolean addKeyNode(Leaf node) { throw readOnly(); }
        public Leaf removeKeyNode(QName name) { throw readOnly(); }
        public void removeKeyNodes() { throw readOnly(); }
    }

    private static final class UniqueView extends Constraint implements Unique {
        UniqueView(Declaration d, ListView list) { super(d, list); }
        public List<Leaf> getUniqueNodes() { return leaves; }
        public boolean addUniqueNode(Leaf node) { throw readOnly(); }
        public void removeUniqueNodes() { throw readOnly(); }
    }
}
