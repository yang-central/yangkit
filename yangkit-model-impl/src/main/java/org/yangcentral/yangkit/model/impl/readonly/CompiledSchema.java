package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.base.YangElement;
import org.yangcentral.yangkit.common.api.AbsolutePath;
import org.yangcentral.yangkit.common.api.XPathStep;
import org.yangcentral.yangkit.common.api.validate.*;
import org.yangcentral.yangkit.model.api.LenientValidationOptions;
import org.yangcentral.yangkit.model.api.schema.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;

import java.net.URI;
import java.util.*;

import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

final class CompiledSchema implements YangSchemaContext, Branch {
    private final Map<String, String> origins;
    Position position(Position position) { return SourceIndex.at(origins, position); }

    private final Map<String, ModuleView> byName = new LinkedHashMap<>();
    private final Map<String, List<Declaration>> files = new LinkedHashMap<>();
    private final List<ValidatorRecord<?, ?>> warnings = new ArrayList<>();
    private final Map<TypedDataNode, Map<Declaration, TypedDataNode>> targets = new IdentityHashMap<>();
    final Modifiers modifiers = new Modifiers();
    private Bindings binding;
    private final List<SchemaNode> roots = new ArrayList<>();
    private final List<List<Module>> importOrder = new ArrayList<>();

    CompiledSchema(GrammarPlan plan, Map<String, String> origins) {
        this.origins = origins;
        plan.register(this, byName, files);
        // Register every declaration before linking. Neither file order nor forward references matter.
        for (ModuleView view : byName.values()) view.link();
        Set<Module> remaining = new LinkedHashSet<>(byName.values());
        while (!remaining.isEmpty()) {
            List<Module> level = new ArrayList<>();
            for (Module item : remaining) {
                if (Collections.disjoint(remaining, item.getDependencies())) level.add(item);
            }
            if (level.isEmpty()) throw DeclarationContext.invalid("Circular module imports");
            remaining.removeAll(level);
            importOrder.add(Collections.unmodifiableList(level));
        }
        for (ModuleView view : byName.values()) view.bind();
        // Imports may cause the original grammar builder to visit modules in a
        // different order from input files. Keep its root enumeration order.
        plan.orderRoots(byName, roots);
        modifiers.apply();
        for (ModuleView view : byName.values()) view.finish();
        plan.bindTypes(byName);
        binding = new Bindings(this, targets);
        binding.check();
        binding = null;
        plan.finish(byName, warnings);
    }

    void checkWhen(NodeView node) {
        if (binding != null) binding.when(node);
    }

    void addWarnings(ValidatorResult result) {
        if (result.getRecords() != null) warnings.addAll(result.getRecords());
    }

    TypedDataNode target(TypedDataNode site, Declaration declaration) {
        return targets.getOrDefault(site, Collections.emptyMap()).get(declaration);
    }

    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(roots); }
    public List<Module> getModules() { return Collections.unmodifiableList(new ArrayList<>(byName.values())); }
    public List<Module> getImportOnlyModules() { return Collections.emptyList(); }
    public boolean isImportOnly(Module module) { return false; }
    public List<Module> getModule(String name) {
        return byName.containsKey(name) ? Collections.singletonList(byName.get(name)) : Collections.emptyList();
    }
    public List<Module> getModule(URI uri) {
        for (ModuleView module : byName.values()) {
            if (module.binding.getUri().equals(uri)) return Collections.singletonList(module);
        }
        return Collections.emptyList();
    }
    public Optional<Module> getModule(String name, String revision) {
        ModuleView module = byName.get(name);
        if (module == null) return Optional.empty();
        if (revision != null && !revision.isEmpty() && !revision.equals(module.getModuleId().getRevision())) {
            return Optional.empty();
        }
        return getLatestModule(name);
    }
    public Optional<Module> getModule(ModuleId id) { return getModule(id.getModuleName(), id.getRevision()); }
    public Optional<Module> getLatestModule(String name) {
        return Optional.ofNullable(byName.get(name));
    }
    public Optional<? extends SchemaNode> getSchemaNode(SchemaPath.Absolute path) {
        return Optional.ofNullable(path.getSchemaNode(this));
    }
    public SchemaNode getSchemaNode(AbsolutePath path) {
        if (path == null) return null;
        SchemaNode current = null;
        for (XPathStep step : path.getSteps()) {
            if (current != null && !(current instanceof SchemaNodeContainer)) return null;
            SchemaNodeContainer parent = current == null ? this : (SchemaNodeContainer) current;
            current = parent.getDataNodeChild(step.getStep());
            if (current == null) return null;
        }
        return current;
    }
    public Map<String, List<YangElement>> getParseResult() {
        Map<String, List<YangElement>> result = new LinkedHashMap<>();
        files.forEach((source, file) -> {
            List<YangElement> elements = new ArrayList<>();
            for (Declaration item : file) elements.add(item.isComment() ? item.comment(position(item.position)) : byName.get(item.argument));
            result.put(source, Collections.unmodifiableList(elements));
        });
        return Collections.unmodifiableMap(result);
    }
    public ValidatorResult validate() {
        ValidatorResultBuilder result = new ValidatorResultBuilder();
        for (ValidatorRecord<?, ?> record : warnings) result.addRecord(record);
        return result.build();
    }
    public ValidatorResult getValidateResult() { return validate(); }
    public List<List<Module>> resolvesImportOrder() { return Collections.unmodifiableList(importOrder); }
    public YangSchema getYangSchema() { return null; }
    public void setYangSchema(YangSchema schema) { throw readOnly(); }
    public void setValidationOptions(LenientValidationOptions options) { throw readOnly(); }
    public void addModule(Module module) { throw readOnly(); }
    public void addImportOnlyModule(Module module) { throw readOnly(); }
    public Module removeModule(ModuleId id) { throw readOnly(); }
    public void clearValidateResult() { throw readOnly(); }
    public void buildDependencies() { throw readOnly(); }
}
