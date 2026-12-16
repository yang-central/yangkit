package org.yangcentral.yangkit.model.impl.readonly;

import org.jaxen.JaxenException;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.restriction.LeafRef;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.type.Path;
import org.yangcentral.yangkit.model.api.stmt.type.RequireInstance;
import org.yangcentral.yangkit.model.api.validate.ValidatorResultBuilderFactory;
import org.yangcentral.yangkit.xpath.YangXPath;
import org.yangcentral.yangkit.xpath.impl.*;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

/** An expression returned to a caller can acquire an evaluation context.
 * Never publish a mutable XPath shared by two documents or two mount points. */
final class Expressions {
    private Expressions() {}

    static YangXPath create(StatementView expression, SchemaNode node) {
        try {
            YangXPath xpath = new YangXPathImpl(expression.getArgStr());
            if (node != null) xpath.setXPathContext(new YangXPathContext(expression.getContext(),
                    XPathUtil.getXPathContextNode(node), node));
            return xpath;
        } catch (JaxenException e) {
            throw invalid("Invalid XPath at " + expression.getElementPosition() + " " + e.getMessage());
        }
    }

    static void check(YangXPath expression, int kind) {
        YangXPathContext context = (YangXPathContext) expression.getXPathContext();
        YangXPathValidator validator = new YangXPathValidator(expression, context,
                new ValidatorResultBuilderFactory(), kind);
        ValidatorResult result = validator.visit(expression.getRootExpr(), context.getContextNode());
        if (!result.isOk()) throw invalid(result.toString());
        NodeView owner = (NodeView) context.getDefineNode();
        owner.module().schema.addWarnings(result);
    }
}

class WhenView extends DescribedView implements When {
    WhenView(Declaration d, StatementView parent) { super(d, parent); }
    public YangXPath getXPathExpression() { return Expressions.create(this, (SchemaNode) owner); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
}

abstract class ConstraintView extends DescribedView implements ErrorReporter {
    ConstraintView(Declaration d, StatementView parent) { super(d, parent); }
    public ErrorAppTagStmt getErrorAppTag() { return (ErrorAppTagStmt) field(ERRORAPPTAG); }
    public ErrorMessageStmt getErrorMessage() { return (ErrorMessageStmt) field(ERRORMESSAGE); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (getErrorMessage() != null) result.add(getErrorMessage());
        if (getErrorAppTag() != null) result.add(getErrorAppTag());
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
}

final class AppTagView extends StatementView implements ErrorAppTagStmt {
    AppTagView(Declaration d, StatementView p) { super(d, p); }
}
final class MessageView extends StatementView implements ErrorMessageStmt {
    MessageView(Declaration d, StatementView p) { super(d, p); }
}
final class MustView extends ConstraintView implements Must {
    private final ModuleView lexical;
    MustView(Declaration d, StatementView parent) { this(d, parent, parent.module()); }
    MustView(Declaration d, StatementView parent, ModuleView lexical) {
        super(d, parent);
        this.lexical = lexical;
    }
    @Override ModuleView module() { return lexical; }
    public YangXPath getXPathExpression() {
        SchemaNode target = owner instanceof ChangeView ? ((ChangeView) owner).getTarget() : (SchemaNode) owner;
        return Expressions.create(this, target);
    }
}

final class PathView extends StatementView implements Path {
    PathView(Declaration d, StatementView parent) { super(d, parent); }
    public YangXPath getXPathExpression() { return Expressions.create(this, ((TypeView) owner).site); }
}

final class RequireView extends StatementView implements RequireInstance {
    RequireView(Declaration d, StatementView parent) { super(d, parent); }
    public boolean value() { return Boolean.parseBoolean(getArgStr()); }
}

final class ReferenceValue implements LeafRef {
    private static final Declaration REQUIRED = Declaration.implicit(REQUIREINSTANCE, "true");
    private final TypeView type;
    ReferenceValue(TypeView type) { this.type = type; }
    public Typedef getDerived() { return type.getDerived(); }
    public Path getPath() { return (Path) type.field(PATH); }
    public Path getEffectivePath() { return (Path) type.getBuiltinType().field(PATH); }
    public RequireInstance getRequireInstance() { return (RequireInstance) type.field(REQUIREINSTANCE); }
    public RequireInstance getEffectiveRequireInstance() {
        for (TypeView t = type; t != null; t = t.getBaseType()) {
            if (t.find(REQUIREINSTANCE) != null) return (RequireInstance) t.field(REQUIREINSTANCE);
        }
        return new RequireView(REQUIRED, type);
    }
    public boolean isRequireInstance() { return getEffectiveRequireInstance().value(); }
    public TypedDataNode getReferencedNode() {
        if (type.site == null) return null;
        return type.module().schema.target(type.site, type.getBuiltinType().declaration);
    }
    public void setReferencedNode(TypedDataNode target) { throw StatementView.readOnly(); }
    public boolean evaluate(Object value) {
        TypedDataNode target = getReferencedNode();
        return target != null && TypeView.accepts(target.getType().getRestriction(), value);
    }
    TypedDataNode resolve() {
        Path path = getEffectivePath();
        if (path == null) throw invalid("Missing leafref path at " + type.getElementPosition());
        YangXPath xpath = path.getXPathExpression();
        if (!(xpath.getRootExpr() instanceof YangLocationPathImpl)) throw invalid("Invalid leafref " + path);
        Expressions.check(xpath, YangXPathValidator.VALIDATE_TYPE_LEAFREF);
        try {
            SchemaNode target = ((YangLocationPathImpl) xpath.getRootExpr())
                    .getTargetSchemaNode((YangXPathContext) xpath.getXPathContext());
            if (!(target instanceof TypedDataNode) || (isRequireInstance() && type.site.isConfig() && !target.isConfig())) {
                throw invalid("Invalid leafref " + path + " at " + type.site.getSchemaPath());
            }
            return (TypedDataNode) target;
        } catch (ModelException e) {
            throw invalid("Invalid leafref at " + type.site.getSchemaPath() + " " + e.getDescription());
        }
    }
}
