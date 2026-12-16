package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.YangContext;
import org.yangcentral.yangkit.base.YangSpecification;
import org.yangcentral.yangkit.common.api.Namespace;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Created only on explicit getContext calls. No caches are stored on individual nodes. */
final class ViewContext extends YangContext {
    ViewContext(StatementView view) {
        super(view.module().schema, view.module());
        super.setSelf(view);
        super.setNamespace(view.effectiveModule().binding);
        super.setCurGrouping(view instanceof GroupingView ? null : view.scope());
    }

    // The global grammar and its nested statement definitions are mutable.
    public YangSpecification getYangSpecification() { return super.getYangSpecification().copyBuiltins(); }
    public void setSchemaContext(YangSchemaContext schema) { throw readOnly(); }
    public void setCurModule(Module module) { throw readOnly(); }
    public void setCurGrouping(Grouping grouping) { throw readOnly(); }
    public void setNamespace(Namespace namespace) { throw readOnly(); }
    public void setSelf(YangStatement self) { throw readOnly(); }
    public void merge(YangContext other) { throw readOnly(); }
    public Grouping getGrouping(String name) { return getCurModule().getGrouping(name); }
    public Map<String, Grouping> getGroupingIdentifierCache() {
        return getSelf() instanceof ModuleView
                ? Collections.unmodifiableMap(((ModuleView) getSelf()).groups) : Collections.emptyMap();
    }
    public Map<String, SchemaNode> getSchemaNodeIdentifierCache() {
        if (!(getSelf() instanceof DataDefContainer)) return Collections.emptyMap();
        Map<String, SchemaNode> result = new LinkedHashMap<>();
        for (DataDefinition node : ((DataDefContainer) getSelf()).getDataDefChildren()) {
            result.put(node.getArgStr(), node);
        }
        return Collections.unmodifiableMap(result);
    }
    public Typedef getTypedef(String name) { return getCurModule().getTypedef(name); }
    public Map<String, Typedef> getTypedefIdentifierCache() {
        return getSelf() instanceof ModuleView ? Collections.unmodifiableMap(((ModuleView) getSelf()).typedefs)
                : Collections.emptyMap();
    }
    public Map<String, Extension> getExtensionCache() {
        return getSelf() instanceof ModuleView ? Collections.unmodifiableMap(((ModuleView) getSelf()).extensions)
                : Collections.emptyMap();
    }
    public Map<String, Feature> getFeatureCache() { return Collections.emptyMap(); }
    public Map<String, Identity> getIdentityCache() { return Collections.emptyMap(); }
}
