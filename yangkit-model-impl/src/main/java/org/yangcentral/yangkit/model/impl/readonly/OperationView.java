package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.SchemaTreeType;
import org.yangcentral.yangkit.model.api.stmt.*;
import java.util.*;
import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

abstract class OperationView extends NodeView implements Operation, Branch {
    private final InputView input;
    private final OutputView output;

    OperationView(Declaration d, StatementView owner, NodeView original) {
        super(d, owner, original);
        OperationView source = (OperationView) original;
        Declaration in = find(INPUT), out = find(OUTPUT);
        input = new InputView(in == null ? Declaration.implicit(INPUT, "input") : in, this,
                source == null ? null : source.input);
        output = new OutputView(out == null ? Declaration.implicit(OUTPUT, "output") : out, this,
                source == null ? null : source.output);
    }
    @Override StatementView child(Declaration d) {
        if (d.kind == INPUT) return input;
        if (d.kind == OUTPUT) return output;
        return super.child(d);
    }
    public Input getInput() { return input; }
    public Output getOutput() { return output; }
    public void setInput(Input value) { throw readOnly(); }
    public void setOutput(Output value) { throw readOnly(); }
    public boolean isConfig() { return false; }
    public List<Typedef> getTypedefs() { return Collections.emptyList(); }
    public Typedef getTypedef(int index) { return getTypedefs().get(index); }
    public Typedef getTypedef(String name) { return null; }
    public List<Grouping> getGroupings() { return Collections.emptyList(); }
    public Grouping getGrouping(String name) { return null; }
    public List<SchemaNode> getSchemaNodeChildren() {
        return Collections.unmodifiableList(Arrays.asList(input, output));
    }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveSchemaNodeChildren());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}
final class ActionView extends OperationView implements Action {
    ActionView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
}
final class RpcView extends OperationView implements Rpc {
    RpcView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
}

abstract class PayloadView extends NodeView implements Branch, Definitions, MustSupport {
    private final NodeView[] nodes;
    PayloadView(Declaration d, StatementView parent, NodeView original) {
        super(d, parent, original);
        nodes = bind(this, original == null ? null : ((PayloadView) original).nodes);
    }
    @Override StatementView child(Declaration d) {
        return d.isNode() ? lookup(nodes, d) : super.child(d);
    }
    public boolean isConfig() { return false; }
    public List<SchemaNode> getSchemaNodeChildren() { return Collections.unmodifiableList(Arrays.asList(nodes)); }
    public List<DataDefinition> getDataDefChildren() { return select(nodes, DataDefinition.class); }
    public List<Must> getMusts() { return module().schema.modifiers.musts(this); }
    public Must getMust(int index) { return getMusts().get(index); }
    public Must getMust(String arg) {
        for (Must value : getMusts()) if (value.getArgStr().equals(arg)) return value;
        return null;
    }
    public void setMusts(List<Must> musts) { throw readOnly(); }
    public ValidatorResult addMust(Must must) { throw readOnly(); }
    public void removeMust(String condition) { throw readOnly(); }
    public ValidatorResult updateMust(Must must) { throw readOnly(); }
    public ValidatorResult validateMusts() { return validate(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>(getEffectiveSchemaNodeChildren());
        result.addAll(getMusts());
        if (this instanceof Notification) appendMetadata(result);
        else result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
}
final class InputView extends PayloadView implements Input {
    InputView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
    public SchemaTreeType getSchemaTreeType() { return SchemaTreeType.INPUTTREE; }
}
final class OutputView extends PayloadView implements Output {
    OutputView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
    public SchemaTreeType getSchemaTreeType() { return SchemaTreeType.OUTPUTTREE; }
}
final class NotificationView extends PayloadView implements Notification {
    NotificationView(Declaration d, StatementView parent, NodeView original) { super(d, parent, original); }
    public SchemaTreeType getSchemaTreeType() { return SchemaTreeType.NOTIFICATIONTREE; }
}
