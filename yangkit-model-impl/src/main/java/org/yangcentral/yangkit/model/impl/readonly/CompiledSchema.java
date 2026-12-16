package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.base.YangComment;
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
    private final ModuleView module;
    private final String source;
    private final List<Declaration> file;
    private final List<ValidatorRecord<?, ?>> warnings = new ArrayList<>();

    CompiledSchema(Declaration definition, MainModule parsed, String source,
                   List<YangElement> elements, ValidatorResult result) {
        this.source = source;
        this.file = new ArrayList<>(elements.size());
        for (YangElement element : elements) {
            if (element == parsed) file.add(definition);
            else if (element instanceof YangComment) file.add(Declaration.capture(element, false));
            else throw DeclarationContext.unsupported("Multiple top-level statements in " + source);
        }
        module = new ModuleView(this, definition, parsed.getOriginalString());
        if (result.getRecords() == null) return;
        for (ValidatorRecord<?, ?> record : result.getRecords()) {
            // Never keep a warning's parser statement (and thereby the entire build graph).
            if (!(record.getBadElement() instanceof YangStatement)) {
                throw DeclarationContext.unsupported("Cannot detach diagnostic " + record);
            }
            YangStatement bad = locate((YangStatement) record.getBadElement(), parsed);
            ValidatorRecordBuilder<Position, YangStatement> copy = new ValidatorRecordBuilder<>();
            copy.setBadElement(bad);
            copy.setErrorPath(bad.getElementPosition());
            copy.setSeverity(record.getSeverity());
            copy.setErrorTag(record.getErrorTag());
            copy.setErrorAppTag(record.getErrorAppTag());
            copy.setErrorMessage(record.getErrorMsg());
            warnings.add(copy.build());
        }
    }

    private YangStatement locate(YangStatement original, MainModule root) {
        if (original == root) return module;
        YangStatement parent = original.getParentStatement();
        if (parent == null) throw DeclarationContext.unsupported("Unmapped diagnostic " + original);
        return (YangStatement) locate(parent, root).getSubElements().get(parent.getChildIndex(original));
    }

    public List<SchemaNode> getSchemaNodeChildren() { return module.getSchemaNodeChildren(); }
    public List<Module> getModules() { return Collections.singletonList(module); }
    public List<Module> getImportOnlyModules() { return Collections.emptyList(); }
    public boolean isImportOnly(Module module) { return false; }
    public List<Module> getModule(String name) {
        return module.getArgStr().equals(name) ? getModules() : Collections.emptyList();
    }
    public List<Module> getModule(URI uri) {
        return module.binding.getUri().equals(uri) ? getModules() : Collections.emptyList();
    }
    public Optional<Module> getModule(String name, String revision) {
        if (revision != null && !revision.isEmpty() && !revision.equals(module.getModuleId().getRevision())) {
            return Optional.empty();
        }
        return getLatestModule(name);
    }
    public Optional<Module> getModule(ModuleId id) { return getModule(id.getModuleName(), id.getRevision()); }
    public Optional<Module> getLatestModule(String name) {
        return module.getArgStr().equals(name) ? Optional.of(module) : Optional.empty();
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
        List<YangElement> elements = new ArrayList<>();
        for (Declaration item : file) elements.add(item.kind == null ? item.comment() : module);
        return Collections.singletonMap(source, Collections.unmodifiableList(elements));
    }
    public ValidatorResult validate() {
        ValidatorResultBuilder result = new ValidatorResultBuilder();
        for (ValidatorRecord<?, ?> record : warnings) result.addRecord(record);
        return result.build();
    }
    public ValidatorResult getValidateResult() { return validate(); }
    public List<List<Module>> resolvesImportOrder() { return Collections.singletonList(getModules()); }
    public YangSchema getYangSchema() { return null; }
    public void setYangSchema(YangSchema schema) { throw readOnly(); }
    public void setValidationOptions(LenientValidationOptions options) { throw readOnly(); }
    public void addModule(Module module) { throw readOnly(); }
    public void addImportOnlyModule(Module module) { throw readOnly(); }
    public Module removeModule(ModuleId id) { throw readOnly(); }
    public void clearValidateResult() { throw readOnly(); }
    public void buildDependencies() { throw readOnly(); }
}
