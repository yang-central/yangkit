package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.impl.stmt.DefaultYangUnknown;
import org.yangcentral.yangkit.xpath.impl.CompiledXPath;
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
    final String extensionKeyword;
    final boolean hasExtensions;
    final boolean containsExtensions;
    final EnumValues.Table enumValues;
    final Bounds.Regex regex;
    final CompiledXPath xpath;

    private Declaration(YangBuiltinKeyword kind, String argument, Position position,
                        List<Declaration> children, boolean blockComment, String extensionKeyword) {
        this(kind, argument, position, children, blockComment, extensionKeyword, true);
    }

    private Declaration(YangBuiltinKeyword kind, String argument, Position position,
                        List<Declaration> children, boolean blockComment, String extensionKeyword, boolean compile) {
        this.extensionKeyword = extensionKeyword;
        boolean extensions = false;
        for (Declaration child : children) extensions |= child.extensionKeyword != null;
        hasExtensions = extensions;
        for (Declaration child : children) extensions |= child.containsExtensions;
        containsExtensions = extensions;
        this.kind = kind;
        this.argument = argument;
        this.position = position;
        this.children = children;
        xpath = compile && (kind == WHEN || kind == MUST || kind == PATH) ? Expressions.compile(this) : null;
        regex = compile && kind == PATTERN ? new Bounds.Regex(this) : null;
        enumValues = compile && kind == TYPE && "enumeration".equals(argument) ? new EnumValues.Table(this) : null;
        this.blockComment = blockComment;
    }

    // Implicit statements take their source position from the owning view.
    static final Declaration VERSION_1 = implicit(YANGVERSION, "1");
    static final Declaration CURRENT = implicit(STATUS, "current");
    static final Declaration OPTIONAL = implicit(MANDATORY, "false");
    static final Declaration CONFIG_TRUE = implicit(CONFIG, "true");
    static final Declaration CONFIG_FALSE = implicit(CONFIG, "false");

    static final Declaration MIN_ZERO = implicit(MINELEMENTS, "0");
    static final Declaration MAX_UNBOUNDED = implicit(MAXELEMENTS, "unbounded");
    static final Declaration SYSTEM = implicit(ORDEREDBY, "system");
    static final Declaration YIN_FALSE = implicit(YINELEMENT, "false");

    static Declaration shortCase(Declaration child) {
        return new Declaration(CASE, child.argument, child.position, Collections.singletonList(child), false, null);
    }

    static Declaration implicit(YangBuiltinKeyword kind, String value) {
        return new Declaration(kind, value, null, Collections.emptyList(), false, null);
    }

    static Declaration capture(YangElement element, SourceIndex sources) {
        Declaration declaration = captureElement(element, sources);
        if (sources != null && element instanceof YangStatement) sources.put((YangStatement) element, declaration);
        return declaration;
    }

    // Editable contexts run all semantic checks later, during their own validate().
    static Declaration syntax(YangElement element) {
        if (element instanceof YangComment) return capture(element, null);
        YangStatement statement = (YangStatement) element;
        String extension = null;
        YangBuiltinKeyword keyword = null;
        if (element.getClass() == DefaultYangUnknown.class) {
            extension = ((YangUnknown) statement).getKeyword();
        } else if (element instanceof YangBuiltinStatement) {
            keyword = YangBuiltinKeyword.from(statement.getYangKeyword());
        }
        if (keyword == null && extension == null) throw unsupported("Unknown handler at " + element.getElementPosition());
        List<Declaration> children = new ArrayList<>();
        for (YangElement child : statement.getSubElements()) children.add(syntax(child));
        return new Declaration(keyword, statement.getArgStr(), element.getElementPosition(),
                Collections.unmodifiableList(children), false, extension, false);
    }

    private static Declaration captureElement(YangElement element, SourceIndex sources) {
        if (element instanceof YangComment) {
            YangComment comment = (YangComment) element;
            return new Declaration(null, comment.getComment(), comment.getElementPosition(),
                    Collections.emptyList(), comment.isMultiComment(), null);
        }
        if (element instanceof YangUnknown) {
            if (element.getClass() != DefaultYangUnknown.class) {
                throw unsupported("Custom extension handler at " + element.getElementPosition());
            }
            YangUnknown unknown = (YangUnknown) element;
            List<Declaration> children = new ArrayList<>();
            for (YangElement child : unknown.getSubElements()) {
                if (!(child instanceof YangUnknown || child instanceof YangComment || child instanceof org.yangcentral.yangkit.model.api.stmt.type.YangEnum)) {
                    throw unsupported("Built-in inside extension at " + child.getElementPosition());
                }
                children.add(capture(child, sources));
            }
            return new Declaration(null, unknown.getArgStr(), unknown.getElementPosition(),
                    Collections.unmodifiableList(children), false, unknown.getKeyword());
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
        if (arg == null && (keyword == INPUT || keyword == OUTPUT)) arg = keyword.getKeyword();
        if (arg == null) throw invalid("Missing argument for " + keyword.getKeyword() + " at " + element.getElementPosition());
        switch (keyword) {
            case GROUPING:
                if (!(statement.getParentStatement() instanceof MainModule)) {
                    throw unsupported("Local grouping " + arg);
                }
                break;
            case USES: case LIST: case KEY: case UNIQUE: case ORDEREDBY:
            case ENUM: case VALUE: case IMPORT: case REVISIONDATE: case EXTENSION: case ARGUMENT:
                break;
            case MINELEMENTS: case MAXELEMENTS:
                if (keyword == MAXELEMENTS && "unbounded".equals(arg)) break;
                try {
                    int limit = Integer.parseInt(arg);
                    if (limit < 0 || (limit == 0 && keyword == MAXELEMENTS)) throw new NumberFormatException();
                } catch (NumberFormatException e) {
                    throw invalid("Invalid element limit at " + element.getElementPosition());
                }
                break;
            case TYPEDEF:
                if (!(statement.getParentStatement() instanceof MainModule)) throw unsupported("Local typedef " + arg);
                break;
            case CHOICE: case CASE: case WHEN: case MUST: case LEAFLIST: case PATH:
            case LENGTH: case PATTERN: case RANGE: case ERRORAPPTAG: case ERRORMESSAGE:
            case AUGMENT: case REFINE: case DEVIATION: case DEVIATE:
            case ACTION: case RPC: case INPUT: case OUTPUT: case NOTIFICATION:
                break;
            case TYPE:
                if (org.yangcentral.yangkit.model.api.restriction.BuiltinType.getBuiltinType(arg) != null
                        && !TypeView.supports(arg)) throw unsupported("Type " + arg + " at " + element.getElementPosition());
                break;
            case MODULE: case NAMESPACE: case PREFIX: case YANGVERSION: case REVISION:
            case CONTAINER: case LEAF: case DESCRIPTION: case REFERENCE: case STATUS:
                break;
            case REQUIREINSTANCE: case MANDATORY: case CONFIG: case YINELEMENT:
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
            children.add(capture(child, sources));
        }
        Declaration result = new Declaration(keyword, arg, element.getElementPosition(),
                Collections.unmodifiableList(children), false, null);
        if (keyword == MODULE && (result.find(NAMESPACE) == null || result.find(PREFIX) == null)) {
            throw invalid("Missing namespace or prefix at " + result.position);
        }
        if (keyword == TYPE && result.find(ENUM) != null && TypeView.supports(arg) && result.enumValues == null) {
            throw invalid("enum on non-enumeration type at " + result.position);
        }
        if (keyword == LEAF || keyword == LEAFLIST || keyword == TYPEDEF) result.checkLeaf();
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
        if ("uint32".equals(type.argument)) Metadata.uint32(value);
        if ("enumeration".equals(type.argument) && !type.enumValues.numbers.containsKey(value.argument)) {
            throw invalid("Unknown enum default at " + value.position);
        }
    }

    Declaration find(YangBuiltinKeyword keyword) {
        for (int i = 0; i < children.size(); i++) {
            Declaration child = children.get(i);
            if (child.kind == keyword) return child;
        }
        return null;
    }

    boolean isComment() { return kind == null && extensionKeyword == null; }

    boolean isNode() {
        return kind == CONTAINER || kind == LIST || kind == LEAF || kind == LEAFLIST || kind == USES
                || kind == CHOICE || kind == CASE || kind == ACTION || kind == NOTIFICATION || kind == RPC;
    }

    YangComment comment(Position position) {
        YangComment copy = new YangComment();
        copy.setComment(argument);
        copy.setElementPosition(position);
        copy.setMultiComment(blockComment);
        return copy;
    }
}
