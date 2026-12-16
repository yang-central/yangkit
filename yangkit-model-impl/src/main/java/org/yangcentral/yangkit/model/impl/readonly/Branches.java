package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Uses and augment retain schema identity but are transparent to data navigation. */
interface Branch extends SchemaNodeContainer {
    @Override
    default SchemaNode getSchemaNodeChild(QName name) {
        for (SchemaNode child : getSchemaNodeChildren()) {
            if (child.getIdentifier().equals(name)) return child;
        }
        return null;
    }

    @Override
    default DataNode getDataNodeChild(QName name) {
        for (SchemaNode child : getSchemaNodeChildren()) {
            if (child instanceof VirtualSchemaNode || child instanceof Choice || child instanceof Case) {
                DataNode nested = ((SchemaNodeContainer) child).getDataNodeChild(name);
                if (nested != null) return nested;
            } else if (child instanceof DataNode && child.getIdentifier().equals(name)) {
                return (DataNode) child;
            }
        }
        return null;
    }

    @Override
    default List<DataNode> getDataNodeChildren() {
        List<DataNode> result = new ArrayList<>();
        for (SchemaNode child : getSchemaNodeChildren()) {
            if (child instanceof VirtualSchemaNode || child instanceof Choice || child instanceof Case) result.addAll(((SchemaNodeContainer) child).getDataNodeChildren());
            else if (child instanceof DataNode) result.add((DataNode) child);
        }
        return Collections.unmodifiableList(result);
    }

    default List<SchemaNode> getTreeNodeChildren() {
        List<SchemaNode> result = new ArrayList<>();
        for (SchemaNode node : getSchemaNodeChildren()) {
            if (node instanceof VirtualSchemaNode || node instanceof Choice || node instanceof Case) result.addAll(((SchemaNodeContainer) node).getTreeNodeChildren());
            else if (node instanceof TreeNode) result.add(node);
        }
        return Collections.unmodifiableList(result);
    }
    default SchemaNode getTreeNodeChild(QName name) {
        for (SchemaNode node : getSchemaNodeChildren()) {
            if (node instanceof VirtualSchemaNode || node instanceof Choice || node instanceof Case) {
                SchemaNode child = ((SchemaNodeContainer) node).getTreeNodeChild(name);
                if (child != null) return child;
            } else if (node instanceof TreeNode && node.getIdentifier().equals(name)) return node;
        }
        return null;
    }
    default List<SchemaNode> getEffectiveSchemaNodeChildren(boolean ignoreNamespace) {
        List<SchemaNode> result = new ArrayList<>();
        for (SchemaNode node : getSchemaNodeChildren()) {
            if (!node.isActive()) continue;
            if (!ignoreNamespace && this instanceof StatementView
                    && !((StatementView) this).effectiveModule().binding.getUri().equals(node.getIdentifier().getNamespace())) continue;
            if (node instanceof VirtualSchemaNode) {
                result.addAll(((SchemaNodeContainer) node).getEffectiveSchemaNodeChildren(ignoreNamespace));
            } else result.add(node);
        }
        return Collections.unmodifiableList(result);
    }
    default SchemaNode getMandatoryDescendant() {
        for (SchemaNode node : getSchemaNodeChildren()) {
            if (!node.isActive()) continue;
            if (node instanceof MandatorySupport || node instanceof MultiInstancesDataNode) {
                if (node.isMandatory()) return node;
            } else if (node instanceof VirtualSchemaNode || node instanceof Case
                    || (node instanceof Container && !((Container) node).isPresence())) {
                SchemaNode nested = ((SchemaNodeContainer) node).getMandatoryDescendant();
                if (nested != null) return nested;
            }
        }
        return null;
    }
    default ValidatorResult addSchemaNodeChild(SchemaNode child) { throw readOnly(); }
    default ValidatorResult addSchemaNodeChildren(List<SchemaNode> children) { throw readOnly(); }
    default void removeSchemaNodeChild(SchemaNode node) { throw readOnly(); }
    default void removeSchemaNodeChild(QName name) { throw readOnly(); }
}

interface Definitions extends DataDefContainer, TypedefContainer, GroupingDefContainer, NotificationContainer {
    default DataDefinition getDataDefChild(String name) {
        for (DataDefinition child : getDataDefChildren()) {
            if (child.getArgStr().equals(name)) return child;
        }
        return null;
    }
    default ValidatorResult addDataDefChild(DataDefinition child) { throw readOnly(); }
    default List<Typedef> getTypedefs() { return Collections.emptyList(); }
    default Typedef getTypedef(int index) { return getTypedefs().get(index); }
    default Typedef getTypedef(String name) { return null; }
    default List<Grouping> getGroupings() { return Collections.emptyList(); }
    default Grouping getGrouping(String name) { return null; }
    default List<Notification> getNotifications() {
        return ((StatementView) this).declared(Notification.class, org.yangcentral.yangkit.base.YangBuiltinKeyword.NOTIFICATION);
    }
    default Notification getNotification(String name) {
        for (Notification n : getNotifications()) if (n.getArgStr().equals(name)) return n;
        return null;
    }
    default ValidatorResult addNotification(Notification notification) { throw readOnly(); }
}

interface DeclaredActions extends ActionContainer {
    default List<Action> getActions() {
        return ((StatementView) this).declared(Action.class, org.yangcentral.yangkit.base.YangBuiltinKeyword.ACTION);
    }
    default Action getAction(String name) {
        for (Action action : getActions()) if (action.getArgStr().equals(name)) return action;
        return null;
    }
    default ValidatorResult addAction(Action action) { throw readOnly(); }
}
