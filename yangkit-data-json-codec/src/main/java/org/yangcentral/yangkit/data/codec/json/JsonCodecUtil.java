package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.yangcentral.yangkit.common.api.Attribute;
import org.yangcentral.yangkit.common.api.FName;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecord;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.common.impl.validate.ValidatorRecordImpl;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationContextResolver;
import org.yangcentral.yangkit.data.api.exception.YangDataException;
import org.yangcentral.yangkit.data.api.model.*;
import org.yangcentral.yangkit.data.api.operation.YangDataOperator;
import org.yangcentral.yangkit.data.impl.operation.YangDataOperatorImpl;
import org.yangcentral.yangkit.data.impl.util.YangDataUtil;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.ext.YangStructure;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.util.*;

public class JsonCodecUtil {

    /**
     * ietf-restconf 模块的命名空间与模块名。{@code data} / {@code operations} 这两个包装节点
     * 并没有对应的 schema 模块，因此编解码器直接引用这两个字面量，而不是去 schema context 里查。
     */
    public static final String IETF_RESTCONF_NAMESPACE = "urn:ietf:params:xml:ns:yang:ietf-restconf";
    public static final String IETF_RESTCONF_MODULE_NAME = "ietf-restconf";

    /**
     * 承载"节点自身注解"的对象成员名（RFC 7952 §5.2.2），即 container / list 条目 /
     * anydata 对象内部的 {@code "@"}，以及文档级注解。
     *
     * <p>与本类中所有 {@code "@"} 字面量共用同一个来源；序列化侧写出的成员名与
     * 反序列化侧 {@link #processAttribute} 的判据必须一致，否则会"写得出、读不回"。</p>
     */
    public static final String ANNOTATION_MEMBER = "@";

    /**
     * leaf / anyxml 的注解作为兄弟成员输出时的成员名前缀（RFC 7952 §5.2.3），
     * 即 {@code "@" + 数据节点名}。
     */
    public static final String ANNOTATION_SIBLING_PREFIX = "@";

    /**
     * 共享的 ObjectMapper。ObjectMapper 在配置完成后是线程安全的，且内部带有
     * 序列化/反序列化器缓存，构造开销不小（实测约 1 微秒，是复用空节点的 150 倍以上）；
     * 这里建一次复用，避免每个节点各建一个。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 建一个空 JSON 对象。供必须在每个节点上执行的序列化路径复用共享 mapper，
     * 避免为了拿一个空对象而新建 {@link ObjectMapper}。
     */
    public static ObjectNode newObjectNode() {
        return MAPPER.createObjectNode();
    }

    /**
     * 建一个空 JSON 数组。理由同 {@link #newObjectNode()}。
     */
    public static ArrayNode newArrayNode() {
        return MAPPER.createArrayNode();
    }

    public static String generateJsonPathArgumentFromJson(JsonNode jsonNode, String valueSearched) {
        if (jsonNode.isValueNode() && !jsonNode.asText().equals(valueSearched)) {
            return null;
        } else {
            if (jsonNode.isContainerNode()) {
                if (jsonNode.isObject()) {
                    Iterator<Map.Entry<String, JsonNode>> elements = jsonNode.fields();
                    while (elements.hasNext()) {
                        Map.Entry<String, JsonNode> element = elements.next();
                        String res =  generateJsonPathArgumentFromJson(element.getValue(), valueSearched);
                        if (res != null) {
                            return "." + element.getKey() + res;
                        }
                    }
                } else {
                    int i = 0;
                    Iterator<JsonNode> elements = jsonNode.elements();
                    while (elements.hasNext()) {
                        JsonNode element = elements.next();
                        String res = generateJsonPathArgumentFromJson(element, valueSearched);
                        if (res != null) {
                            return "(" + i + ")" + res;
                        }
                        i++;
                    }
                }
            }
        }
        return "";
    }

    /**
     * Generate complete JSON path from root to the given node.
     * This method attempts to find the path by traversing up through parent relationships
     * if available, or by using thread-local context to track the root node.
     * 
     * @param jsonNode the target JSON node
     * @return the complete JSON path (e.g., "/module:container/leaf-list[0]/name"), 
     *         or empty string if node is null or path cannot be determined
     */
    public static String getJsonPath(JsonNode jsonNode) {
        if (jsonNode == null) {
            return "";
        }
        
        // Try to find path using ExtraValidationDataJsonCodec context
        // This is the preferred way when deserializing with validation
        try {
            // Check if there's a thread-local context with parent mappings
            ExtraValidationDataJsonCodec context = ExtraValidationDataContext.getCurrentContext();
            if (context != null) {
                return context.getJsonPath(jsonNode);
            }
        } catch (Exception e) {
            // Context not available, fall through to alternative methods
        }
        
        // Alternative: If we can determine the root node somehow,
        // we could use the two-parameter version
        // For now, return a descriptive placeholder
        return "<path-requires-context-" + System.identityHashCode(jsonNode) + ">";
    }
    
    /**
     * Generate complete JSON path by searching from the root node to the target node.
     * This method performs a depth-first search to find the path.
     * 
     * @param rootNode the root of the JSON tree
     * @param targetNode the target node to find the path for
     * @return the complete JSON path (e.g., "/module:container/leaf-list[0]/name"), 
     *         or empty string if target not found
     */
    public static String getJsonPath(JsonNode rootNode, JsonNode targetNode) {
        if (rootNode == null || targetNode == null) {
            return "";
        }
        
        // If they're the same node (root), return root path
        if (rootNode == targetNode) {
            return "/";
        }
        
        // Search for the path using DFS
        String result = findPath(rootNode, targetNode, "");
        return result != null ? result : "";
    }
    
    /**
     * Helper method to perform depth-first search for the target node.
     * 
     * @param current the current node being visited
     * @param target the target node to find
     * @param currentPath the path built so far
     * @return the complete path if found, null otherwise
     */
    private static String findPath(JsonNode current, JsonNode target, String currentPath) {
        if (current == target) {
            return currentPath.isEmpty() ? "/" : currentPath;
        }
        
        if (current.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = current.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String fieldName = entry.getKey();
                JsonNode child = entry.getValue();
                
                String newPath = currentPath.isEmpty() ? 
                    "/" + fieldName : 
                    currentPath + "/" + fieldName;
                
                String result = findPath(child, target, newPath);
                if (result != null) {
                    return result;
                }
            }
        } else if (current.isArray()) {
            ArrayNode arrayNode = (ArrayNode) current;
            for (int i = 0; i < arrayNode.size(); i++) {
                JsonNode element = arrayNode.get(i);
                
                String newPath = currentPath + "[" + i + "]";
                
                String result = findPath(element, target, newPath);
                if (result != null) {
                    return result;
                }
            }
        }
        
        return null;
    }

    public static JsonNode convertValidatorResultToJson(ValidatorResult validatorResult){
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode newJsonNode = mapper.createObjectNode();
        if(validatorResult.getRecords() == null){
            return newJsonNode;
        }
        for(ValidatorRecord record: validatorResult.getRecords()){
            ObjectNode nodeRecord = mapper.createObjectNode();
            if(record.getBadElement() != null){
                nodeRecord.put("value", record.getBadElement().toString());
            }
            if(record.getErrorMsg() != null){
                nodeRecord.put("error-msg", record.getErrorMsg().getMessage());
            }
            nodeRecord.put("severity", record.getSeverity().toString());
            nodeRecord.put("error-tag",  record.getErrorTag().getName());
            newJsonNode.set(record.getErrorPath().toString(), nodeRecord);
        }
        return newJsonNode;
    }

    public static QName getQNameFromJsonField(String jsonField, YangDataContainer parent){
        FName fName = new FName(jsonField);
        String moduleName = fName.getPrefix();
        URI ns = null;
        if(moduleName == null) {
            if(parent instanceof YangDataDocument){
                YangDataDocument yangDataDocument = (YangDataDocument) parent;
                ns = yangDataDocument.getQName().getNamespace();
            } else {
                YangData<?> yangData = (YangData<?>) parent;
                ns = yangData.getQName().getNamespace();
            }
        } else {
            YangSchemaContext schemaContext = null;
            if(parent instanceof YangDataDocument){
                YangDataDocument yangDataDocument = (YangDataDocument) parent;
                schemaContext = yangDataDocument.getSchemaContext();
            } else {
                YangData<?> yangData = (YangData<?>) parent;
                schemaContext = yangData.getSchemaNode().getContext().getSchemaContext();
            }
            Optional<Module> moduleOp = schemaContext.getLatestModule(moduleName);
            if(!moduleOp.isPresent()){
                return null;
            }
            ns = moduleOp.get().getMainModule().getNamespace().getUri();
        }

        return new QName(ns,fName.getLocalName());
    }
    public static QName getQNameFromJsonField(String jsonField, YangSchemaContext schemaContext){
        FName fName = new FName(jsonField);
        String moduleName = fName.getPrefix();
        URI ns = null;
        if(moduleName == null) {
            return null;
        }
        if(moduleName.equals(IETF_RESTCONF_MODULE_NAME)){
            return new QName(IETF_RESTCONF_NAMESPACE,IETF_RESTCONF_MODULE_NAME,fName.getLocalName());
        }
        Optional<Module> moduleOp = schemaContext.getLatestModule(moduleName);
        if(!moduleOp.isPresent()){
            return null;
        }
        Module module = moduleOp.get();
        if (module.getMainModule() == null || module.getMainModule().getNamespace() == null
                || module.getMainModule().getNamespace().getUri() == null) {
            return null;
        }
        ns = module.getMainModule().getNamespace().getUri();

        return new QName(ns,fName.getLocalName());
    }

    /**
     * 注解成员名的降级解析：模块名解析不出来时，只保留 local name。
     *
     * <p>RFC 7952 §5.2.1 要求注解名是"模块名:注解名"，但模块不在 schema context 里是常态
     * （设备模型比控制器新）。此时既不能丢掉整条注解，也不能返回 {@code null} 让调用方
     * 造出 {@code QName == null} 的 {@code Attribute}——那种属性查不到、写不出，还会让
     * 同一节点上的合法注解在 {@code getAttribute} 里 NPE。</p>
     *
     * <p>返回的 QName 带一个<b>非 null</b> 的 namespace（空 URI），不能省：{@code QName.equals}
     * 里是 {@code this.getNamespace().equals(...)}，namespace 为 null 会在任何一次属性查表时
     * NPE。空 URI 也正是 XML 侧无命名空间属性的既有形态，写 XML 时是合法的 {@code attr="v"}。</p>
     *
     * @return 只带 local name 的 QName；连 local name 都取不出来时返回 null
     */
    public static QName getLocalNameOnlyQName(String jsonField) {
        if (null == jsonField) {
            return null;
        }
        String localName = new FName(jsonField).getLocalName();
        if (null == localName || localName.isEmpty()) {
            return null;
        }
        return new QName("", localName);
    }

    public static String getJsonFieldFromQName(QName qName,YangSchemaContext schemaContext) {
        if(qName == null){
            return null;
        }
        if(qName.getNamespace().toString().equals(IETF_RESTCONF_NAMESPACE)){
            return IETF_RESTCONF_MODULE_NAME+":"+ qName.getLocalName();
        }
        List<Module> modules = schemaContext.getModule(qName.getNamespace());
        if(modules.isEmpty()) {
            return qName.getQualifiedName();
        }
        String moduleName = modules.get(0).getMainModule().getArgStr();
        return moduleName + ":" + qName.getLocalName();
    }
    public static String getJsonFieldFromQName(QName qName,YangDataContainer parent) {
        if(qName == null){
            return null;
        }
        if(qName.getNamespace().toString().equals(IETF_RESTCONF_NAMESPACE)){
            return IETF_RESTCONF_MODULE_NAME+":"+ qName.getLocalName();
        }
        QName parentQName = null;
        YangSchemaContext schemaContext = null;
        if(parent instanceof YangDataDocument){
            YangDataDocument yangDataDocument = (YangDataDocument) parent;
            parentQName = yangDataDocument.getQName();
            schemaContext = yangDataDocument.getSchemaContext();
        } else {
            YangData<?> yangData = (YangData<?>) parent;
            parentQName = yangData.getQName();
            schemaContext = yangData.getSchemaNode().getContext().getSchemaContext();
        }
        if(parentQName != null && parentQName.getNamespace().equals(qName.getNamespace())){
            return qName.getLocalName();
        }
        List<Module> modules = schemaContext.getModule(qName.getNamespace());
        if(modules.isEmpty()) {
            return qName.getQualifiedName();
        }
        String moduleName = modules.get(0).getMainModule().getArgStr();
        return moduleName + ":" + qName.getLocalName();
    }
    /**
     * 取得容器所属的 schema context，用于把注解的 namespace 反查成模块名。
     */
    public static YangSchemaContext getSchemaContextOf(YangDataContainer yangDataContainer) {
        if (null == yangDataContainer) {
            return null;
        }
        if (yangDataContainer instanceof YangDataDocument) {
            return ((YangDataDocument) yangDataContainer).getSchemaContext();
        }
        if (yangDataContainer instanceof YangData) {
            SchemaNode schemaNode = ((YangData<?>) yangDataContainer).getSchemaNode();
            if (null != schemaNode && null != schemaNode.getContext()) {
                return schemaNode.getContext().getSchemaContext();
            }
        }
        return null;
    }

    /**
     * 注解成员名（RFC 7952 §5.2.1），形如 {@code "模块名:注解名"}。
     *
     * <p>与数据节点成员名不同：注解名中的模块名（显式命名空间标识符）<b>必须始终存在</b>，
     * 不能套用"与父节点同命名空间则省略前缀"的规则。</p>
     *
     * <p>这个约束不是可选风格，而是由反序列化侧倒逼的：{@link #processAttribute} 走的是
     * {@link #getQNameFromJsonField(String, YangSchemaContext)}（无前缀直接返回 null），
     * 且内部用 {@code getLatestModule} 按<b>模块名</b>检索。写出的名字若不带模块名，
     * 自己生成的数据自己就读不回来。</p>
     */
    public static String getAnnotationFieldName(QName qName, YangSchemaContext schemaContext) {
        if (null == qName || null == qName.getLocalName()) {
            return null;
        }
        if (null != qName.getNamespace()
                && IETF_RESTCONF_NAMESPACE.equals(qName.getNamespace().toString())) {
            return IETF_RESTCONF_MODULE_NAME + ":" + qName.getLocalName();
        }
        if (null != schemaContext && null != qName.getNamespace()) {
            List<Module> modules = schemaContext.getModule(qName.getNamespace());
            if (null != modules && !modules.isEmpty()) {
                Module module = modules.get(0);
                String moduleName = null;
                if (null != module.getMainModule()) {
                    moduleName = module.getMainModule().getArgStr();
                }
                if (null == moduleName) {
                    moduleName = module.getArgStr();
                }
                if (null != moduleName) {
                    return moduleName + ":" + qName.getLocalName();
                }
            }
        }
        // 兜底用前缀拼名时必须同时挡 null 和空串：QName 的 prefix 可以是 ""（XML 侧
        // Converter.convert(dom4j.Attribute) 对无命名空间属性会给出 namespaceURI="" /
        // prefix=""），只判 null 会拼出 ":attr" 这种带前导冒号的非法成员名。
        String prefix = qName.getPrefix();
        if (null != prefix && !prefix.isEmpty()) {
            return prefix + ":" + qName.getLocalName();
        }
        return qName.getLocalName();
    }

    /**
     * 把一个节点的注解序列化为 RFC 7952 §5.2.1 的注解对象；没有任何可用注解时返回 {@code null}
     * （调用方据此决定"不输出该成员"，而不是输出一个空对象）。
     */
    public static ObjectNode serializeAttributes(List<Attribute> attributes, YangSchemaContext schemaContext) {
        if (null == attributes || attributes.isEmpty()) {
            return null;
        }
        ObjectNode annotationObject = null;
        for (Attribute attribute : attributes) {
            if (null == attribute) {
                continue;
            }
            String fieldName = getAnnotationFieldName(attribute.getName(), schemaContext);
            if (null == fieldName) {
                continue;
            }
            if (null == annotationObject) {
                annotationObject = MAPPER.createObjectNode();
            }
            annotationObject.put(fieldName, attribute.getValue());
        }
        return annotationObject;
    }

    /**
     * leaf-list 的注解数组（RFC 7952 §5.2.4）：与 leaf-list 的值数组<b>按下标一一对应</b>，
     * 第 i 个元素是第 i 个条目的注解对象，无注解的条目填 {@code null}。
     *
     * <p>规范允许省略尾部连续的 {@code null}，这里选择省略（保持输出紧凑）；
     * 反序列化侧 {@link #processAttribute} 只校验"注解条数不得多于条目数"，
     * 因此省略尾部 null 是安全的。</p>
     *
     * @param perEntryAttributes 按条目顺序排列的注解列表
     * @return 注解数组；所有条目都无注解时返回 {@code null}
     */
    public static ArrayNode serializeLeafListAnnotations(List<List<Attribute>> perEntryAttributes,
                                                         YangSchemaContext schemaContext) {
        if (null == perEntryAttributes || perEntryAttributes.isEmpty()) {
            return null;
        }
        int lastAnnotated = -1;
        List<ObjectNode> blocks = new ArrayList<>(perEntryAttributes.size());
        for (int i = 0; i < perEntryAttributes.size(); i++) {
            ObjectNode block = serializeAttributes(perEntryAttributes.get(i), schemaContext);
            blocks.add(block);
            if (null != block) {
                lastAnnotated = i;
            }
        }
        if (lastAnnotated < 0) {
            return null;
        }
        ArrayNode annotationArray = MAPPER.createArrayNode();
        for (int i = 0; i <= lastAnnotated; i++) {
            ObjectNode block = blocks.get(i);
            if (null == block) {
                annotationArray.addNull();
            } else {
                annotationArray.add(block);
            }
        }
        return annotationArray;
    }

    /**
     * 判断该节点的注解应作为<b>兄弟成员</b> {@code "@<名称>"} 输出（RFC 7952 §5.2.3），
     * 还是写在对象<b>内部</b>的 {@code "@"} 成员上（RFC 7952 §5.2.2）。
     *
     * <p>判据必须是 <b>schema 节点类型</b>，而不是"序列化产物是不是 JSON 对象"。
     * 后者是拿实现的副产品去反推规范语义：anyxml 的注解按 §5.2.3 就该是兄弟成员，
     * 但 {@code AnyxmlDataJsonCodec.buildElement} 目前返回 {@code null}（JSON 侧 anyxml
     * 序列化尚未实现），一旦它将来返回 {@code ObjectNode}，用产物形态判断就会把
     * anyxml 的注解悄悄丢掉。</p>
     *
     * <p>规范上只有两类节点走兄弟成员：leaf 与 anyxml。其余可承载子节点的类型
     * （container / list 条目 / anydata）一律走内部 {@code "@"}。</p>
     *
     * @return true 表示该节点的注解应输出为兄弟成员 {@code "@<名称>"}
     */
    public static boolean requiresAnnotationAsSibling(SchemaNode schemaNode) {
        return (schemaNode instanceof Leaf) || (schemaNode instanceof Anyxml);
    }

    public static  void serializeChildren(ObjectNode element, YangDataContainer yangDataContainer) {
        List<YangData<?>> children = yangDataContainer.getDataChildren();
        if (null == children) {
            return;
        }
        YangSchemaContext schemaContext = getSchemaContextOf(yangDataContainer);
        // leaf-list 的注解是与其值数组平行的数组，必须等所有条目都出现后才能定下标，
        // 故先按字段名累积，待遍历结束后统一输出（见 RFC 7952 §5.2.4）。
        Map<String, List<List<Attribute>>> leafListAnnotations = new LinkedHashMap<>();
        for (YangData child : children) {
            if (null == child || child.isDummyNode()) {
                continue;
            }
            String fieldName = JsonCodecUtil.getJsonFieldFromQName(child.getQName(),yangDataContainer);
            JsonNode childElement = YangDataJsonCodec
                    .getInstance(child.getSchemaNode())
                    .serialize(child);
            if((child.getSchemaNode() instanceof YangList)
                    || (child.getSchemaNode() instanceof LeafList)) {
                ArrayNode arrayNode = (ArrayNode) element.get(fieldName);
                if(arrayNode == null) {
                    arrayNode = newArrayNode();
                    element.put(fieldName,arrayNode);
                }
                arrayNode.add(childElement);
                if (child.getSchemaNode() instanceof LeafList) {
                    List<List<Attribute>> annotations =
                            leafListAnnotations.get(fieldName);
                    if (null == annotations) {
                        annotations = new ArrayList<>();
                        leafListAnnotations.put(fieldName, annotations);
                    }
                    annotations.add(child.getAttributes());
                }
            } else {
                element.put(fieldName, childElement);
                // 值型节点（leaf / anyxml）装不下内部的 "@" 成员，其注解作为兄弟成员
                // "@<fieldName>" 输出（RFC 7952 §5.2.3）；对象型节点（container / list 条目 /
                // anydata）由节点自身的 serialize() 写在其对象内部。判据见
                // requiresAnnotationAsSibling，用的是 schema 类型而非序列化产物形态。
                //
                // 注意要输出兄弟成员的节点恰好就是 leaf / anyxml —— 即 requiresAnnotationAsSibling
                // 判为 true 的那些，所以本层的兄弟成员不可能是 "@"，只会是 "@<数据节点名>"。
                if (requiresAnnotationAsSibling(child.getSchemaNode())) {
                    ObjectNode annotations = serializeAttributes(child.getAttributes(), schemaContext);
                    if (null != annotations) {
                        element.put(ANNOTATION_SIBLING_PREFIX + fieldName, annotations);
                    }
                }
            }
        }
        for (Map.Entry<String, List<List<Attribute>>> entry : leafListAnnotations.entrySet()) {
            ArrayNode annotations = serializeLeafListAnnotations(entry.getValue(), schemaContext);
            if (null != annotations) {
                element.put(ANNOTATION_SIBLING_PREFIX + entry.getKey(), annotations);
            }
        }
    }

    public static void processAttribute(String key, JsonNode attributeValue, YangDataContainer yangDataContainer) throws YangDataJsonCodecException {
        processAttribute(key, attributeValue, yangDataContainer, null);
    }

    /**
     * 处理一个注解成员。带 {@code validatorResultBuilder} 时，注解名里模块名解析不出来
     * 的降级事件会记成 WARNING（见 {@link #recordUnresolvedAnnotationNames}）。
     */
    public static void processAttribute(String key, JsonNode attributeValue, YangDataContainer yangDataContainer,
                                        ValidatorResultBuilder validatorResultBuilder) throws YangDataJsonCodecException {
        List<Attribute> attributeList = new ArrayList<>();
        YangSchemaContext schemaContext = null;
        if(yangDataContainer instanceof YangDataDocument){
            schemaContext = ((YangDataDocument) yangDataContainer).getSchemaContext();
        } else {
            YangData<?> yangData = (YangData<?>) yangDataContainer;
            schemaContext = yangData.getSchemaNode().getContext().getSchemaContext();
        }
        AttributeBlock attributeBlock = new AttributeBlock(attributeValue,schemaContext);
        recordUnresolvedAnnotationNames(attributeBlock, attributeValue, validatorResultBuilder);
        if (ANNOTATION_MEMBER.equals(key)) {
            //container/anydata/list
            attributeList = attributeBlock.getAttributes();
            if (attributeList.size() > 0) {
                for (Attribute attribute : attributeList) {
                    ((YangDataEntity) yangDataContainer).addAttribute(attribute);
                }
            }
        } else {
            String cKey = key.substring(1);
            QName qName = JsonCodecUtil.getQNameFromJsonField(cKey,yangDataContainer);
            List<YangData<?>> children = yangDataContainer.getDataChildren(qName);
            if( children.isEmpty()){
                return;
            }
            if(!attributeBlock.getChildren().isEmpty()){
                //leaf-list
                int size = attributeBlock.getChildren().size();
                if(size > children.size()){
                    throw new YangDataJsonCodecException(getJsonPath(attributeBlock.getJsonNode()),
                            attributeBlock.getJsonNode(),ErrorTag.BAD_ELEMENT,
                            "The size of annotations are greater than instances' size.");
                }
                for(int i =0; i< size;i++){
                    children.get(i).setAttributes(attributeBlock.getChildren().get(i).getAttributes());
                }
            } else {
                //anyxml or leaf-list
                children.get(0).setAttributes(attributeBlock.getAttributes());
            }

        }
    }

    /**
     * 把"注解名里的模块名解析不出来、已退化成 local name"记成 WARNING。
     *
     * <p>用 WARNING 而不是 ERROR：模块未知是"设备模型比控制器新"的常态，不该阻断整篇文档
     * （与 XML 侧未知元素的降级保持一致）。但也不能一声不吭——退化会丢掉模块名，
     * 静默降级比报错更难排查。</p>
     */
    private static void recordUnresolvedAnnotationNames(AttributeBlock attributeBlock, JsonNode attributeValue,
                                                        ValidatorResultBuilder validatorResultBuilder) {
        if (null == validatorResultBuilder || null == attributeBlock) {
            return;
        }
        List<String> unresolvedNames = attributeBlock.getUnresolvedAnnotationNames();
        if (null == unresolvedNames) {
            return;
        }
        for (String unresolvedName : unresolvedNames) {
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.UNKNOWN_ELEMENT);
            recordBuilder.setSeverity(Severity.WARNING);
            recordBuilder.setErrorPath(getJsonPath(attributeValue));
            recordBuilder.setBadElement(attributeValue);
            recordBuilder.setErrorMessage(new ErrorMessage("unresolvable annotation module in \""
                    + unresolvedName + "\", only the local name is kept."));
            validatorResultBuilder.addRecord(recordBuilder.build());
        }
    }

    public static ValidatorRecordBuilder<String, JsonNode> getTypeErrorRecord(JsonNode child, String expectedType){
        ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
        recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
        recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(child));
        recordBuilder.setBadElement(child);
        recordBuilder.setErrorMessage(new ErrorMessage("bad element:" + child.toString() + " does not match type " + expectedType ));
        return recordBuilder;
    }

    public static ValidatorRecordBuilder<String, JsonNode> getRestrictionErrorRecord(JsonNode child, String restriction){
        ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
        recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
        recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(child));
        recordBuilder.setBadElement(child);
        recordBuilder.setErrorMessage(new ErrorMessage("bad element:" + child.toString() + " does not respect restriction : " + restriction ));
        return recordBuilder;
    }


    public static ValidatorResult buildChildData(YangDataContainer yangDataContainer, JsonNode child, SchemaNode childSchemaNode){
        return buildChildData(yangDataContainer, child, childSchemaNode, new ExtraValidationDataJsonCodec(), null);
    }

    public static ValidatorResult buildChildData(YangDataContainer yangDataContainer, JsonNode child, SchemaNode childSchemaNode, ExtraValidationDataJsonCodec extraValidationData){
        return buildChildData(yangDataContainer, child, childSchemaNode, extraValidationData, null);
    }

    public static ValidatorResult buildChildData(YangDataContainer yangDataContainer, JsonNode child,
                                                 SchemaNode childSchemaNode, ExtraValidationDataJsonCodec extraValidationData,
                                                 AnydataValidationContextResolver resolver){
        ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
        if((childSchemaNode instanceof YangList) || (childSchemaNode instanceof LeafList)) {
            if(!child.isArray() && !extraValidationData.isNodeInJsonArray(child)){
                ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
                recordBuilder.setErrorPath(extraValidationData.getJsonPath(child));
                recordBuilder.setBadElement(child);
                recordBuilder.setErrorMessage(new ErrorMessage("bad element: expected an array and get an element."));
                validatorResultBuilder.addRecord(recordBuilder.build());
                return validatorResultBuilder.build();
            }
        }
        if(child.isArray() && !child.toString().equals("[null]")) {
            if((childSchemaNode instanceof YangList) || (childSchemaNode instanceof LeafList)) {
                int size = child.size();
                for (int i =0;i < size;i++) {
                    JsonNode childElement = child.get(i);
                    extraValidationData.addJsonChildArray(childElement);
                    extraValidationData.addJsonChild(child, childElement, Integer.toString(i));
                    validatorResultBuilder.merge(buildChildData(yangDataContainer,childElement,childSchemaNode,
                            extraValidationData, resolver));
                }
            } else {
                ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
                recordBuilder.setErrorPath(extraValidationData.getJsonPath(child));
                recordBuilder.setBadElement(child);
                recordBuilder.setErrorMessage(new ErrorMessage(
                        "bad element:" +childSchemaNode.getJsonIdentifier()));
                validatorResultBuilder.addRecord(recordBuilder.build());
            }
            return validatorResultBuilder.build();
        }
        String sourcePath = extraValidationData.getJsonPath(child);
        YangDataJsonCodec sonCodec = YangDataJsonCodec.getInstance(childSchemaNode, resolver, sourcePath);
        YangData<?> sonData = sonCodec.deserialize(child, validatorResultBuilder);
        if (null == sonData) {
            return validatorResultBuilder.build();
        }
        try {
            if (sonData.getIdentifier() instanceof PositionalListIdentifier) {
                yangDataContainer.addDataChild(sonData, false);
            } else {
                YangData<?> oldData = yangDataContainer.getDataChild(sonData.getIdentifier());
                if (oldData != null) {
                    YangDataOperator dataOperator = new YangDataOperatorImpl(yangDataContainer);
                    dataOperator.merge((YangData<? extends DataNode>) sonData, false);
                } else {
                    yangDataContainer.addDataChild(sonData, false);
                }
            }

        } catch (YangDataException e) {
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(e.getErrorTag());
            recordBuilder.setErrorPath(child.toString());
            recordBuilder.setBadElement(child);
            recordBuilder.setErrorMessage(e.getErrorMsg());
            validatorResultBuilder.addRecord(recordBuilder.build());
            return validatorResultBuilder.build();
        }
        sonData = yangDataContainer.getDataChild(sonData.getIdentifier());
        if (sonData instanceof YangDataContainer) {
            validatorResultBuilder.merge(buildChildrenData((YangDataContainer) sonData, child, extraValidationData,
                    resolver));
        } else if (sonData instanceof RpcData){

        }
        return validatorResultBuilder.build();
    }

    /**
     * build child data according to parent schema and json
     * @param schemaNodeContainer parent schema or schema context
     * @param child  json representation of child
     * @param validatorResultBuilder validator result builder
     * @return YangData representation
     */
    public static YangData<?> buildChildData(SchemaNodeContainer schemaNodeContainer,
                                             JsonNode child,
                                             ValidatorResultBuilder validatorResultBuilder){
        if (child.isNull()) {
            return null;
        }
        int size = 0;
        Iterator<String> fields = child.fieldNames();
        while (fields.hasNext()) {
            fields.next();
            size++;
        }
        if(size == 0) {
            return null;
        }
        if(size > 1) {
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(child));
            recordBuilder.setBadElement(child);
            recordBuilder.setErrorMessage(new ErrorMessage("wrong format, only one root node can be allowed."));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        Map.Entry<String,JsonNode> entry = child.fields().next();
        String fieldName = entry.getKey();
        JsonNode value = entry.getValue();
        YangSchemaContext schemaContext = null;
        if( schemaNodeContainer instanceof YangSchemaContext){
            schemaContext= (YangSchemaContext) schemaNodeContainer;
        } else {
            SchemaNode schemaNode = (SchemaNode) schemaNodeContainer;
            schemaContext = schemaNode.getContext().getSchemaContext();
        }
        QName fieldQName = getQNameFromJsonField(fieldName,schemaContext);
        if(null == fieldQName){
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(child));
            recordBuilder.setBadElement(child);
            recordBuilder.setErrorMessage(new ErrorMessage("unrecognized node:"+ fieldName));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        SchemaNode childSchemaNode = schemaNodeContainer.getDataNodeChild(fieldQName);
        if(null == childSchemaNode){
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(JsonCodecUtil.getJsonPath(child));
            recordBuilder.setBadElement(child);
            recordBuilder.setErrorMessage(new ErrorMessage("unrecognized node:"+ fieldName));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        JsonNode childJson = null;
        if(childSchemaNode instanceof MultiInstancesDataNode){
            ArrayNode arrayNode = (ArrayNode) value;
            childJson = arrayNode.get(0);
        } else {
            childJson = value;
        }

        YangDataJsonCodec<?,?> sonCodec = YangDataJsonCodec.getInstance(childSchemaNode);
        YangData<?> sonData = sonCodec.deserialize(childJson, validatorResultBuilder);
        if (null == sonData) {
            return null;
        }

        if (sonData instanceof YangDataContainer) {
            validatorResultBuilder.merge(buildChildrenData((YangDataContainer) sonData, childJson));
        }
        return sonData;
    }
    public static ValidatorResult buildChildrenData(YangDataContainer yangDataContainer, JsonNode element) {
        return buildChildrenData(yangDataContainer, element, (AnydataValidationContextResolver) null);
    }

    public static ValidatorResult buildChildrenData(YangDataContainer yangDataContainer, JsonNode element,
                                                    AnydataValidationContextResolver resolver) {
        ExtraValidationDataJsonCodec extraValidationData = new ExtraValidationDataJsonCodec();
        ValidatorResult validatorResult = buildChildrenData(yangDataContainer, element, extraValidationData, resolver);
        if(validatorResult.getRecords() == null){
            return validatorResult;
        }
        ValidatorResultBuilder validatorResultBuilderWithErrorPath = new ValidatorResultBuilder();
        for(ValidatorRecord record : validatorResult.getRecords()){
            ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
            JsonNode tempJsonNode = (JsonNode) record.getBadElement();
            recordBuilder.setErrorTag(record.getErrorTag());
            if(record.getErrorPath() != null && !record.getErrorPath().toString().isEmpty()) {
                recordBuilder.setErrorPath(record.getErrorPath().toString());
            }else{
                recordBuilder.setErrorPath(extraValidationData.getJsonPath(tempJsonNode));
            }
            recordBuilder.setBadElement(tempJsonNode);
            recordBuilder.setErrorMessage(record.getErrorMsg());
            // Preserve the severity and app tag recorded by the codec.
            recordBuilder.setSeverity(record.getSeverity());
            recordBuilder.setErrorAppTag(record.getErrorAppTag());
            validatorResultBuilderWithErrorPath.addRecord(recordBuilder.build());
        }
        return validatorResultBuilderWithErrorPath.build();
    }
    public static ValidatorResult buildChildrenData(YangDataContainer yangDataContainer, JsonNode element, ExtraValidationDataJsonCodec extraValidationData) {
        return buildChildrenData(yangDataContainer, element, extraValidationData, null);
    }

    public static ValidatorResult buildChildrenData(YangDataContainer yangDataContainer, JsonNode element,
                                                    ExtraValidationDataJsonCodec extraValidationData,
                                                    AnydataValidationContextResolver resolver) {
        ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
        SchemaNodeContainer schemaNodeContainer = null;
        if (yangDataContainer instanceof YangDataDocument) {
            YangDataDocument doc = (YangDataDocument) yangDataContainer;
            schemaNodeContainer = YangDataUtil.getSchemaNodeContainerForDocument(doc);
        } else {
            YangData<?> yangData = (YangData<?>) yangDataContainer;
            schemaNodeContainer = (SchemaNodeContainer) yangData.getSchemaNode();
        }
        Iterator<Map.Entry<String, JsonNode>> fields = element.fields();
        List<Map.Entry<String, JsonNode>> attributes = new ArrayList<>();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String fieldName = field.getKey();
            JsonNode child = field.getValue();
            // Record parent-child relationship for JSON path generation
            extraValidationData.addJsonChild(element, child, fieldName);
            if (fieldName.startsWith("@")) {
                attributes.add(field);
                continue;
            }
            QName qName = JsonCodecUtil.getQNameFromJsonField(fieldName,yangDataContainer);
            SchemaNode sonSchemaNode = schemaNodeContainer.getTreeNodeChild(qName);
            // Strict by default: unknown and inactive (if-feature / deviation) elements are
            // errors. In lenient mode inactive elements are accepted as-is (partial device
            // data), unknown elements still error.
            boolean sonInactive = sonSchemaNode != null && !sonSchemaNode.isActive();
            if (sonSchemaNode == null || (sonInactive && !getValidationOptions(yangDataContainer).isEnabled())) {
                ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(ErrorTag.UNKNOWN_ELEMENT);
                recordBuilder.setErrorPath(extraValidationData.getJsonPath(child));
                recordBuilder.setBadElement(child);
                recordBuilder.setErrorMessage(new ErrorMessage(
                        "unrecognized element:" + fieldName));
                validatorResultBuilder.addRecord(recordBuilder.build());
                continue;
            }
            if (sonInactive) {
                continue;
            }

            validatorResultBuilder.merge(buildChildData(yangDataContainer,child,sonSchemaNode, extraValidationData,
                    resolver));

        }
        for(Map.Entry<String,JsonNode> attribute:attributes){
            try {
                processAttribute(attribute.getKey(), attribute.getValue(), yangDataContainer, validatorResultBuilder);
            } catch (YangDataJsonCodecException e) {
                ValidatorRecordBuilder<String, JsonNode> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(e.getErrorTag());
                recordBuilder.setErrorMessage(e.getErrorMsg());
                recordBuilder.setErrorPath(e.getErrorPath());
                recordBuilder.setBadElement(e.getBadElement());
                recordBuilder.setSeverity(e.getSeverity());
                recordBuilder.setErrorAppTag(e.getErrorAppTag());
                validatorResultBuilder.addRecord(recordBuilder.build());
            }
        }
        return validatorResultBuilder.build();
    }

    private static org.yangcentral.yangkit.model.api.LenientValidationOptions getValidationOptions(
            YangDataContainer yangDataContainer) {
        if (yangDataContainer instanceof YangDataDocument) {
            return ((YangDataDocument) yangDataContainer).getSchemaContext().getValidationOptions();
        }
        YangData<?> data = (YangData<?>) yangDataContainer;
        return data.getSchemaNode().getContext().getSchemaContext().getValidationOptions();
    }



}
