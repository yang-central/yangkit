package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.yangcentral.yangkit.common.api.Attribute;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public  class AttributeBlock {
    private JsonNode jsonNode;
    private YangSchemaContext schemaContext;
    private List<Attribute> attributes = new ArrayList<>();
    private List<AttributeBlock> children = new ArrayList<>();

    /**
     * 模块名解析不出来、只能退化成 local name 的注解成员名。
     *
     * <p>RFC 7952 §5.2.1 要求注解名必须是"模块名:注解名"，但模块不在 schema context 里
     * 是常态（设备模型比控制器新），不能因此丢掉整条注解。退化事件在这里记账，
     * 由 {@link JsonCodecUtil#processAttribute} 上报成 WARNING，避免静默降级。</p>
     */
    private List<String> unresolvedAnnotationNames = new ArrayList<>();

    public AttributeBlock(JsonNode jsonNode, YangSchemaContext schemaContext) {
        this.jsonNode = jsonNode;
        this.schemaContext = schemaContext;
        parse();
    }
    private void jsonObjectAddAttribute(JsonNode attributeValue) {
        if(attributeValue.isNull()){
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> childEntries = attributeValue.fields();
        while (childEntries.hasNext()) {
            Map.Entry<String, JsonNode> childEntry = childEntries.next();
            String childEntryKey = childEntry.getKey();
            QName qName = JsonCodecUtil.getQNameFromJsonField(childEntryKey,schemaContext);
            if (null == qName) {
                // 模块名解析不出来（无前缀 / 模块未知 / 用了 prefix 而非模块名）。
                // 绝不能构造 QName == null 的 Attribute：这种属性查不到（YangAbstractDataEntry
                // .getAttribute 里的 attribute.getName().equals(...) 直接 NPE）、写不出
                // （写侧对 null QName 静默跳过），还会连累同一节点上的合法注解一起 NPE。
                // 这里退化成"只保留 local name"，代价是模块名丢失。
                qName = JsonCodecUtil.getLocalNameOnlyQName(childEntryKey);
                if (null == qName) {
                    continue;
                }
                unresolvedAnnotationNames.add(childEntryKey);
            }
            String attr = childEntry.getValue().asText();
            Attribute attribute = new Attribute(qName, attr);
            attributes.add(attribute);
        }

    }
    private void parse(){
        if (jsonNode.isObject()) {
            jsonObjectAddAttribute(jsonNode);
        } else if (jsonNode.isArray()) {
            ArrayNode attributeArray = (ArrayNode) jsonNode;
            for (int i = 0; i < attributeArray.size(); i++) {
                JsonNode childElement = attributeArray.get(i);
                AttributeBlock child = new AttributeBlock(childElement,schemaContext);
                children.add(child);
            }
        }
    }

    public JsonNode getJsonNode() {
        return jsonNode;
    }

    public YangSchemaContext getSchemaContext() {
        return schemaContext;
    }

    public List<Attribute> getAttributes() {
        return attributes;
    }

    public List<AttributeBlock> getChildren() {
        return children;
    }

    /**
     * 递归收集本块及子块中"退化成 local name"的注解成员名（leaf-list 的注解数组
     * 会派生出子块，它们的退化同样要上报）。
     */
    public List<String> getUnresolvedAnnotationNames() {
        List<String> all = new ArrayList<>(unresolvedAnnotationNames);
        for (AttributeBlock child : children) {
            all.addAll(child.getUnresolvedAnnotationNames());
        }
        return all;
    }
}
