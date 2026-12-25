package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.yangcentral.yangkit.common.api.Attribute;
import org.yangcentral.yangkit.common.api.FName;
import org.yangcentral.yangkit.common.api.Namespace;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationContextResolver;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationOptions;
import org.yangcentral.yangkit.data.api.codec.YangDataDocumentCodec;
import org.yangcentral.yangkit.data.api.exception.YangDataException;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.api.model.YangDataEntity;
import org.yangcentral.yangkit.data.api.operation.YangDataOperator;
import org.yangcentral.yangkit.data.impl.model.YangDataDocumentImpl;
import org.yangcentral.yangkit.data.impl.operation.YangDataOperatorImpl;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.DataNode;
import org.yangcentral.yangkit.model.api.stmt.LeafList;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.model.api.stmt.YangList;
import org.yangcentral.yangkit.util.ModelUtil;

import java.util.*;

public class YangDataDocumentJsonCodec implements YangDataDocumentCodec<JsonNode> {

    private YangSchemaContext yangSchemaContext;

    public YangDataDocumentJsonCodec(YangSchemaContext yangSchemaContext) {
        this.yangSchemaContext = yangSchemaContext;
    }

    @Override
    public YangSchemaContext getSchemaContext() {
        return yangSchemaContext;
    }


    @Override
    public YangDataDocument deserialize(JsonNode element, ValidatorResultBuilder validatorResultBuilder) {
        return deserialize(element, validatorResultBuilder, (AnydataValidationContextResolver) null);
    }

    @Override
    public YangDataDocument deserialize(JsonNode element, ValidatorResultBuilder validatorResultBuilder,
                                        AnydataValidationContextResolver resolver) {
        return deserializeDocument(element, validatorResultBuilder, resolver, false);
    }

    // An embedded anydata payload has its own document root. Its children and
    // validation paths remain relative to that root, as in the XML codec.
    YangDataDocument deserializeDocument(JsonNode element, ValidatorResultBuilder validatorResultBuilder,
                                         AnydataValidationContextResolver resolver, boolean embedded) {
        if (element.isNull()) {
            return null;
        }
        int size = 0;
        Iterator<String> fields = element.fieldNames();
        String field = null;
        while (fields.hasNext()) {
            field = fields.next();
            size++;
        }
        if(size == 0) {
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
        // A bare RFC 7951 data member belongs in the data tree. Treating it as
        // the document envelope would drop the first step of absolute XPath paths.
        boolean bareData = !embedded && qName != null
                && !JsonCodecUtil.IETF_RESTCONF_NAMESPACE.equals(qName.getNamespace().toString())
                && yangSchemaContext.getDataNodeChild(qName) != null;
        if (bareData || qName == null) {
            qName = new QName(JsonCodecUtil.IETF_RESTCONF_NAMESPACE,
                    JsonCodecUtil.IETF_RESTCONF_MODULE_NAME,"data");
        }
        YangDataDocument yangDataDocument = new YangDataDocumentImpl(qName, yangSchemaContext, element.toString());

        JsonNode children = bareData ? element : element.get(field);
        validatorResultBuilder.merge(JsonCodecUtil.buildChildrenData(yangDataDocument, children,
                resolver));
        return yangDataDocument;
    }

    @Override
    public YangDataDocument deserialize(JsonNode element, ValidatorResultBuilder validatorResultBuilder,
                                        AnydataValidationOptions options) {
        return deserialize(element, validatorResultBuilder, (AnydataValidationContextResolver) options);
    }

    @Override
    public JsonNode serialize(YangDataDocument yangDataDocument) {
        if (null == yangDataDocument) {
            return null;
        }

        ObjectNode root = JsonCodecUtil.newObjectNode();
        ObjectNode dataNode = JsonCodecUtil.newObjectNode();
        QName qName = yangDataDocument.getQName();
        if(qName == null){
            qName = new QName(JsonCodecUtil.IETF_RESTCONF_NAMESPACE,
                    JsonCodecUtil.IETF_RESTCONF_MODULE_NAME,"data");
        }
        root.put(JsonCodecUtil.getJsonFieldFromQName(qName,yangDataDocument),dataNode);
        // 文档自身的注解同样要以 "@" 写在它所代表的对象内部（RFC 7952 §5.2.2），
        // 与 XML 侧 YangDataDocumentXmlCodec.buildAttributes 对称。
        ObjectNode annotations =
                JsonCodecUtil.serializeAttributes(yangDataDocument.getAttributes(), yangSchemaContext);
        if (null != annotations) {
            dataNode.set(JsonCodecUtil.ANNOTATION_MEMBER, annotations);
        }
        JsonCodecUtil.serializeChildren(dataNode,yangDataDocument);
        return root;
    }


}