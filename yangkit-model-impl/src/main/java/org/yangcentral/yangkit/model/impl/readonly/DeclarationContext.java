package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.YangElement;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.MainModule;
import org.yangcentral.yangkit.model.impl.schema.YangSchemaContextImpl;

import java.util.List;

import static org.yangcentral.yangkit.model.api.schema.SchemaCompilationException.Reason.*;

/**
 * One-shot parser target. Only the declaration graph is validated here. The binder
 * checks placement constraints and publishes a separate graph with no back references.
 */
public final class DeclarationContext extends YangSchemaContextImpl {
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
        if (getModules().isEmpty()) {
            throw invalid("Expected a module");
        }
        if (getParseResult().size() != 1 || getModules().size() != 1 || !getImportOnlyModules().isEmpty()
                || !(getModules().get(0) instanceof MainModule)) {
            throw unsupported("Read-only compilation currently supports one main module");
        }
        MainModule module = (MainModule) getModules().get(0);
        String source = getParseResult().keySet().iterator().next();
        List<YangElement> file = getParseResult().get(source);
        Declaration definition = Declaration.capture(module, false);
        ValidatorResult result = super.validate();
        if (!result.isOk()) {
            throw invalid(result.toString());
        }
        return new CompiledSchema(definition, module, source, file, result);
    }
}
