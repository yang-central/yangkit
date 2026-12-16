package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.ModuleId;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.ext.AugmentStructure;
import org.yangcentral.yangkit.model.api.stmt.ext.YangStructure;

import java.net.URI;
import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

final class ModuleView extends DescribedView implements MainModule, Definitions, Branch {
    final CompiledSchema schema;
    final org.yangcentral.yangkit.common.api.Namespace binding;
    final Map<String, GroupingView> groups;
    private final String sourceText;
    private final NodeView[] nodes;

    ModuleView(CompiledSchema schema, Declaration d, String sourceText) {
        super(d, null);
        this.schema = schema;
        this.sourceText = sourceText;
        binding = new org.yangcentral.yangkit.common.api.Namespace(
                URI.create(d.find(NAMESPACE).argument), d.find(PREFIX).argument);
        Map<String, GroupingView> declarations = new LinkedHashMap<>();
        for (Declaration child : d.children) {
            if (child.kind == GROUPING) declarations.put(child.argument, new GroupingView(child, this));
        }
        groups = Collections.unmodifiableMap(declarations);
        nodes = NodeView.bind(this, null);
    }

    @Override
    ModuleView module() { return this; }
    @Override
    StatementView child(Declaration d) {
        if (d.kind == GROUPING) return groups.get(d.argument);
        return d.isNode() ? NodeView.lookup(nodes, d) : super.child(d);
    }
    public List<DataDefinition> getDataDefChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<Grouping> getGroupings() { return Collections.unmodifiableList(new ArrayList<>(groups.values())); }
    public Grouping getGrouping(String name) { return groups.get(name); }
    public MainModule getMainModule() { return this; }
    public Namespace getNamespace() { return (Namespace) field(NAMESPACE); }
    public Prefix getPrefix() { return (Prefix) field(PREFIX); }
    public String getSelfPrefix() { return binding.getPrefix(); }
    public boolean isSelfPrefix(String prefix) { return getSelfPrefix().equals(prefix); }
    public YangVersion getYangVersion() { return (YangVersion) field(YANGVERSION); }
    public String getEffectiveYangVersion() { return effective(Declaration.VERSION_1).getArgStr(); }
    public Organization getOrganization() { return (Organization) field(ORGANIZATION); }
    public Contact getContact() { return (Contact) field(CONTACT); }
    public String getOriginalString() { return sourceText; }
    public void setOriginalString(String text) { throw readOnly(); }
    public List<Revision> getRevisions() {
        List<Revision> result = new ArrayList<>();
        for (YangStatement revision : getSubStatement(REVISION.getQName())) result.add((Revision) revision);
        return Collections.unmodifiableList(result);
    }
    public Optional<Revision> getCurRevision() {
        return getRevisions().stream().max(Comparator.comparing(Revision::getArgStr));
    }
    public Optional<String> getCurRevisionDate() { return getCurRevision().map(Revision::getArgStr); }
    public ModuleId getModuleId() { return new ModuleId(getArgStr(), getCurRevisionDate().orElse("")); }
    public Map<String, ModuleId> getPrefixes() { return Collections.singletonMap(getSelfPrefix(), getModuleId()); }
    public Optional<ModuleId> findModuleByPrefix(String prefix) {
        return isSelfPrefix(prefix) ? Optional.of(getModuleId()) : Optional.empty();
    }

    public List<YangStatement> getEffectiveMetaStatements() {
        List<YangStatement> result = new ArrayList<>();
        result.add(getNamespace());
        result.add(getPrefix());
        result.add(effective(Declaration.VERSION_1));
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        if (getOrganization() != null) result.add(getOrganization());
        if (getContact() != null) result.add(getContact());
        result.addAll(getRevisions());
        return Collections.unmodifiableList(result);
    }
    public List<YangStatement> getEffectiveDefinitionStatement() {
        List<YangStatement> result = new ArrayList<>(getGroupings());
        result.addAll(getEffectiveSchemaNodeChildren());
        return Collections.unmodifiableList(result);
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveMetaStatements());
        result.addAll(getEffectiveDefinitionStatement());
        return Collections.unmodifiableList(result);
    }
    public List<YangStatement> getEffectiveLinkageStatement() { return Collections.emptyList(); }
    public List<Include> getIncludes() { return Collections.emptyList(); }
    public List<Import> getImports() { return Collections.emptyList(); }
    public Import getImportByPrefix(String prefix) { return null; }
    public List<Extension> getExtensions() { return Collections.emptyList(); }
    public Extension getExtension(String name) { return null; }
    public List<Feature> getFeatures() { return Collections.emptyList(); }
    public Feature getFeature(String name) { return null; }
    public List<Identity> getIdentities() { return Collections.emptyList(); }
    public Identity getIdentity(String name) { return null; }
    public List<Augment> getAugments() { return Collections.emptyList(); }
    public List<Rpc> getRpcs() { return Collections.emptyList(); }
    public Rpc getRpc(String name) { return null; }
    public List<Deviation> getDeviations() { return Collections.emptyList(); }
    public List<Module> getDependentBys() { return Collections.emptyList(); }
    public List<Module> getDependencies() { return Collections.emptyList(); }
    public List<YangStructure> getStructures() { return Collections.emptyList(); }
    public YangStructure getStructure(String name) { return null; }
    public List<AugmentStructure> getAugmentStructures() { return Collections.emptyList(); }
    public void addDependentBy(Module module) { throw readOnly(); }
    public void removeDependentBy(Module module) { throw readOnly(); }
    public void addDependency(Module module) { throw readOnly(); }
    public void removeDependency(Module module) { throw readOnly(); }
    public ValidatorResult addStructure(YangStructure structure) { throw readOnly(); }
    public ValidatorResult addAugmentStructure(AugmentStructure structure) { throw readOnly(); }
}

final class GroupingView extends EntityView implements Grouping, Definitions, NoActions {
    final NodeView[] nodes;
    private final List<YangStatement> users = new ArrayList<>();

    GroupingView(Declaration d, ModuleView owner) {
        super(d, owner);
        nodes = NodeView.bind(this, null);
    }

    @Override
    StatementView child(Declaration d) {
        return d.isNode() ? NodeView.lookup(nodes, d) : super.child(d);
    }
    @Override
    GroupingView scope() { return this; }
    void recordUse(UsesView use) { users.add(use); }
    public List<YangStatement> getReferencedBy() { return Collections.unmodifiableList(users); }
    public void addReference(YangStatement statement) { throw readOnly(); }
    public void delReference(YangStatement statement) { throw readOnly(); }
    public List<DataDefinition> getDataDefChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getDataDefChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}
