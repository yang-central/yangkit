package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.unsupported;

/** Source-only data. No parser statement, YangContext, or instance reference. */
final class Declaration {
    final YangBuiltinKeyword kind;
    final String argument;
    final Position position;
    final List<Declaration> children;
    final boolean blockComment;

    private Declaration(YangBuiltinKeyword kind, String argument, Position position,
                        List<Declaration> children, boolean blockComment) {
        this.kind = kind;
        this.argument = argument;
        this.position = position;
        this.children = children;
        this.blockComment = blockComment;
    }

    // Implicit statements take their source position from the owning view.
    static final Declaration VERSION_1 = implicit(YANGVERSION, "1");
    static final Declaration CURRENT = implicit(STATUS, "current");
    static final Declaration OPTIONAL = implicit(MANDATORY, "false");
    static final Declaration CONFIG_TRUE = implicit(CONFIG, "true");
    static final Declaration CONFIG_FALSE = implicit(CONFIG, "false");

    private static Declaration implicit(YangBuiltinKeyword kind, String value) {
        return new Declaration(kind, value, null, Collections.emptyList(), false);
    }

    static Declaration capture(YangElement element, boolean inGrouping) {
        if (element instanceof YangComment) {
            YangComment comment = (YangComment) element;
            return new Declaration(null, comment.getComment(), comment.getElementPosition(),
                    Collections.emptyList(), comment.isMultiComment());
        }
        if (!(element instanceof YangBuiltinStatement)) {
            throw unsupported("Extension at " + element.getElementPosition());
        }
        YangStatement statement = (YangStatement) element;
        YangBuiltinKeyword keyword = YangBuiltinKeyword.from(statement.getYangKeyword());
        String arg = statement.getArgStr();
        if (keyword == null) {
            throw unsupported("Unknown keyword at " + element.getElementPosition());
        }
        switch (keyword) {
            case GROUPING:
                if (!(statement.getParentStatement() instanceof MainModule)) {
                    throw unsupported("Local grouping " + arg);
                }
                break;
            case USES:
                if (inGrouping) {
                    throw unsupported("Nested uses " + arg);
                }
                break;
            case TYPE:
                if (!"string".equals(arg) && !"boolean".equals(arg)) {
                    throw unsupported("Type " + arg + " at " + element.getElementPosition());
                }
                break;
            case MODULE: case NAMESPACE: case PREFIX: case YANGVERSION: case REVISION:
            case CONTAINER: case LEAF: case DESCRIPTION: case REFERENCE: case STATUS:
                break;
            case MANDATORY: case CONFIG:
                requireBoolean(arg, element.getElementPosition());
                break;
            case DEFAULT: case PRESENCE: case UNITS:
            case CONTACT: case ORGANIZATION:
                break;
            default:
                throw unsupported(keyword.getKeyword() + " at " + element.getElementPosition());
        }
        List<Declaration> children = new ArrayList<>();
        for (YangElement child : statement.getSubElements()) {
            children.add(capture(child, inGrouping || keyword == GROUPING));
        }
        Declaration result = new Declaration(keyword, arg, element.getElementPosition(),
                Collections.unmodifiableList(children), false);
        if (keyword == MODULE && (result.find(NAMESPACE) == null || result.find(PREFIX) == null)) {
            throw invalid("Missing namespace or prefix at " + result.position);
        }
        if (keyword == LEAF) result.checkLeaf();
        return result;
    }

    private static void requireBoolean(String value, Position position) {
        if (!"true".equals(value) && !"false".equals(value)) {
            throw invalid("Expected true or false at " + position);
        }
    }

    private void checkLeaf() {
        Declaration type = find(TYPE);
        if (type == null) throw invalid("Missing type at " + position);
        Declaration value = find(DEFAULT);
        if (value == null) return;
        Declaration mandatory = find(MANDATORY);
        if (mandatory != null && "true".equals(mandatory.argument)) {
            throw invalid("Mandatory leaf cannot have a default at " + position);
        }
        if ("boolean".equals(type.argument)) requireBoolean(value.argument, value.position);
    }

    Declaration find(YangBuiltinKeyword keyword) {
        for (int i = 0; i < children.size(); i++) {
            Declaration child = children.get(i);
            if (child.kind == keyword) return child;
        }
        return null;
    }

    boolean isNode() {
        return kind == CONTAINER || kind == LEAF || kind == USES;
    }

    YangComment comment() {
        YangComment copy = new YangComment();
        copy.setComment(argument);
        copy.setElementPosition(position);
        copy.setMultiComment(blockComment);
        return copy;
    }
}
