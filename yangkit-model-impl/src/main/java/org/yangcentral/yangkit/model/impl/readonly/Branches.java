package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** For this subset the only transparent tree edge is uses. */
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
            if (child instanceof Uses) {
                DataNode nested = ((Uses) child).getDataNodeChild(name);
                if (nested != null) return nested;
            } else if (child.getIdentifier().equals(name)) {
                return (DataNode) child;
            }
        }
        return null;
    }

    @Override
    default List<DataNode> getDataNodeChildren() {
        List<DataNode> result = new ArrayList<>();
        for (SchemaNode child : getSchemaNodeChildren()) {
            if (child instanceof Uses) result.addAll(((Uses) child).getDataNodeChildren());
            else result.add((DataNode) child);
        }
        return Collections.unmodifiableList(result);
    }

    default List<SchemaNode> getTreeNodeChildren() {
        return Collections.unmodifiableList(getDataNodeChildren());
    }
    default SchemaNode getTreeNodeChild(QName name) { return getDataNodeChild(name); }
    default List<SchemaNode> getEffectiveSchemaNodeChildren(boolean ignoreNamespace) {
        return getTreeNodeChildren();
    }
    default SchemaNode getMandatoryDescendant() {
        for (DataNode node : getDataNodeChildren()) {
            if ((node instanceof Leaf || node instanceof YangList) && node.isMandatory()) return node;
            if (node instanceof Container && !((Container) node).isPresence()) {
                SchemaNode nested = ((Container) node).getMandatoryDescendant();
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
    default List<Notification> getNotifications() { return Collections.emptyList(); }
    default Notification getNotification(String name) { return null; }
    default ValidatorResult addNotification(Notification notification) { throw readOnly(); }
}

interface NoActions extends ActionContainer {
    default List<Action> getActions() { return Collections.emptyList(); }
    default Action getAction(String name) { return null; }
    default ValidatorResult addAction(Action action) { throw readOnly(); }
}
