package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.SchemaPath;
import org.yangcentral.yangkit.model.api.schema.SchemaTreeType;
import org.yangcentral.yangkit.model.api.schema.mount.MountPoint;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.impl.schema.AbsoluteSchemaPath;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

abstract class NodeView extends EntityView implements DataDefinition {
    // Points to the declaration-side node, never to a sibling mount.
    final NodeView original;
    private final QName identifier;

    // QName exposes setPrefix. Shared path components must reject this mutation.
    private static final class BoundName extends QName {
        private final int hash;
        BoundName(ModuleView module, String name) {
            super(module.binding, name);
            hash = super.hashCode();
        }
        @Override public int hashCode() { return hash; }
        @Override public void setPrefix(String prefix) { throw readOnly(); }
    }

    NodeView(Declaration definition, StatementView owner, NodeView original) {
        super(definition, owner);
        this.original = original;
        // M1 has exactly one namespace. A later cross-module binder must key by effective namespace.
        identifier = original != null ? original.identifier : new BoundName(module(),
                definition.kind == USES ? "uses:" + getArgStr() : getArgStr());
    }

    static NodeView[] bind(StatementView parent, NodeView[] originals) {
        List<NodeView> nodes = new ArrayList<>();
        if (originals != null) {
            for (NodeView original : originals) {
                nodes.add(create(original.declaration, parent, original));
            }
        } else {
            for (Declaration child : parent.declaration.children) {
                if (child.isNode()) nodes.add(create(child, parent, null));
            }
        }
        // The ordinary builder checks the declarations. Only now are names from
        // several independent uses visible together at the same parent.
        Set<String> names = new HashSet<>();
        for (NodeView node : nodes) {
            if (node instanceof UsesView) {
                for (NodeView mounted : ((UsesView) node).nodes) checkName(parent, names, mounted);
            } else {
                checkName(parent, names, node);
            }
        }
        return nodes.toArray(new NodeView[0]);
    }

    private static void checkName(StatementView parent, Set<String> names, NodeView child) {
        if (!names.add(child.getArgStr())) {
            throw invalid("Duplicate node " + child.getArgStr() + " under " + parent.getArgStr()
                    + " at " + parent.getElementPosition());
        }
    }

    private static NodeView create(Declaration d, StatementView parent, NodeView original) {
        switch (d.kind) {
            case CONTAINER: return new ContainerView(d, parent, (ContainerView) original);
            case LEAF: return new LeafView(d, parent, original);
            case USES: return new UsesView(d, parent);
            default: throw new IllegalStateException("Unexpected " + d.kind);
        }
    }

    static NodeView lookup(NodeView[] nodes, Declaration declaration) {
        for (NodeView node : nodes) {
            if (node.declaration == declaration) return node;
        }
        throw new IllegalStateException("Unbound " + declaration.argument);
    }

    public YangStatement clonedBy() { return original; }
    public YangStatement getParentStatement() { return owner instanceof Uses ? null : owner; }
    public QName getIdentifier() { return identifier; }
    public SchemaNodeContainer getParentSchemaNode() {
        if (owner instanceof ModuleView) return module().schema;
        if (owner instanceof GroupingView) return null;
        return (SchemaNodeContainer) owner;
    }
    public SchemaNodeContainer getClosestAncestorNode() {
        SchemaNodeContainer parent = getParentSchemaNode();
        return parent instanceof Uses ? ((Uses) parent).getClosestAncestorNode() : parent;
    }
    public SchemaNodeContainer getSchemaTreeRoot() { return module().schema; }
    public SchemaTreeType getSchemaTreeType() { return SchemaTreeType.DATATREE; }
    public SchemaPath.Absolute getSchemaPath() {
        SchemaNodeContainer parent = getClosestAncestorNode();
        if (parent instanceof ContainerView) {
            return new AbsoluteSchemaPath(((ContainerView) parent).prefix, identifier);
        }
        AbsoluteSchemaPath root = new AbsoluteSchemaPath();
        root.addStep(identifier);
        return root;
    }
    // Features and deviations are rejected before binding in this subset.
    public boolean isActive() { return true; }
    public boolean isAncestorNode(SchemaNode ancestor) {
        for (StatementView p = owner; p != null; p = p.owner) {
            if (p == ancestor) return true;
        }
        return false;
    }
    public boolean isConfig() { return !(owner instanceof NodeView) || ((NodeView) owner).isConfig(); }
    public boolean supported() { return true; }
    public boolean isDeviated() { return false; }
    public boolean isMandatory() { return ((Branch) this).getMandatoryDescendant() != null; }
    public boolean hasDefault() {
        for (SchemaNode child : ((Branch) this).getSchemaNodeChildren()) {
            if (child.hasDefault()) return true;
        }
        return false;
    }
    public void setSupported(boolean value) { throw readOnly(); }
    public void setDeviated(boolean value) { throw readOnly(); }
    public void setParentSchemaNode(SchemaNodeContainer parent) { throw readOnly(); }
    public void setSchemaTreeType(SchemaTreeType type) { throw readOnly(); }
    public When getWhen() { return null; }
    public void setWhen(When when) { throw readOnly(); }
    public ValidatorResult validateWhen() { return validate(); }
    public List<IfFeature> getIfFeatures() { return Collections.emptyList(); }
    public IfFeature getIfFeature(String name) { return null; }
    public boolean evaluateFeatures() { return true; }
    public ValidatorResult addIfFeature(IfFeature feature) { throw readOnly(); }
    public IfFeature removeIfFeature(String name) { throw readOnly(); }
    public void setIfFeatures(List<IfFeature> features) { throw readOnly(); }
}

final class UsesView extends NodeView implements Uses, Branch {
    final NodeView[] nodes;
    private final GroupingView grouping;

    UsesView(Declaration d, StatementView owner) {
        super(d, owner, null);
        String name = getArgStr();
        grouping = module().groups.get(name.substring(name.indexOf(':') + 1));
        if (grouping == null) throw invalid("Missing grouping " + name);
        grouping.recordUse(this);
        nodes = bind(this, grouping.nodes);
    }

    public SchemaPath.Absolute getSchemaPath() { throw new IllegalArgumentException("no schema path"); }
    public Grouping getRefGrouping() { return grouping; }
    public YangStatement getReferenceStatement() { return grouping; }
    public List<Refine> getRefines() { return Collections.emptyList(); }
    public List<Augment> getAugments() { return Collections.emptyList(); }
    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

abstract class DataView extends NodeView implements DataNode {
    private final boolean config;

    DataView(Declaration d, StatementView owner, NodeView original) {
        super(d, owner, original);
        Declaration explicit = d.find(CONFIG);
        boolean inherited = super.isConfig();
        config = explicit == null ? inherited : Boolean.parseBoolean(explicit.argument);
        if (config && !inherited) {
            throw invalid("config true below config false at " + getSchemaPath());
        }
    }
    public Config getConfig() { return (Config) field(CONFIG); }
    public boolean isConfig() { return config; }
    public void setConfig(Config config) { throw readOnly(); }
    public List<Must> getMusts() { return Collections.emptyList(); }
    public Must getMust(int index) { return getMusts().get(index); }
    public Must getMust(String condition) { return null; }
    public void setMusts(List<Must> musts) { throw readOnly(); }
    public ValidatorResult addMust(Must must) { throw readOnly(); }
    public void removeMust(String condition) { throw readOnly(); }
    public ValidatorResult updateMust(Must must) { throw readOnly(); }
    public ValidatorResult validateMusts() { return validate(); }

    @Override
    void appendMetadata(List<YangStatement> result) {
        result.add(effective(isConfig() ? Declaration.CONFIG_TRUE : Declaration.CONFIG_FALSE));
        super.appendMetadata(result);
    }
}

final class ContainerView extends DataView implements Container, Branch, Definitions, NoActions {
    private final NodeView[] nodes;
    final SchemaPath.Absolute prefix;
    private final SchemaNode mandatoryDescendant;

    ContainerView(Declaration d, StatementView owner, ContainerView original) {
        super(d, owner, original);
        prefix = getSchemaPath();
        nodes = bind(this, original == null ? null : original.nodes);
        mandatoryDescendant = Branch.super.getMandatoryDescendant();
    }
    public SchemaNode getMandatoryDescendant() { return mandatoryDescendant; }
    @Override
    StatementView child(Declaration child) {
        return child.isNode() ? lookup(nodes, child) : super.child(child);
    }
    public List<SchemaNode> getSchemaNodeChildren() {
        return scope() == null ? Collections.unmodifiableList(Arrays.asList(nodes)) : Collections.emptyList();
    }
    public List<DataDefinition> getDataDefChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public Presence getPresence() { return (Presence) field(PRESENCE); }
    public boolean isPresence() { return declaration.find(PRESENCE) != null; }
    public void setPresence(Presence presence) { throw readOnly(); }
    public boolean isMandatory() { return !isPresence() && super.isMandatory(); }
    public List<MountPoint> getMountPoints() { return Collections.emptyList(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (isPresence()) result.add(getPresence());
        result.addAll(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

final class LeafView extends DataView implements Leaf {
    private final boolean mandatory;

    LeafView(Declaration d, StatementView owner, NodeView original) {
        super(d, owner, original);
        Declaration required = d.find(MANDATORY);
        mandatory = required != null && Boolean.parseBoolean(required.argument);
    }
    public Type getType() { return (Type) field(TYPE); }
    public Units getUnits() { return (Units) field(UNITS); }
    public Default getDefault() { return (Default) field(DEFAULT); }
    public Default getEffectiveDefault() { return getDefault(); }
    public boolean hasDefault() { return declaration.find(DEFAULT) != null; }
    public Mandatory getMandatory() { return (Mandatory) field(MANDATORY); }
    public boolean isMandatory() { return mandatory; }
    public boolean isKey() { return false; }
    public void setKey(boolean value) { throw readOnly(); }
    public void setDefault(Default value) { throw readOnly(); }
    public void setMandatory(Mandatory value) { throw readOnly(); }
    public ValidatorResult setType(Type type) { throw readOnly(); }
    public void setUnits(Units units) { throw readOnly(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        result.add(effective(Declaration.OPTIONAL));
        if (hasDefault()) result.add(getDefault());
        result.add(getType());
        if (getUnits() != null) result.add(getUnits());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}
