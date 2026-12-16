package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.ModuleId;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.ext.AugmentStructure;
import org.yangcentral.yangkit.model.api.stmt.ext.YangStructure;
import org.yangcentral.yangkit.xpath.impl.CompiledXPath;

import java.net.URI;
import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

final class ModuleView extends DescribedView implements MainModule, Definitions, Branch {
    final CompiledSchema schema;
    final org.yangcentral.yangkit.common.api.Namespace binding;
    final Map<String, GroupingView> groups;
    private final String sourceText;
    final Map<String, Extension> extensions = new LinkedHashMap<>();
    final Map<String, TypedefView> typedefs = new LinkedHashMap<>();
    private final Map<String, ImportView> imports = new LinkedHashMap<>();
    private final List<Module> dependencies = new ArrayList<>();
    private final List<Module> dependents = new ArrayList<>();
    private NodeView[] nodes;
    private CompiledXPath.Bindings xpathBindings;
    private Map<Declaration, QName> names = new IdentityHashMap<>();

    ModuleView(CompiledSchema schema, Declaration d, String sourceText) {
        super(d, null);
        this.schema = schema;
        this.sourceText = sourceText;
        binding = new org.yangcentral.yangkit.common.api.Namespace(
                URI.create(d.find(NAMESPACE).argument), d.find(PREFIX).argument);
        Map<String, GroupingView> declarations = new LinkedHashMap<>();
        for (Declaration child : d.children) {
            if (child.kind == TYPEDEF) typedefs.put(child.argument, new TypedefView(child, this));
            if (child.kind == EXTENSION) extensions.put(child.argument, new ExtensionView(child, this));
            if (child.kind == IMPORT) {
                ImportView link = new ImportView(child, this);
                imports.put(link.getPrefix().getArgStr(), link);
            }
            if (child.kind == GROUPING) declarations.put(child.argument, new GroupingView(child, this));
        }
        groups = Collections.unmodifiableMap(declarations);
    }

    void link() {
        Map<String, String> prefixes = new LinkedHashMap<>();
        prefixes.put(getSelfPrefix(), binding.getUri().toString());
        for (ImportView link : imports.values()) {
            ModuleView target = (ModuleView) link.getImport().orElseThrow(() ->
                    DeclarationContext.invalid("Missing import " + link.getArgStr()));
            prefixes.put(link.getPrefix().getArgStr(), target.binding.getUri().toString());
            dependencies.add(target);
            target.dependents.add(this);
        }
        xpathBindings = new CompiledXPath.Bindings(prefixes, getEffectiveYangVersion());
    }

    CompiledXPath.Bindings xpathBindings() { return xpathBindings; }

    ModuleView resolve(String name, YangStatement reference) {
        int colon = name.indexOf(':');
        if (colon < 0 || isSelfPrefix(name.substring(0, colon))) return this;
        ImportView link = imports.get(name.substring(0, colon));
        if (link == null) throw DeclarationContext.invalid("Unresolved prefix in " + name);
        if (reference != null) link.record(reference);
        return (ModuleView) link.getImport().get();
    }

    void bind() {
        for (GroupingView group : groups.values()) group.bind();
        nodes = NodeView.bind(this, null);
        schema.modifiers.collect(this);
    }

    void finish() {
        checkExtensions(this);
        names = null;
    }

    QName bindName(Declaration d) {
        return names.computeIfAbsent(d, item -> new NodeView.BoundName(this,
                item.kind == USES ? "uses:" + item.argument : item.argument));
    }

    private void checkExtensions(StatementView parent) {
        for (Declaration d : parent.declaration.children) {
            if (d.extensionKeyword == null && !d.containsExtensions) continue;
            StatementView view = parent.child(d);
            if (d.extensionKeyword != null) {
                resolve(d.extensionKeyword, view);
                ((UnknownView) view).getExtension();
            }
            checkExtensions(view);
        }
    }

    @Override
    ModuleView module() { return this; }
    @Override
    ModuleView effectiveModule() { return this; }
    @Override
    StatementView child(Declaration d) {
        if (d.kind == AUGMENT || d.kind == DEVIATION) return schema.modifiers.get(this, d);
        if (d.kind == TYPEDEF) return typedefs.get(d.argument);
        if (d.kind == IMPORT) return imports.get(d.find(PREFIX).argument);
        if (d.kind == EXTENSION) return (StatementView) extensions.get(d.argument);
        if (d.kind == GROUPING) return groups.get(d.argument);
        return d.isNode() ? NodeView.lookup(nodes, d) : super.child(d);
    }
    public List<DataDefinition> getDataDefChildren() { return NodeView.select(nodes, DataDefinition.class); }
    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<Typedef> getTypedefs() { return Collections.unmodifiableList(new ArrayList<>(typedefs.values())); }
    public Typedef getTypedef(String name) { return typedefs.get(name); }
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
    public Map<String, ModuleId> getPrefixes() {
        Map<String, ModuleId> result = new LinkedHashMap<>();
        result.put(getSelfPrefix(), getModuleId());
        imports.forEach((prefix, link) -> result.put(prefix, link.getImport().get().getModuleId()));
        return Collections.unmodifiableMap(result);
    }
    public Optional<ModuleId> findModuleByPrefix(String prefix) {
        return Optional.ofNullable(getPrefixes().get(prefix));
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
        List<YangStatement> result = new ArrayList<>(getExtensions());
        result.addAll(getTypedefs());
        result.addAll(getGroupings());
        result.addAll(getEffectiveSchemaNodeChildren());
        result.addAll(getAugments());
        result.addAll(getDeviations());
        return Collections.unmodifiableList(result);
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveMetaStatements());
        result.addAll(getEffectiveLinkageStatement());
        result.addAll(getEffectiveDefinitionStatement());
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
    public List<YangStatement> getEffectiveLinkageStatement() { return Collections.unmodifiableList(getImports()); }
    public List<Include> getIncludes() { return Collections.emptyList(); }
    public List<Import> getImports() { return Collections.unmodifiableList(new ArrayList<>(imports.values())); }
    public Import getImportByPrefix(String prefix) { return imports.get(prefix); }
    public List<Extension> getExtensions() { return Collections.unmodifiableList(new ArrayList<>(extensions.values())); }
    public Extension getExtension(String name) { return extensions.get(name); }
    public List<Feature> getFeatures() { return Collections.emptyList(); }
    public Feature getFeature(String name) { return null; }
    public List<Identity> getIdentities() { return Collections.emptyList(); }
    public Identity getIdentity(String name) { return null; }
    public List<Augment> getAugments() { return schema.modifiers.list(this, Augment.class); }
    public List<Rpc> getRpcs() { return declared(Rpc.class, RPC); }
    public Rpc getRpc(String name) {
        for (Rpc rpc : getRpcs()) if (rpc.getArgStr().equals(name)) return rpc;
        return null;
    }
    public List<Deviation> getDeviations() { return schema.modifiers.list(this, Deviation.class); }
    public List<Module> getDependentBys() { return Collections.unmodifiableList(dependents); }
    public List<Module> getDependencies() { return Collections.unmodifiableList(dependencies); }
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

final class GroupingView extends EntityView implements Grouping, Definitions, DeclaredActions {
    NodeView[] nodes;
    private boolean binding;
    private final List<YangStatement> users = new ArrayList<>();

    GroupingView(Declaration d, ModuleView owner) {
        super(d, owner);
    }

    void bind() {
        if (nodes != null) return;
        if (binding) throw DeclarationContext.invalid("Recursive grouping " + getArgStr() + " at " + getElementPosition());
        binding = true;
        nodes = NodeView.bind(this, null);
        binding = false;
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
    public List<DataDefinition> getDataDefChildren() { return NodeView.select(nodes, DataDefinition.class); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getActions());
        result.addAll(getDataDefChildren());
        result.addAll(getNotifications());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}
