package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.*;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.*;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.*;

/**
 * Detached output of the grammar phases for one ordered set of declarations.
 * No parser statements, bound nodes, evaluation state or validator records are retained.
 * The repository only publishes plans made from neutral, content-addressed files.
 */
public final class GrammarPlan {
    private final List<Unit> units = new ArrayList<>();
    private final List<Root> roots = new ArrayList<>();
    private final List<Reference> imports = new ArrayList<>();
    private final List<Reference> typedefs = new ArrayList<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final long weight;
    private final boolean reusable;

    GrammarPlan(Map<MainModule, Declaration> definitions, Map<String, List<YangElement>> parsed,
                List<SchemaNode> order, ValidatorResult result, SourceIndex index) {
        Map<SchemaNode, Root> positions = new IdentityHashMap<>();
        Map<MainModule, List<Declaration>> elements = new IdentityHashMap<>();
        if (!index.detached()) {
            // The original non-repository entry point also supports parser comments.
            for (Map.Entry<String, List<YangElement>> entry : parsed.entrySet()) {
                MainModule module = null;
                List<Declaration> file = new ArrayList<>();
                for (YangElement element : entry.getValue()) {
                    if (element instanceof YangComment) file.add(Declaration.capture(element, index));
                    else if (module == null && element instanceof MainModule && definitions.containsKey(element)) {
                        module = (MainModule) element;
                        file.add(definitions.get(module));
                    } else throw DeclarationContext.unsupported("Multiple statements in " + entry.getKey());
                }
                if (module == null) throw DeclarationContext.invalid("No main module in " + entry.getKey());
                elements.put(module, file);
            }
        }
        // Each lexical type can reference several typedefs through aliases and unions.
        // Share its address so a bind can also share the actual referencing Type.
        Map<YangStatement, SourceIndex.Address> types = new IdentityHashMap<>();
        long size = 256;
        for (Map.Entry<MainModule, Declaration> entry : definitions.entrySet()) {
            MainModule source = entry.getKey();
            Declaration definition = entry.getValue();
            DeclarationFile file = index.file(definition);
            List<SchemaNode> children = source.getSchemaNodeChildren();
            Unit unit = new Unit(definition, source.getOriginalString(), file, children.size(),
                    file == null ? elements.get(source) : file.roots());
            units.add(unit);
            size += 160;
            int slot = 0;
            for (SchemaNode node : children) {
                positions.put(node, new Root(unit, slot++));
            }
            for (Import link : source.getImports()) {
                Reference reference = new Reference(definition.argument, link.getPrefix().getArgStr());
                for (YangStatement user : link.getReferencedBy()) {
                    // Mount binding already indexes uses and generic extensions.
                    if (user instanceof Uses || user instanceof YangUnknown) continue;
                    SourceIndex.Address address = index.address(user);
                    reference.users.add(address);
                    size += address.weight();
                }
                imports.add(reference);
                size += 128;
            }
            for (Typedef def : source.getTypedefs()) {
                if (def.getReferencedBy().isEmpty()) continue;
                Reference reference = new Reference(definition.argument, def.getArgStr());
                for (YangStatement user : def.getReferencedBy()) {
                    SourceIndex.Address address = types.get(user);
                    if (address == null) {
                        address = index.address(user);
                        types.put(user, address);
                        size += address.weight();
                    }
                    reference.users.add(address);
                    size += 16;
                }
                typedefs.add(reference);
                size += 128;
            }
        }
        for (SchemaNode node : order) {
            Root root = positions.get(node);
            if (root == null) throw DeclarationContext.invalid("Unmapped schema root");
            roots.add(root);
            size += 48;
        }
        boolean safe = index.detached();
        if (result.getRecords() != null) {
            for (ValidatorRecord<?, ?> record : result.getRecords()) {
                if (!(record.getBadElement() instanceof YangStatement)) {
                    throw DeclarationContext.unsupported("Cannot detach diagnostic " + record);
                }
                YangStatement statement = (YangStatement) record.getBadElement();
                Warning warning = new Warning(index.address(statement), record);
                warnings.add(warning);
                // Only reuse known location-independent message templates. Unknown
                // warnings may embed a request's filename or other local details.
                ErrorCode code = statement instanceof Typedef ? ErrorCode.UNUSED_TYPEDEF
                        : statement instanceof Grouping ? ErrorCode.UNUSED_GROUPING
                        : statement instanceof Import ? ErrorCode.UNUSED_IMPORT : null;
                safe &= code != null && warning.appTag == null && warning.message != null
                        && code.toString(new String[]{"name=" + statement.getArgStr()}).equals(warning.message.getMessage());
                size += 192 + warning.address.weight()
                        + (warning.message == null ? 0 : 2L * warning.message.getMessage().length());
            }
        }
        weight = size;
        reusable = safe;
    }

    public long estimatedBytes() { return weight; }
    public boolean reusable() { return reusable; }

    /** Rebind every view and every location for this request, even on a full hit. */
    public YangSchemaContext bind(Map<String, DeclarationFile.Input> inputs) {
        if (inputs.size() != units.size()) throw new IllegalArgumentException("Different module count");
        Map<String, String> origins = new HashMap<>();
        int i = 0;
        for (Map.Entry<String, DeclarationFile.Input> entry : inputs.entrySet()) {
            Unit unit = units.get(i++);
            if (unit.file != entry.getValue().file()) throw new IllegalArgumentException("Different declaration set");
            origins.put(unit.definition.position.getSource(), entry.getKey());
        }
        return new CompiledSchema(this, origins);
    }

    void register(CompiledSchema schema, Map<String, ModuleView> modules, Map<String, List<Declaration>> files) {
        for (Unit unit : units) {
            modules.put(unit.definition.argument, new ModuleView(schema, unit.definition, unit.text));
            files.put(schema.position(unit.definition.position).getSource(), unit.elements);
        }
    }

    void orderRoots(Map<String, ModuleView> modules, List<SchemaNode> target) {
        for (Unit unit : units) {
            if (modules.get(unit.definition.argument).getSchemaNodeChildren().size() != unit.count) {
                throw DeclarationContext.invalid("Inconsistent module roots");
            }
        }
        for (Root root : roots) {
            target.add(modules.get(root.unit.definition.argument).getSchemaNodeChildren().get(root.slot));
        }
    }

    // Restore declaration references in grammar order before expanding uses.
    void bindTypes(Map<String, ModuleView> modules) {
        Map<SourceIndex.Address, TypeView> types = new IdentityHashMap<>();
        for (Reference ref : typedefs) {
            TypedefView def = modules.get(ref.module).typedefs.get(ref.name);
            for (SourceIndex.Address user : ref.users) {
                TypeView type = types.computeIfAbsent(user, addr -> (TypeView) addr.locate(modules));
                def.record(type);
            }
        }
    }

    void finish(Map<String, ModuleView> modules, List<ValidatorRecord<?, ?>> diagnostics) {
        for (Reference ref : imports) {
            ImportView link = (ImportView) modules.get(ref.module).getImportByPrefix(ref.name);
            for (SourceIndex.Address user : ref.users) link.record(user.locate(modules));
            link.finish();
        }
        for (Warning warning : warnings) {
            StatementView bad = warning.address.locate(modules);
            ValidatorRecordBuilder<Position, YangStatement> copy = new ValidatorRecordBuilder<>();
            copy.setBadElement(bad);
            copy.setErrorPath(bad.getElementPosition());
            copy.setSeverity(warning.severity);
            copy.setErrorTag(warning.tag);
            copy.setErrorAppTag(warning.appTag);
            copy.setErrorMessage(warning.message);
            diagnostics.add(copy.build());
        }
    }

    private static final class Unit {
        final int count;
        final Declaration definition;
        final String text;
        final DeclarationFile file;
        final List<Declaration> elements;

        Unit(Declaration definition, String text, DeclarationFile file, int count, List<Declaration> elements) {
            this.count = count;
            this.definition = definition;
            this.text = text;
            this.file = file;
            this.elements = elements;
        }
    }

    private static final class Root {
        final Unit unit;
        final int slot;
        Root(Unit unit, int slot) { this.unit = unit; this.slot = slot; }
    }

    private static final class Reference {
        final String module, name;
        final List<SourceIndex.Address> users = new ArrayList<>();
        Reference(String module, String name) { this.module = module; this.name = name; }
    }

    private static final class Warning {
        final SourceIndex.Address address;
        final Severity severity;
        final ErrorTag tag;
        final String appTag;
        final ErrorMessage message;
        Warning(SourceIndex.Address address, ValidatorRecord<?, ?> record) {
            this.address = address;
            severity = record.getSeverity();
            tag = record.getErrorTag();
            appTag = record.getErrorAppTag();
            message = record.getErrorMsg();
        }
    }
}
