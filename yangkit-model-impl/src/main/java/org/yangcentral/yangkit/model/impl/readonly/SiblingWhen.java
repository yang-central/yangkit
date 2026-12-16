package org.yangcentral.yangkit.model.impl.readonly;

import org.jaxen.JaxenException;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.xpath.YangXPath;
import org.yangcentral.yangkit.xpath.impl.XPathUtil;
import org.yangcentral.yangkit.xpath.impl.YangXPathContext;
import org.yangcentral.yangkit.xpath.impl.YangXPathImpl;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

/** M2 handles only a leaf comparing a sibling to a string literal. */
final class SiblingWhen extends DescribedView implements When {
    private static final Pattern EQUALITY = Pattern.compile(
            "\\s*\\.\\./([a-zA-Z_][a-zA-Z0-9_.-]*)\\s*=\\s*(?:'[^']*'|\"[^\"]*\")\\s*");

    SiblingWhen(Declaration d, StatementView parent) { super(d, parent); }
    static boolean supports(String expression) { return expression != null && EQUALITY.matcher(expression).matches(); }

    static void checkTree(SchemaNodeContainer root) {
        for (SchemaNode node : root.getSchemaNodeChildren()) {
            if (node instanceof SchemaNodeContainer) checkTree((SchemaNodeContainer) node);
            if (!(node instanceof Leaf)) continue;
            Leaf leaf = (Leaf) node;
            if (leaf.getWhen() == null) continue;
            Set<Leaf> seen = new HashSet<>();
            while (leaf.getWhen() != null) {
                if (!seen.add(leaf)) throw invalid("Circular when at " + leaf.getSchemaPath());
                Matcher match = EQUALITY.matcher(leaf.getWhen().getArgStr());
                if (!match.matches()) throw invalid("Invalid when at " + leaf.getSchemaPath());
                QName name = new QName(leaf.getIdentifier().getNamespace(), match.group(1));
                DataNode sibling = leaf.getClosestAncestorNode().getDataNodeChild(name);
                if (!(sibling instanceof Leaf)) throw invalid("Missing sibling " + match.group(1) + " at " + leaf.getSchemaPath());
                leaf = (Leaf) sibling;
            }
        }
    }

    public YangXPath getXPathExpression() {
        try {
            SchemaNode node = (SchemaNode) owner;
            YangXPath xpath = new YangXPathImpl(getArgStr());
            xpath.setXPathContext(new YangXPathContext(getContext(), XPathUtil.getXPathContextNode(node), node));
            return xpath;
        } catch (JaxenException e) {
            throw invalid("Invalid when at " + getElementPosition());
        }
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
}
