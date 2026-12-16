package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.*;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

/** Metadata wrappers are short-lived. Only schema nodes and groupings have stable identity. */
abstract class StatementView implements YangStatement {
    final Declaration declaration;
    final StatementView owner;

    StatementView(Declaration declaration, StatementView owner) {
        this.declaration = declaration;
        this.owner = owner;
    }

    static UnsupportedOperationException readOnly() {
        return new UnsupportedOperationException("Compiled schema is read-only");
    }

    ModuleView module() { return owner.module(); }
    ModuleView effectiveModule() { return owner.effectiveModule(); }
    GroupingView scope() { return owner == null ? null : owner.scope(); }
    public YangContext getContext() { return new ViewContext(this); }
    public QName getYangKeyword() { return declaration.kind.getQName(); }
    @Override
    public String toString() {
        return (declaration.kind == null ? declaration.extensionKeyword : declaration.kind.getKeyword()) + (getArgStr() == null ? "" : " " + getArgStr());
    }
    public String getArgStr() { return declaration.argument; }
    final Position positionOf(Declaration d) { return module().schema.position(d.position); }
    public Position getElementPosition() {
        return declaration.position == null && owner != null ? owner.getElementPosition() : positionOf(declaration);
    }
    public YangStatement getParentStatement() { return owner; }
    public YangStatement clonedBy() {
        if (owner == null || declaration.position == null) return null;
        StatementView original = (StatementView) owner.clonedBy();
        return original == null ? null : original.child(declaration);
    }

    final <T> List<T> declared(Class<T> type, YangBuiltinKeyword keyword) {
        if (declaration.find(keyword) == null) return Collections.emptyList();
        List<T> result = new ArrayList<>();
        for (Declaration d : declaration.children) if (d.kind == keyword) result.add(type.cast(child(d)));
        return Collections.unmodifiableList(result);
    }

    StatementView child(Declaration child) {
        return child.extensionKeyword != null ? new UnknownView(child, this) : Metadata.create(child, this);
    }

    Declaration find(YangBuiltinKeyword keyword) { return declaration.find(keyword); }

    final StatementView field(YangBuiltinKeyword keyword) {
        Declaration child = find(keyword);
        return child == null ? null : child(child);
    }

    final StatementView effective(Declaration fallback) {
        StatementView actual = field(fallback.kind);
        return actual != null ? actual : Metadata.create(fallback, this);
    }

    public List<YangElement> getSubElements() {
        List<YangElement> result = new ArrayList<>();
        for (Declaration item : declaration.children) {
            if (item.isComment()) {
                if (clonedBy() == null) result.add(item.comment(positionOf(item)));
            } else {
                result.add(child(item));
            }
        }
        return Collections.unmodifiableList(result);
    }

    public List<YangStatement> getSubStatement(QName keyword) {
        List<YangStatement> result = new ArrayList<>();
        for (Declaration item : declaration.children) {
            if (item.isComment()) continue;
            if (item.kind != null) {
                if (item.kind.getQName().equals(keyword)) result.add(child(item));
            } else {
                StatementView view = child(item);
                if (view.getYangKeyword().equals(keyword)) result.add(view);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public YangStatement getSubStatement(QName keyword, String arg) {
        for (YangStatement statement : getSubStatement(keyword)) {
            if (arg == null || Objects.equals(arg, statement.getArgStr())) return statement;
        }
        return null;
    }

    public int getChildIndex(YangElement element) {
        if (!(element instanceof StatementView)) return -1;
        StatementView view = (StatementView) element;
        if (view.owner != this && !(view.owner instanceof CaseView && ((CaseView) view.owner).isShortCase()
                && view.owner.owner == this)) return -1;
        int index = 0;
        for (Declaration item : declaration.children) {
            if (item == view.declaration) return index;
            if (!item.isComment() || clonedBy() == null) index++;
        }
        return -1;
    }

    public List<YangStatement> getEffectiveSubStatements() { return Collections.unmodifiableList(getUnknowns()); }
    public List<YangUnknown> getUnknowns() { return getUnknowns(null); }
    public List<YangUnknown> getUnknowns(QName keyword) {
        if (!declaration.hasExtensions) return Collections.emptyList();
        List<YangUnknown> result = new ArrayList<>();
        for (Declaration d : declaration.children) {
            if (d.extensionKeyword == null) continue;
            YangUnknown unknown = new UnknownView(d, this);
            if (keyword == null || keyword.equals(unknown.getYangKeyword())) result.add(unknown);
        }
        return Collections.unmodifiableList(result);
    }
    public YangUnknown getUnknown(QName keyword, String arg) {
        for (YangUnknown unknown : getUnknowns(keyword)) {
            if (arg == null || Objects.equals(unknown.getArgStr(), arg)) return unknown;
        }
        return null;
    }
    public boolean changed() { return false; }
    public boolean isErrorStatement() { return false; }
    @SuppressWarnings("unchecked")
    public <T extends YangStatement> T getSelf() { return (T) this; }
    public ValidatorResult validate() { return new ValidatorResultBuilder().build(); }
    public ValidatorResult getValidateResult() { return validate(); }
    public ValidatorResult afterValidate() { return validate(); }
    public YangStatement clone() { throw readOnly(); }
    public ValidatorResult init() { throw readOnly(); }
    public ValidatorResult build() { throw readOnly(); }
    public ValidatorResult build(BuildPhase phase) { throw readOnly(); }
    public boolean checkChild(YangStatement child) { throw readOnly(); }
    public void clearValidateResult() { throw readOnly(); }
    public void setValidateResult(ValidatorResult result) { throw readOnly(); }
    public void setParentStatement(YangStatement parent) { throw readOnly(); }
    public void setContext(YangContext context) { throw readOnly(); }
    public void setElementPosition(Position position) { throw readOnly(); }
    public void setArgStr(String value) { throw readOnly(); }
    public void setErrorStatement(boolean error) { throw readOnly(); }
    public boolean addChild(YangElement child) { throw readOnly(); }
    public boolean addChild(int index, YangElement child) { throw readOnly(); }
    public boolean updateChild(YangStatement child) { throw readOnly(); }
    public boolean updateChild(int index, YangElement child) { throw readOnly(); }
    public boolean removeChild(YangElement child) { throw readOnly(); }
    public void setChildren(List<YangElement> children) { throw readOnly(); }
    public void clear() { throw readOnly(); }
}

abstract class DescribedView extends StatementView implements MetaDef {
    DescribedView(Declaration declaration, StatementView owner) { super(declaration, owner); }
    public Description getDescription() { return (Description) field(DESCRIPTION); }
    public Reference getReference() { return (Reference) field(REFERENCE); }
    public void setDescription(Description description) { throw readOnly(); }
    public void setReference(Reference reference) { throw readOnly(); }
}

abstract class EntityView extends DescribedView implements Entity {
    EntityView(Declaration declaration, StatementView owner) { super(declaration, owner); }
    public StatusStmt getStatus() { return (StatusStmt) field(STATUS); }
    public Status getEffectiveStatus() { return getStatus() == null ? Status.CURRENT : getStatus().getStatus(); }

    void appendMetadata(List<YangStatement> result) {
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        result.add(effective(Declaration.CURRENT));
        result.addAll(getUnknowns());
    }
}
