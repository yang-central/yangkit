package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.codec.YangDataDocumentCodec;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.impl.model.YangDataDocumentImpl;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Rpc;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;

import java.util.Iterator;

public class RpcDocumentJsonCodec implements YangDataDocumentCodec<JsonNode> {

    private YangSchemaContext yangSchemaContext;

    public RpcDocumentJsonCodec(YangSchemaContext yangSchemaContext) {
        this.yangSchemaContext = yangSchemaContext;
    }

    @Override
    public YangSchemaContext getSchemaContext() {
        return yangSchemaContext;
    }


    @Override
    public YangDataDocument deserialize(JsonNode element, ValidatorResultBuilder validatorResultBuilder) {
        if (element.isNull()) {
            return null;
        }
        int size = 0;
        boolean hasAnnotation = false;
        Iterator<String> fields = element.fieldNames();
        String field = null;
        while (fields.hasNext()) {
            String current = fields.next();
            // 恰好为 "@" 的成员才是文档级注解成员（RFC 7952 §5.2.2），不参与
            // "有且仅有一个根节点"的计数；若把它计入，带注解的 rpc 文档会被误判为
            // 多根节点而直接返回 null。
            //
            // 判据必须用 equals 而不是 startsWith：本层的子节点是 rpc，而
            // JsonCodecUtil.serializeChildren 只对 leaf / anyxml 输出 "@<名称>" 兄弟成员
            // （见 JsonCodecUtil.requiresAnnotationAsSibling），所以 rpc 文档根上不可能
            // 出现合法的 "@xxx"。用 startsWith 会把 "@foo" 这类畸形成员一并放过，
            // 让它从"报错"退化成"被静默忽略"。
            if ("@".equals(current)) {
                hasAnnotation = true;
                continue;
            }
            field = current;
            size++;
        }
        if(size == 0) {
            // 区分两种"没有任何根节点"的情况：
            //   - 真正的空文档：保持原行为，静默返回 null；
            //   - 只有注解、没有 rpc 节点：必须记账。否则 {"@":{...}} 会从修复前的
            //     bad-element 退化成"零记录静默返回 null"，等于用一次静默换另一次静默。
            if (hasAnnotation) {
                ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
                recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(element));
                recordBuilder.setBadElement(element);
                recordBuilder.setErrorMessage(new ErrorMessage(
                        "invalid root node: the document has annotations but no rpc operation."));
                validatorResultBuilder.addRecord(recordBuilder.build());
            }
            return null;
        }
        if(size > 1) {
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(element));
            recordBuilder.setBadElement(element);
            recordBuilder.setErrorMessage(new ErrorMessage("wrong format, only one root node can be allowed."));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        QName qName = JsonCodecUtil.getQNameFromJsonField(field,yangSchemaContext);
        if(qName == null){
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(element));
            recordBuilder.setBadElement(element);
            recordBuilder.setErrorMessage(new ErrorMessage("invalid root node:"+field));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        SchemaNode schemaNode = yangSchemaContext.getSchemaNodeChild(qName);
        if(!(schemaNode instanceof Rpc)) {
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(element));
            recordBuilder.setBadElement(element);
            recordBuilder.setErrorMessage(new ErrorMessage("invalid root node:"+field + ". for this node is not a rpc node"));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        YangDataDocument yangDataDocument = new YangDataDocumentImpl(
                new QName(JsonCodecUtil.IETF_RESTCONF_NAMESPACE, JsonCodecUtil.IETF_RESTCONF_MODULE_NAME,
                        "operations"), yangSchemaContext, element.toString());
        validatorResultBuilder.merge(JsonCodecUtil.buildChildrenData(yangDataDocument, element));
        return yangDataDocument;
    }

    @Override
    public JsonNode serialize(YangDataDocument yangDataDocument) {
        if (null == yangDataDocument) {
            return null;
        }

        ObjectNode root = JsonCodecUtil.newObjectNode();
        QName qName = yangDataDocument.getQName();
        if(qName == null){
            return null;
        }
        //root.put(JsonCodecUtil.getJsonFieldFromQName(qName,yangDataDocument),dataNode);
        // 文档级注解写在根对象内部的 "@" 成员上（RFC 7952 §5.2.2）。
        // 本类的根对象直接就是 operations 容器（其成员即 rpc 操作节点），故注解与操作节点同级。
        // 这要求 deserialize 侧不把 "@" 成员计入"有且仅有一个根节点"的判定，见上面的字段遍历。
        ObjectNode annotations = JsonCodecUtil.serializeAttributes(
                yangDataDocument.getAttributes(), yangDataDocument.getSchemaContext());
        if (null != annotations) {
            root.set(JsonCodecUtil.ANNOTATION_MEMBER, annotations);
        }
        JsonCodecUtil.serializeChildren(root,yangDataDocument);
        return root;
    }
}
