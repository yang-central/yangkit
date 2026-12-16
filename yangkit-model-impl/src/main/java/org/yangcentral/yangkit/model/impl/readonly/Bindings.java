package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.xpath.impl.YangXPathValidator;

import java.util.*;

import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.invalid;

/** Compilation-only traversal. Keep only leafref endpoints on the published context. */
final class Bindings {
    private final CompiledSchema schema;
    private final Map<TypedDataNode, Map<Declaration, TypedDataNode>> targets;
    private final Set<NodeView> checking = new HashSet<>();
    private final Set<NodeView> checked = new HashSet<>();
    private final Set<Typedef> resolving = new HashSet<>();
    private final Set<Typedef> resolved = new HashSet<>();
    private final List<Default> defaults = new ArrayList<>();

    Bindings(CompiledSchema schema, Map<TypedDataNode, Map<Declaration, TypedDataNode>> targets) {
        this.schema = schema;
        this.targets = targets;
    }
    void check() {
        for (Module module : schema.getModules()) {
            for (Typedef def : module.getTypedefs()) checkTypedef(def);
        }
        propagateSupport(schema);
        prepare(schema);
        visit(schema);
        Set<TypedDataNode> done = new HashSet<>();
        for (TypedDataNode node : targets.keySet()) checkCycle(node, done, new HashSet<>());
        for (Default value : defaults) value.getValue();
    }
    private void checkTypedef(Typedef def) {
        if (resolved.contains(def)) return;
        if (!resolving.add(def)) throw invalid("Cyclic typedef " + def.getArgStr());
        bind((TypeView) def.getType());
        if (def.getDefault() != null) defaults.add(def.getDefault());
        resolving.remove(def);
        resolved.add(def);
    }
    private void checkCycle(TypedDataNode node, Set<TypedDataNode> done, Set<TypedDataNode> visiting) {
        if (done.contains(node)) return;
        if (!visiting.add(node)) throw invalid("Circular leafref at " + node.getSchemaPath());
        for (TypedDataNode target : targets.getOrDefault(node, Collections.emptyMap()).values()) {
            checkCycle(target, done, visiting);
        }
        visiting.remove(node);
        done.add(node);
    }
    private void bind(TypeView type) {
        if (type.isDerivedType()) {
            TypedefView def = type.getDerived();
            checkTypedef(def);
            def.record(type);
        }
        Restriction<?> restriction = type.getRestriction();
        type.checkRestrictions(restriction);
        if (restriction instanceof ReferenceValue && type.site != null) {
            TypedDataNode target = ((ReferenceValue) restriction).resolve();
            targets.computeIfAbsent(type.site, n -> new IdentityHashMap<>()).put(type.getBuiltinType().declaration, target);
        } else if (restriction instanceof Union) {
            List<Type> members = ((Union) restriction).getActualTypes();
            if (members.isEmpty()) throw invalid("Missing union member at " + type.getElementPosition());
            for (Type member : members) bind((TypeView) member);
        }
    }
    // A disabled branch still belongs to the declaration tree. Propagate its flag
    // before resolving any constraints, including references to later siblings.
    private void propagateSupport(SchemaNodeContainer parent) {
        for (SchemaNode child : parent.getSchemaNodeChildren()) {
            ((NodeView) child).inheritSupport();
            if (child instanceof SchemaNodeContainer) propagateSupport((SchemaNodeContainer) child);
        }
    }

    private void checkPlacement(SchemaNode node) {
        SchemaNodeContainer parent = node.getParentSchemaNode();
        while (parent instanceof VirtualSchemaNode) parent = ((SchemaNode) parent).getParentSchemaNode();
        if (parent instanceof Case || (node instanceof Action && !(parent instanceof DataNode))) {
            throw invalid("Invalid operation placement at " + node.getSchemaPath());
        }
        while (parent instanceof SchemaNode) {
            if (parent instanceof Operation || parent instanceof Notification
                    || parent instanceof YangList && ((YangList) parent).getKey() == null) {
                throw invalid("Invalid operation ancestor at " + node.getSchemaPath());
            }
            parent = ((SchemaNode) parent).getParentSchemaNode();
        }
    }

    // A choice has a schema identifier, but neither choice nor case starts
    // a new data-node namespace. Include augment children after attachment.
    private void checkNames(SchemaNodeContainer parent, Set<QName> names) {
        for (SchemaNode node : parent.getSchemaNodeChildren()) {
            if (!node.isActive()) continue;
            if (!(node instanceof VirtualSchemaNode || node instanceof Case) && !names.add(node.getIdentifier())) {
                throw invalid("Duplicate node " + node.getIdentifier().getQualifiedName() + " at " + node.getElementPosition());
            }
            if (node instanceof VirtualSchemaNode || node instanceof Choice || node instanceof Case) {
                checkNames((SchemaNodeContainer) node, names);
            }
        }
    }

    private void prepare(SchemaNodeContainer parent) {
        if (!(parent instanceof VirtualSchemaNode || parent instanceof Choice || parent instanceof Case)) {
            checkNames(parent, new HashSet<>());
        }
        for (SchemaNode node : parent.getSchemaNodeChildren()) {
            if (!node.isActive()) continue;
            if (node instanceof Action || node instanceof Notification) checkPlacement(node);
            if (node instanceof ChoiceView) ((ChoiceView) node).checkConfig();
            if (node instanceof DataView) ((DataView) node).refreshConfig();
            if (node instanceof LeafView) ((LeafView) node).refreshMandatory();
            if (node instanceof SchemaNodeContainer) prepare((SchemaNodeContainer) node);
            if (node instanceof ListView) ((ListView) node).bindConstraints();
            if (node instanceof ChoiceView) {
                Set<QName> cases = new HashSet<>();
                for (Case variant : ((Choice) node).getCases()) {
                    if (!cases.add(variant.getIdentifier())) throw invalid("Duplicate case at " + node.getSchemaPath());
                }
            }
            if (node instanceof CompositeView) ((CompositeView) node).refreshMandatory();
            if (node instanceof ChoiceView) ((ChoiceView) node).checkDefault();
        }
    }

    // References describe declarations even when a deviation disables a node.
    // Do not resolve leafrefs or evaluate constraints on the disabled subtree.
    private void recordReferences(TypeView type) {
        if (type.isDerivedType()) type.getDerived().record(type);
        for (Declaration child : type.declaration.children) {
            if (child.kind == org.yangcentral.yangkit.base.YangBuiltinKeyword.TYPE) {
                recordReferences(new TypeView(child, type));
            }
        }
    }

    private void visit(SchemaNodeContainer parent) {
        for (SchemaNode node : parent.getSchemaNodeChildren()) {
            if (!node.isActive()) {
                if (node instanceof TypedDataNode) recordReferences((TypeView) ((TypedDataNode) node).getType());
                if (node instanceof SchemaNodeContainer) visit((SchemaNodeContainer) node);
                continue;
            }
            when((NodeView) node);
            if (node instanceof MustSupport) {
                for (Must must : ((MustSupport) node).getMusts()) {
                    Expressions.check(must.getXPathExpression(), YangXPathValidator.VALIDATE_TYPE_MUST);
                }
            }
            if (node instanceof TypedDataNode) bind((TypeView) ((TypedDataNode) node).getType());
            if (node instanceof Leaf) {
                Leaf leaf = (Leaf) node;
                if (leaf.isMandatory() && leaf.hasDefault()) {
                    throw invalid("Mandatory leaf cannot have a default at " + leaf.getSchemaPath());
                }
                Default value = leaf.getEffectiveDefault();
                if (value != null) defaults.add(value);
            }
            if (node instanceof MultiInstancesDataNode) {
                MultiInstancesDataNode multiple = (MultiInstancesDataNode) node;
                MinElements min = multiple.getMinElements();
                MaxElements max = multiple.getMaxElements();
                if (min != null && max != null && !max.isUnbounded() && min.getValue() > max.getValue()) {
                    throw invalid("min-elements exceeds max-elements at " + node.getSchemaPath());
                }
            }
            if (node instanceof LeafList) {
                if (node.isMandatory() && node.hasDefault()) throw invalid("Default with min-elements at " + node.getSchemaPath());
                defaults.addAll(((LeafList) node).getEffectiveDefaults());
            }
            if (node instanceof SchemaNodeContainer) visit((SchemaNodeContainer) node);
        }
    }

    void when(NodeView node) {
        When condition = node.getWhen();
        if (condition == null || checked.contains(node)) return;
        if (!checking.add(node)) throw invalid("Circular when at " + node.getElementPosition());
        Expressions.check(condition.getXPathExpression(), YangXPathValidator.VALIDATE_TYPE_WHEN);
        checking.remove(node);
        checked.add(node);
    }
}
