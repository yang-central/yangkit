package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.model.api.stmt.*;
import java.util.*;
import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

abstract class AlternativeView extends NodeView implements Branch, DataDefContainer, DataDefinition {
    final NodeView[] nodes;
    private List<SchemaNode> augmented;

    AlternativeView(Declaration d, StatementView parent, AlternativeView source) {
        super(d, parent, source);
        NodeView[] originals = source == null ? null : source.nodes;
        nodes = d.kind == CHOICE ? ChoiceView.cases(this, originals) : bind(this, originals);
    }
    void attach(AugmentView augment) {
        if (augmented == null) augmented = new ArrayList<>(Arrays.asList(nodes));
        augmented.add(augment);
    }
    public List<SchemaNode> getSchemaNodeChildren() {
        return augmented == null ? Collections.unmodifiableList(Arrays.asList(nodes)) : Collections.unmodifiableList(augmented);
    }
    public List<DataDefinition> getDataDefChildren() { return select(nodes, DataDefinition.class); }
    public DataDefinition getDataDefChild(String name) {
        for (DataDefinition node : getDataDefChildren()) if (name.equals(node.getArgStr())) return node;
        return null;
    }
    public org.yangcentral.yangkit.common.api.validate.ValidatorResult addDataDefChild(DataDefinition child) {
        throw readOnly();
    }
    @Override StatementView child(Declaration d) {
        if (!d.isNode()) return super.child(d);
        return this instanceof Choice ? ChoiceView.lookupCase(this, nodes, d) : lookup(nodes, d);
    }
}

final class ChoiceView extends AlternativeView implements Choice {
    ChoiceView(Declaration d, StatementView parent, ChoiceView original) { super(d, parent, original); }
    static NodeView[] cases(StatementView parent, NodeView[] originals) {
        List<NodeView> result = new ArrayList<>();
        for (Declaration d : parent.declaration.children) {
            if (!d.isNode()) continue;
            // An augment bypasses the choice grammar during declaration parsing.
            if (d.kind != CASE && d.kind != CONTAINER && d.kind != LEAF && d.kind != LEAFLIST && d.kind != LIST
                    && !(d.kind == CHOICE && "1.1".equals(parent.module().getEffectiveYangVersion()))) {
                throw invalid("Invalid shorthand case at " + parent.positionOf(d));
            }
            CaseView source = originals == null ? null : (CaseView) originals[result.size()];
            Declaration definition = source != null ? source.declaration : d.kind == CASE ? d : Declaration.shortCase(d);
            result.add(new CaseView(definition, parent, source, d.kind != CASE));
        }
        return result.toArray(new NodeView[0]);
    }
    static StatementView lookupCase(StatementView owner, NodeView[] nodes, Declaration d) {
        for (NodeView node : nodes) {
            CaseView item = (CaseView) node;
            if (item.declaration == d) return item;
            if (item.isShortCase() && item.nodes[0].declaration == d) return item.nodes[0];
        }
        throw invalid("Missing case at " + owner.positionOf(d));
    }
    public List<Case> getCases() {
        List<Case> cases = new ArrayList<>();
        for (SchemaNode child : getSchemaNodeChildren()) {
            if (child instanceof Case) cases.add((Case) child);
            else for (SchemaNode variant : ((Augment) child).getSchemaNodeChildren()) cases.add((Case) variant);
        }
        return Collections.unmodifiableList(cases);
    }
    public boolean addCase(Case item) { throw readOnly(); }
    public Config getConfig() { return (Config) field(CONFIG); }
    public void setConfig(Config config) { throw readOnly(); }
    public boolean isConfig() { return getConfig() == null ? super.isConfig() : getConfig().isConfig(); }
    void checkConfig() {
        if (isConfig() && !super.isConfig()) throw invalid("config true below config false at " + getSchemaPath());
    }
    public SchemaNode getMandatoryDescendant() { return null; }
    public Mandatory getMandatory() { return (Mandatory) field(MANDATORY); }
    public void setMandatory(Mandatory value) { throw readOnly(); }
    public boolean isMandatory() { return getMandatory() != null && getMandatory().getValue(); }
    public Default getDefault() { return (Default) field(DEFAULT); }
    public boolean hasDefault() { return find(DEFAULT) != null; }
    public boolean setDefault(Default value) { throw readOnly(); }
    public boolean setDefaultCase(Case value) { throw readOnly(); }
    public Case getDefaultCase() {
        if (hasDefault()) {
            for (Case variant : getCases()) if (variant.isActive() && variant.getArgStr().equals(find(DEFAULT).argument)) return variant;
        }
        return null;
    }
    void checkDefault() {
        if (hasDefault() && (isMandatory() || getDefaultCase() == null || getDefaultCase().isMandatory())) {
            throw invalid("Invalid choice default at " + getSchemaPath());
        }
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        result.add(effective(Declaration.OPTIONAL));
        if (hasDefault()) result.add(getDefault());
        result.addAll(getEffectiveSchemaNodeChildren());
        result.add(effective(isConfig() ? Declaration.CONFIG_TRUE : Declaration.CONFIG_FALSE));
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

final class CaseView extends AlternativeView implements Case {
    private final boolean shorthand;
    CaseView(Declaration d, StatementView owner, CaseView source, boolean shorthand) {
        super(d, owner, source);
        this.shorthand = shorthand;
    }
    public boolean isShortCase() { return shorthand; }
    // A synthetic case has a schema parent but no lexical case statement.
    @Override public YangStatement getParentStatement() {
        return shorthand ? null : super.getParentStatement();
    }
    public void setShortCase(boolean value) { throw readOnly(); }
    public Choice getParent() { return owner instanceof Augment ? (Choice) ((Augment) owner).getTarget() : (Choice) owner; }
    public void setParent(Choice parent) { throw readOnly(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}
