package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.SchemaPath;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.impl.schema.AbsoluteSchemaPath;
import org.yangcentral.yangkit.model.impl.schema.DescendantSchemaPath;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;
import static org.yangcentral.yangkit.model.impl.readonly.DeclarationContext.*;
import static org.yangcentral.yangkit.model.impl.readonly.StatementView.readOnly;

/** Sparse, per-context changes. Resolve on the actual tree, never on grouping declarations. */
final class Modifiers {
    private final Map<StatementView, List<StatementView>> statements = new IdentityHashMap<>();
    private final Map<NodeView, List<Must>> changedMusts = new IdentityHashMap<>();
    private final List<AugmentView> pending = new ArrayList<>();
    private final List<RefineView> refines = new ArrayList<>();
    private final List<DeviationView> deviations = new ArrayList<>();

    List<Must> musts(NodeView target) {
        List<Must> changed = changedMusts.get(target);
        return changed == null ? target.declared(Must.class, MUST) : Collections.unmodifiableList(changed);
    }

    void changeMust(NodeView target, ChangeView change, Declaration d, DeviateType mode) {
        if (!(target instanceof MustSupport) || mode == DeviateType.REPLACE) {
            throw invalid("Incompatible must at " + change.positionOf(d));
        }
        List<Must> values = changedMusts.computeIfAbsent(target, n -> new ArrayList<>(n.declared(Must.class, MUST)));
        Must existing = null;
        for (Must value : values) if (d.argument.equals(value.getArgStr())) existing = value;
        if (mode == DeviateType.DELETE && existing != null) values.remove(existing);
        else if (mode != DeviateType.DELETE && existing == null) values.add(new MustView(d, target, change.module()));
        else throw invalid("Conflicting must at " + change.positionOf(d));
        if (mode != null) target.markDeviated();
    }

    void collect(StatementView owner) {
        for (Declaration d : owner.declaration.children) {
            if (d.kind != AUGMENT && d.kind != REFINE && d.kind != DEVIATION) continue;
            StatementView view;
            if (d.kind == AUGMENT) view = new AugmentView(d, owner);
            else if (d.kind == REFINE) view = new RefineView(d, owner);
            else view = new DeviationView(d, owner);
            statements.computeIfAbsent(owner, k -> new ArrayList<>()).add(view);
            if (owner.scope() != null) continue;
            if (view instanceof AugmentView) pending.add((AugmentView) view);
            if (view instanceof RefineView) refines.add((RefineView) view);
            if (view instanceof DeviationView) deviations.add((DeviationView) view);
        }
    }
    <T> List<T> list(StatementView owner, Class<T> kind) {
        if (!statements.containsKey(owner)) return Collections.emptyList();
        List<T> result = new ArrayList<>();
        for (StatementView view : statements.get(owner)) if (kind.isInstance(view)) result.add(kind.cast(view));
        return Collections.unmodifiableList(result);
    }
    StatementView get(StatementView owner, Declaration d) {
        for (StatementView view : statements.getOrDefault(owner, Collections.emptyList())) {
            if (view.declaration == d) return view;
        }
        throw invalid("Unbound modifier at " + owner.positionOf(d));
    }
    void apply() {
        while (!pending.isEmpty()) {
            List<AugmentView> round = new ArrayList<>(pending);
            pending.clear();
            boolean progress = false;
            for (AugmentView augment : round) {
                SchemaNode target = resolve(augment);
                if (target == null) pending.add(augment);
                else {
                    augment.attach(target);
                    progress = true;
                }
            }
            if (!progress) throw invalid("Missing augment target " + pending.get(0).getArgStr()
                    + " at " + pending.get(0).getElementPosition());
        }
        for (RefineView refine : refines) {
            refine.target = requireTarget(refine);
            refine.apply(refine.target, null);
        }
        for (DeviationView deviation : deviations) {
            deviation.target = requireTarget(deviation);
            for (Deviate action : deviation.getDeviates()) {
                ((DeviateView) action).apply(deviation.target, action.getDeviateType());
            }
        }
        refines.clear();
        deviations.clear();
    }

    private static NodeView requireTarget(StatementView view) {
        SchemaNode node = resolve(view);
        if (!(node instanceof NodeView)) throw invalid("Missing target " + view.getArgStr() + " at " + view.getElementPosition());
        return (NodeView) node;
    }
    private static SchemaNode resolve(StatementView view) {
        return path(view).getSchemaNode(view.module().schema);
    }
    static SchemaPath path(StatementView view) {
        String arg = view.getArgStr();
        boolean relative = view.owner instanceof UsesView;
        if (relative == arg.startsWith("/")) throw invalid("Invalid modifier path " + arg);
        SchemaPath result = relative ? new DescendantSchemaPath((UsesView) view.owner) : new AbsoluteSchemaPath();
        for (String step : (relative ? arg : arg.substring(1)).split("/", -1)) {
            int colon = step.indexOf(':');
            ModuleView module = colon < 0 ? view.effectiveModule() : view.module().resolve(step, null);
            // A grouping's own names acquire the mount namespace. Imported
            // prefixes and absolute targets keep their lexical bindings.
            if (relative && module == view.module()) module = view.effectiveModule();
            result.addStep(new QName(module.binding, step.substring(colon + 1)));
        }
        return result;
    }
}

final class AugmentView extends NodeView implements Augment, Branch, Definitions, DeclaredActions {
    private NodeView target;
    private NodeView[] nodes = new NodeView[0];

    AugmentView(Declaration d, StatementView parent) {
        super(d, parent, parent instanceof UsesView && ((UsesView) parent).original != null
                ? (AugmentView) ((UsesView) parent).original.child(d) : null);
        if (scope() != null) nodes = bind(this, null);
    }

    void attach(SchemaNode target) {
        if (!(target instanceof CompositeView || target instanceof ChoiceView || target instanceof CaseView)) {
            throw unsupported("Unsupported augment target " + getArgStr());
        }
        this.target = (NodeView) target;
        NodeView[] originals = original == null ? null : ((AugmentView) original).nodes;
        nodes = target instanceof ChoiceView ? ChoiceView.cases(this, null) : bind(this, originals);
        SchemaNodeContainer parent = (SchemaNodeContainer) target;
        for (SchemaNode child : getTreeNodeChildren()) {
            if (parent.getTreeNodeChild(child.getIdentifier()) != null) {
                throw invalid("Duplicate augmented node " + child.getArgStr() + " at " + getElementPosition());
            }
        }
        if (target instanceof CompositeView) ((CompositeView) target).attach(this);
        else ((AlternativeView) target).attach(this);
    }
    @Override StatementView child(Declaration d) {
        if (target instanceof ChoiceView && d.isNode()) return ChoiceView.lookupCase(this, nodes, d);
        return d.isNode() ? lookup(nodes, d) : super.child(d);
    }
    @Override public YangStatement getParentStatement() { return owner; }
    public SchemaNode getTarget() { return target; }
    public SchemaNodeContainer getParentSchemaNode() { return (SchemaNodeContainer) target; }
    public boolean isConfig() { return target == null || target.isConfig(); }
    public SchemaPath getTargetPath() { return Modifiers.path(this); }
    public SchemaPath.Absolute getSchemaPath() { throw new IllegalArgumentException("no schema path"); }
    public void setTarget(SchemaNode target) { throw readOnly(); }
    public void setTargetPath(SchemaPath path) { throw readOnly(); }
    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<DataDefinition> getDataDefChildren() { return NodeView.select(nodes, DataDefinition.class); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

abstract class ChangeView extends DescribedView implements MustSupport {
    public abstract SchemaNode getTarget();
    ChangeView(Declaration d, StatementView owner) { super(d, owner); }
    void apply(NodeView target, DeviateType mode) {
        if (mode == DeviateType.NOT_SUPPORTED) {
            target.disable();
            return;
        }
        for (Declaration d : declaration.children) {
            if (d.isComment()) continue;
            if (d.kind == MUST) {
                module().schema.modifiers.changeMust(target, this, d, mode);
                continue;
            }
            if (d.extensionKeyword != null || d.kind == UNIQUE || d.kind == TYPE) {
                throw unsupported("Unsupported modifier at " + positionOf(d));
            }
            if (d.kind == DEFAULT && target instanceof LeafList) {
                throw unsupported("Changing leaf-list defaults at " + positionOf(d));
            }
            if (d.kind == CONFIG && !(target instanceof ConfigSupport)
                    || d.kind == UNITS && !(target instanceof TypedDataNode)
                    || d.kind == MANDATORY && !(target instanceof MandatorySupport)
                    || d.kind == DEFAULT && !(target instanceof Leaf || target instanceof Choice)
                    || d.kind == PRESENCE && !(target instanceof Container)
                    || (d.kind == MAXELEMENTS || d.kind == MINELEMENTS) && !(target instanceof MultiInstancesDataNode)) {
                throw invalid("Incompatible modifier at " + positionOf(d));
            }
            // Config is inherited even without an explicit statement. Refine
            // (mode == null) may override it, deviate must use replace.
            if (d.kind == CONFIG && mode != null) {
                if (mode != DeviateType.REPLACE) throw invalid("Expected deviate replace for config at " + positionOf(d));
                target.patch(d, false, true);
                continue;
            }
            Declaration old = target.find(d.kind);
            if ((mode == DeviateType.ADD && old != null) || (mode == DeviateType.REPLACE && old == null)
                    || (mode == DeviateType.DELETE && (old == null || !Objects.equals(d.argument, old.argument)))) {
                throw invalid("Conflicting deviation at " + positionOf(d));
            }
            target.patch(d, mode == DeviateType.DELETE, mode != null);
        }
    }
    public Config getConfig() { return (Config) field(CONFIG); }
    public Mandatory getMandatory() { return (Mandatory) field(MANDATORY); }
    public MinElements getMinElements() { return (MinElements) field(MINELEMENTS); }
    public MaxElements getMaxElements() { return (MaxElements) field(MAXELEMENTS); }
    public List<Default> getDefaults() {
        Default value = (Default) field(DEFAULT);
        return value == null ? Collections.emptyList() : Collections.singletonList(value);
    }
    public List<Must> getMusts() { return declared(Must.class, MUST); }
    public Must getMust(int index) { return getMusts().get(index); }
    public Must getMust(String name) { return (Must) getSubStatement(MUST.getQName(), name); }
    public ValidatorResult addMust(Must must) { throw readOnly(); }
    public ValidatorResult updateMust(Must must) { throw readOnly(); }
    public void removeMust(String condition) { throw readOnly(); }
    public void setMusts(List<Must> musts) { throw readOnly(); }
    public ValidatorResult validateMusts() { return validate(); }
}

final class RefineView extends ChangeView implements Refine {
    NodeView target;
    RefineView(Declaration d, StatementView parent) { super(d, parent); }
    public Presence getPresence() { return (Presence) field(PRESENCE); }
    public SchemaNode getTarget() { return target; }
    public SchemaPath getTargetPath() { return Modifiers.path(this); }
    public void setTarget(SchemaNode target) { throw readOnly(); }
    public void setTargetPath(SchemaPath path) { throw readOnly(); }
    public List<IfFeature> getIfFeatures() { return Collections.emptyList(); }
    public IfFeature getIfFeature(String name) { return null; }
    public boolean evaluateFeatures() { return true; }
    public ValidatorResult addIfFeature(IfFeature feature) { throw readOnly(); }
    public IfFeature removeIfFeature(String name) { throw readOnly(); }
    public void setIfFeatures(List<IfFeature> features) { throw readOnly(); }
}

final class DeviationView extends DescribedView implements Deviation {
    NodeView target;
    private final List<Deviate> actions = new ArrayList<>();
    DeviationView(Declaration d, StatementView parent) {
        super(d, parent);
        for (Declaration item : d.children) if (item.kind == DEVIATE) actions.add(new DeviateView(item, this));
    }
    @Override StatementView child(Declaration d) {
        for (Deviate action : actions) if (((DeviateView) action).declaration == d) return (DeviateView) action;
        return super.child(d);
    }
    public SchemaNode getTarget() { return target; }
    public SchemaPath getTargetPath() { return Modifiers.path(this); }
    public void setTarget(SchemaNode target) { throw readOnly(); }
    public void setTargetPath(SchemaPath path) { throw readOnly(); }
    public List<Deviate> getDeviates() { return Collections.unmodifiableList(actions); }
}

final class DeviateView extends ChangeView implements Deviate {
    DeviateView(Declaration d, StatementView parent) { super(d, parent); }
    public SchemaNode getTarget() { return ((DeviationView) owner).target; }
    public void setTarget(SchemaNode target) { throw readOnly(); }
    public DeviateType getDeviateType() { return DeviateType.forValue(getArgStr()); }
    public Units getUnits() { return (Units) field(UNITS); }
    public Type getType() { return (Type) field(TYPE); }
    public List<Unique> getUniques() { return Collections.emptyList(); }
}
