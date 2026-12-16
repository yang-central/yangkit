package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.BuildPhase;
import org.yangcentral.yangkit.base.YangContext;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.MainModule;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.impl.schema.YangSchemaContextImpl;
import org.yangcentral.yangkit.register.YangStatementRegister;

import java.net.URI;
import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.api.schema.SchemaCompilationException.Reason.*;

/**
 * One-shot parser target. Only the declaration graph is validated here. The binder
 * checks placement constraints and publishes a separate graph with no back references.
 */
public final class DeclarationContext extends YangSchemaContextImpl {
    private final SourceIndex sources = new SourceIndex();

    public void addSource(String source, DeclarationFile.Input input) {
        input.attach(this, source, sources);
    }

    static SchemaCompilationException invalid(String message) {
        return new SchemaCompilationException(INVALID_MODEL, message);
    }

    static SchemaCompilationException unsupported(String message) {
        return new SchemaCompilationException(UNSUPPORTED, message);
    }

    @Override
    public ValidatorResult validate() {
        throw new UnsupportedOperationException("Use compile() on a fresh declaration context");
    }

    public YangSchemaContext compile() {
        return new CompiledSchema(prepare(), sources.origins());
    }

    public GrammarPlan prepare() {
        if (getModules().isEmpty()) {
            throw invalid("Expected a module");
        }
        if (getParseResult().size() != getModules().size() || !getImportOnlyModules().isEmpty()) {
            throw unsupported("Expected one distinct main module per source");
        }
        Map<MainModule, Declaration> definitions = new LinkedHashMap<>();
        Map<String, URI> namespaces = new HashMap<>();
        for (Module module : getModules()) {
            if (!(module instanceof MainModule) || namespaces.containsKey(module.getArgStr())) {
                throw unsupported("Expected one revision per main module");
            }
            Declaration definition = sources.definition((MainModule) module);
            URI namespace;
            try {
                namespace = URI.create(definition.find(NAMESPACE).argument);
            } catch (IllegalArgumentException e) {
                throw invalid("Invalid module namespace at " + sources.position(definition.position));
            }
            if (namespaces.containsValue(namespace)) {
                throw invalid("Duplicate module namespace at " + sources.position(definition.position));
            }
            namespaces.put(module.getArgStr(), namespace);
            definitions.put((MainModule) module, definition);
        }
        // The legacy grammar phase can replace a generic unknown with a registered
        // implementation. Reject it before any implementation-specific callbacks run.
        for (Declaration definition : definitions.values()) {
            Map<String, URI> prefixes = new HashMap<>();
            prefixes.put(definition.find(PREFIX).argument, namespaces.get(definition.argument));
            for (Declaration child : definition.children) {
                if (child.kind != IMPORT) continue;
                Declaration prefix = child.find(PREFIX);
                URI namespace = namespaces.get(child.argument);
                if (prefix == null || namespace == null || prefixes.put(prefix.argument, namespace) != null) {
                    throw invalid("Unresolved import or duplicate prefix at " + sources.position(child.position));
                }
            }
            checkHandlers(definition, prefixes);
        }
        // Later legacy phases resolve modifiers, keys and XPath on a cloned tree.
        // At this point uses only have declaration edges, so run these checks on
        // the completed view tree in Modifiers and Bindings instead.
        buildDependencies();
        ValidatorResultBuilder diagnostics = new ValidatorResultBuilder();
        for (Module module : getModules()) {
            module.setContext(new YangContext(this, module));
            diagnostics.merge(module.init());
        }
        for (Module module : getModules()) {
            for (BuildPhase phase : new BuildPhase[]{BuildPhase.LINKAGE, BuildPhase.GRAMMAR, BuildPhase.SCHEMA_BUILD}) {
                ValidatorResult step = module.build(phase);
                diagnostics.merge(step);
                if (!step.isOk()) throw invalid(diagnostics.build().toString());
            }
        }
        sources.recordPathImports();
        for (Module module : getModules()) diagnostics.merge(module.afterValidate());
        ValidatorResult result = diagnostics.build();
        if (!result.isOk()) {
            throw invalid(result.toString());
        }
        return new GrammarPlan(definitions, getParseResult(), getSchemaNodeChildren(), result, sources);
    }

    private void checkHandlers(Declaration d, Map<String, URI> prefixes) {
        if (d.extensionKeyword != null) {
            String keyword = d.extensionKeyword;
            int colon = keyword.indexOf(':');
            URI namespace = colon < 0 ? null : prefixes.get(keyword.substring(0, colon));
            if (namespace == null) throw invalid("Unresolved extension " + keyword + " at " + sources.position(d.position));
            QName name = new QName(namespace, keyword.substring(colon + 1));
            if (YangStatementRegister.getInstance().getStatementParserPolicy(name) != null) {
                throw unsupported("Custom extension handler for " + keyword + " at " + sources.position(d.position));
            }
        }
        for (Declaration child : d.children) checkHandlers(child, prefixes);
    }
}
