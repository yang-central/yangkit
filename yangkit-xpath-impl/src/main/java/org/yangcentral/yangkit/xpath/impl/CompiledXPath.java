package org.yangcentral.yangkit.xpath.impl;

import org.jaxen.JaxenException;
import org.jaxen.UnresolvableException;
import org.jaxen.VariableContext;
import org.jaxen.expr.Expr;
import org.jaxen.expr.XPathExpr;
import org.yangcentral.yangkit.common.api.BuilderFactory;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.stmt.ModelException;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.xpath.YangContextSupport;
import org.yangcentral.yangkit.xpath.YangXPathVisitorContext;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * An encapsulated expression tree. The Jaxen visitor API exposes mutable expressions,
 * so external visitors receive their own tree on first inspection.
 */
public final class CompiledXPath {
    private final String text;
    private final XPathExpr tree;

    public CompiledXPath(String text) throws JaxenException {
        this.text = text;
        tree = YangXPathImpl.parse(text);
    }

    /** Lexical module bindings. No schema node, document or current() value. */
    public static final class Bindings {
        private static final VariableContext NO_VARIABLES = (uri, prefix, name) -> {
            throw new UnresolvableException("Undefined variable " + name);
        };
        private final YangContextSupport defaults;

        public Bindings(Map<String, String> prefixes, String version) {
            Map<String, String> names = new HashMap<>(prefixes);
            defaults = new YangContextSupport(names::get, YangFunctionContext.getInstance(version),
                    NO_VARIABLES, YangDocumentNavigator.getInstance());
        }
    }

    public Bound bind(Bindings bindings, Supplier<YangXPathContext> context) {
        return new Bound(this, bindings, context);
    }

    public static final class Bound extends YangXPathImpl {
        private final Expr root;
        private Supplier<YangXPathContext> context;
        private Bindings bindings;
        private Expr visitorTree;

        private Bound(CompiledXPath plan, Bindings bindings, Supplier<YangXPathContext> context) {
            super(plan.text, plan.tree);
            root = plan.tree.getRootExpr();
            this.context = context;
            this.bindings = bindings;
        }

        /** Validate without exposing the plan to arbitrary Jaxen visitors. */
        public ValidatorResult validate(BuilderFactory<ValidatorResult> factory, int kind) {
            YangXPathContext site = getXPathContext();
            YangXPathValidator validator = new YangXPathValidator(this, site, factory, kind);
            return validator.visit(root, site.getContextNode());
        }

        public SchemaNode resolvePath() throws ModelException {
            return root instanceof YangLocationPathImpl
                    ? ((YangLocationPathImpl) root).getTargetSchemaNode(getXPathContext()) : null;
        }

        @Override
        public synchronized Expr getRootExpr() {
            if (visitorTree == null) {
                try {
                    // Visitors may set strictPath or edit steps. Build their private
                    // tree only on inspection, never for ordinary data evaluation.
                    visitorTree = parse(toString()).getRootExpr();
                } catch (JaxenException e) {
                    throw new IllegalStateException("Cannot inspect compiled XPath", e);
                }
            }
            return visitorTree;
        }

        @Override
        public synchronized YangXPathContext getXPathContext() {
            if (context != null) {
                super.setXPathContext(context.get());
                context = null;
            }
            return super.getXPathContext();
        }

        @Override
        public synchronized void setXPathContext(YangXPathVisitorContext context) {
            this.context = null;
            this.bindings = null;
            super.setXPathContext(context);
        }

        @Override
        YangContextSupport evaluationBindings() {
            return bindings == null ? super.evaluationBindings() : bindings.defaults;
        }

        @Override
        public YangContextSupport getContextSupport() {
            // Public setters such as addNamespace must edit a private copy.
            getXPathContext();
            return super.getContextSupport();
        }
    }
}
