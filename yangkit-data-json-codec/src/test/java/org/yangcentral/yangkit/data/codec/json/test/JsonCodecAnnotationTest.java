package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.Attribute;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecord;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.api.model.YangDataEntity;
import org.yangcentral.yangkit.data.codec.json.JsonCodecUtil;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonParser;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonWriter;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RFC 7952 §5.2 注解（annotation）读写对称性测试。
 *
 * <p>回归背景：序列化侧原本完全缺失属性写回（{@code YangDataJsonCodec.serialize} 取了
 * {@code getAttributes()} 却从未使用），导致"读得进、写不出"——parse 之后再 serialize，
 * 所有 {@code "@"} 注解静默消失且没有任何告警。这里锁定三种指针形状，避免再次退化：</p>
 * <ul>
 *   <li>container / list 条目 → 对象内的 {@code "@"} 成员（§5.2.2）</li>
 *   <li>leaf → 兄弟成员 {@code "@<名称>"}（§5.2.3）</li>
 *   <li>leaf-list → 平行数组，无注解处填 {@code null}，尾部 null 可省略（§5.2.4）</li>
 * </ul>
 *
 * <p><b>断言方式的约定</b>：不要用 {@code output.contains(...)} 判断结构性属性。字符串包含
 * 对"值还在不在"有效，但对"位置对不对"完全无感——例如 leaf-list 注解数组若丢掉 {@code null}
 * 占位，输出仍同时包含 {@code "@tags"} 和注解值，自回读也不报错、两轮序列化也一致，
 * 于是四个断言会全部通过，而注解实际已错位到错误的条目上。结构性属性必须用
 * {@link JsonNode#at(String)} 取到具体节点后再断言。</p>
 */
public class JsonCodecAnnotationTest {

    private static final String YANG_RESOURCE = "annotation/annotation.yang";
    private static final String JSON_RESOURCE = "annotation/valid_annotation.json";
    private static final String MODULE_NAME = "insa-annotation";
    private static final String DATA_PATH = "/ietf-restconf:data";
    private static final String NETWORK_PATH = DATA_PATH + "/insa-annotation:network";

    /**
     * 构建 schema context。
     *
     * <p>{@code validate()} 是必需的，不是可选项：它会执行 {@code module.init()}，
     * 而 {@code MainModule.namespace} 等字段正是在那里赋值的。漏掉这一步，
     * 编解码器里每一次 namespace 查询都会抛 NPE。</p>
     */
    private YangSchemaContext schemaContext() throws Exception {
        InputStream yang = this.getClass().getClassLoader().getResourceAsStream(YANG_RESOURCE);
        assertNotNull(yang, "缺少测试资源：" + YANG_RESOURCE);
        YangSchemaContext schemaContext = YangYinParser.parse(yang, MODULE_NAME, null);
        ValidatorResult result = schemaContext.validate();
        assertTrue(result.isOk(), "测试用 yang 模块必须合法：" + result);
        return schemaContext;
    }

    private JsonNode readJson() throws IOException {
        InputStream json = this.getClass().getClassLoader().getResourceAsStream(JSON_RESOURCE);
        assertNotNull(json, "missing test resource: " + JSON_RESOURCE);
        return new ObjectMapper().readTree(json);
    }

    /** 解析一次，并要求解析过程无错误。 */
    private YangDataDocument parse(JsonNode json) throws Exception {
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument document = new YangDataDocumentJsonParser(schemaContext()).parse(json, builder);
        assertNotNull(document, "解析结果不应为 null");
        assertTrue(builder.build().isOk(), "解析不应产生错误：" + builder.build().getRecords());
        return document;
    }

    private JsonNode serialize(YangDataDocument document) {
        return new YangDataDocumentJsonWriter().write(document);
    }

    private JsonNode serializeOnce() throws Exception {
        return serialize(parse(readJson()));
    }

    /** 取节点上的注解，key 为注解本地名（不含模块名），value 为注解值。 */
    private Map<String, String> annotationsOf(YangDataEntity entity) {
        Map<String, String> values = new LinkedHashMap<>();
        if (null == entity) {
            return values;
        }
        List<Attribute> attributes = entity.getAttributes();
        if (null == attributes) {
            return values;
        }
        for (Attribute attribute : attributes) {
            if (null == attribute || null == attribute.getName()) {
                continue;
            }
            values.put(attribute.getName().getLocalName(), attribute.getValue());
        }
        return values;
    }

    /** 按本地名取子节点（含 leaf-list 的全部条目，按文档顺序）。 */
    private List<YangData<?>> childrenNamed(YangDataContainer container, String localName) {
        List<YangData<?>> matched = new ArrayList<>();
        List<YangData<?>> children = container.getDataChildren();
        if (null == children) {
            return matched;
        }
        for (YangData<?> child : children) {
            if (null != child && null != child.getQName()
                    && localName.equals(child.getQName().getLocalName())) {
                matched.add(child);
            }
        }
        return matched;
    }

    private YangData<?> childNamed(YangDataContainer container, String localName) {
        List<YangData<?>> matched = childrenNamed(container, localName);
        return matched.isEmpty() ? null : matched.get(0);
    }

    private YangDataContainer networkOf(YangDataDocument document) {
        YangData<?> network = childNamed(document, "network");
        assertNotNull(network, "未解析出 network 容器");
        assertTrue(network instanceof YangDataContainer, "network 应为容器节点");
        return (YangDataContainer) network;
    }

    /**
     * 注解必须真的落在内存中的对应节点上，而不只是"解析没报错"。
     *
     * <p>这条断言是必要的：早先版本只断言 {@code document != null} 与 {@code isOk()}，
     * 即便注解一个都没被解析也会通过，属于空断言。这里逐个节点校验注解的归属。</p>
     */
    @Test
    public void annotationsAreDeserialized() throws Exception {
        YangDataDocument document = parse(readJson());

        assertEquals("document-level", annotationsOf(document).get("comment"),
                "文档级注解未落到 document 上：" + annotationsOf(document));

        YangDataContainer network = networkOf(document);
        assertEquals("container-level", annotationsOf((YangDataEntity) network).get("comment"),
                "容器注解未落到 network 上：" + annotationsOf((YangDataEntity) network));

        assertEquals("leaf-level", annotationsOf(childNamed(network, "name")).get("comment"),
                "leaf 注解未落到 name 上");

        List<YangData<?>> tags = childrenNamed(network, "tags");
        assertEquals(2, tags.size(), "leaf-list 条目数不对");
        assertFalse(annotationsOf(tags.get(0)).containsKey("comment"),
                "第一个条目（core）本应无注解，却读到了：" + annotationsOf(tags.get(0)));
        assertEquals("tag-edge-level", annotationsOf(tags.get(1)).get("comment"),
                "第二个条目（edge）的注解缺失或错位");

        List<YangData<?>> nodes = childrenNamed(network, "nodes");
        assertEquals(2, nodes.size(), "list 条目数不对");
        assertEquals("list-entry-level", annotationsOf(nodes.get(0)).get("comment"),
                "list 条目注解未落到第一个条目上");
    }

    /**
     * 核心回归：注解必须出现在序列化输出中，三种形状一个都不能少。
     *
     * <p>这里只校验"存在性"，结构性校验（尤其是 leaf-list 的下标对齐）在
     * {@link #leafListAnnotationsAreIndexAligned()} 中单独断言。</p>
     */
    @Test
    public void annotationsAreSerialized() throws Exception {
        String output = serializeOnce().toString();

        assertTrue(output.contains("\"@\""),
                "缺少容器 / list 条目的 \"@\" 注解成员（RFC 7952 §5.2.2）：" + output);
        assertTrue(output.contains("\"@name\""),
                "缺少 leaf 的 \"@name\" 兄弟成员（RFC 7952 §5.2.3）：" + output);
        assertTrue(output.contains("\"@tags\""),
                "缺少 leaf-list 的 \"@tags\" 平行数组（RFC 7952 §5.2.4）：" + output);
        assertTrue(output.contains(MODULE_NAME + ":comment"),
                "注解成员名必须带模块名（RFC 7952 §5.2.1）：" + output);
        assertTrue(output.contains("container-level") && output.contains("leaf-level")
                        && output.contains("tag-edge-level") && output.contains("list-entry-level"),
                "注解值丢失：" + output);
    }

    /**
     * 回归：属性 QName 无命名空间（模块）时，注解成员名不得带前导冒号。
     *
     * <p>XML 侧 {@code Converter.convert(dom4j.Attribute)} 对无命名空间属性给出的是
     * {@code namespaceURI="" / prefix=""}（dom4j 对无命名空间返回空串而非 null），
     * 即 {@code QName("", "", name)}。只判 {@code prefix != null} 的兜底会拼出
     * {@code ":plain"}——一个在任何解释下都不合法的成员名：RFC 7952 §5.2.1 的 ABNF 是
     * {@code annotation-name = identifier ":" identifier}，冒号两侧都必须是标识符。</p>
     */
    @Test
    public void noNamespaceAttributeHasNoLeadingColon() throws Exception {
        YangSchemaContext schemaContext = schemaContext();
        // 与 XML 侧 Converter.convert(无命名空间属性) 产出的 QName 形态一致
        QName noNamespace = new QName("", "", "plain");
        assertEquals("plain", JsonCodecUtil.getAnnotationFieldName(noNamespace, schemaContext),
                "无命名空间属性的注解名不应带前导冒号");

        YangDataDocument document = parse(readJson());
        YangData<?> name = childNamed(networkOf(document), "name");
        assertNotNull(name, "未解析出 name 叶子");
        ((YangDataEntity<?>) name).addAttribute(new Attribute(noNamespace, "v"));

        JsonNode output = serialize(document);
        JsonNode annotations = output.at(NETWORK_PATH + "/@name");
        assertTrue(annotations.isObject(), "leaf 注解应为兄弟成员 @name：" + output);
        assertTrue(annotations.has("plain"),
                "无命名空间属性的注解成员名应为 plain，实际：" + annotations);
        assertFalse(annotations.has(":plain"),
                "注解成员名出现了前导冒号：" + annotations);
        assertEquals("v", annotations.get("plain").asText());
    }

    /**
     * 未知模块注解的降级契约（T1）：不崩、保住 local name、留一条 WARNING。
     *
     * <p>RFC 7952 §5.2.1 要求注解名是"模块名:注解名"，但模块不在 schema context 里是常态
     * （设备模型比控制器新），不能因此丢掉整条注解，也不能造一个 {@code QName == null}
     * 的属性——后者会让 {@code YangAbstractDataEntry.getAttribute} 里的
     * {@code attribute.getName().equals(...)} 直接 NPE，把同一节点上的合法注解一起拖垮。</p>
     *
     * <p>降级的代价是明确的：模块名丢失，JSON 写回时只剩 local name。所以必须留记录，
     * 否则就是静默降级。</p>
     */
    @Test
    public void unknownModuleAnnotationDegradesToLocalName() throws Exception {
        // 未知模块注解 + 合法注解放在同一个 "@" 里：修复前这里会 NPE
        String json = "{ \"data\": { \"insa-annotation:network\": {"
                + " \"@\": { \"unknown-mod:note\": \"v1\", \"insa-annotation:comment\": \"v2\" },"
                + " \"name\": \"n\" } } }";

        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument document = new YangDataDocumentJsonParser(schemaContext())
                .parse(new ObjectMapper().readTree(json), builder);
        ValidatorResult result = builder.build();

        // 1. 不崩、不阻断
        assertNotNull(document, "解析结果不应为 null");
        assertTrue(result.isOk(), "未知模块注解不应阻断解析：" + result.getRecords());

        // 2. 降级必须可观测
        List<ValidatorRecord<?, ?>> records = result.getRecords();
        assertNotNull(records, "未知模块注解必须留下记录，不能静默降级");
        assertEquals(1, records.size(), "应恰好一条降级记录：" + records);
        assertEquals(Severity.WARNING, records.get(0).getSeverity(),
                "降级应是 WARNING 而非 ERROR：" + records.get(0));

        // 3. local name 保住，且不存在 QName == null 的属性
        YangDataContainer network = networkOf(document);
        List<Attribute> attributes = ((YangDataEntity<?>) network).getAttributes();
        assertNotNull(attributes);
        assertEquals(2, attributes.size(), "降级注解不应挤掉合法注解：" + annotationsOf((YangDataEntity) network));
        Map<String, String> annotations = annotationsOf((YangDataEntity) network);
        assertEquals("v1", annotations.get("note"), "未知模块注解的 local name 未保住：" + annotations);
        assertEquals("v2", annotations.get("comment"), "合法注解被降级连累：" + annotations);
        for (Attribute attribute : attributes) {
            assertNotNull(attribute.getName(), "不得出现 QName == null 的属性");
            assertNotNull(attribute.getName().getNamespace(),
                    "namespace 不得为 null：QName.equals 里是 this.getNamespace().equals(...)");
        }

        // 4. 写回 JSON：降级成 local name，不带前导冒号，合法注解不受影响
        JsonNode annotationsNode = serialize(document).at(NETWORK_PATH + "/@");
        assertTrue(annotationsNode.isObject(), "容器注解块缺失：" + annotationsNode);
        assertEquals("v1", annotationsNode.get("note").asText(),
                "降级后的注解未按 local name 写出：" + annotationsNode);
        assertEquals("v2", annotationsNode.get("insa-annotation:comment").asText(),
                "合法注解被降级连累：" + annotationsNode);
        assertFalse(annotationsNode.has(":note"), "不得写出前导冒号：" + annotationsNode);
    }

    /**
     * leaf-list 的注解数组必须与值数组按下标一一对应。
     *
     * <p>这是本组测试里最容易漏的一条。若实现丢掉 {@code null} 占位、把注解数组压缩成
     * {@code [{"...":"tag-edge-level"}]}，则"注解存在""能回读""两轮一致"三个断言都会通过，
     * 但注解已经错位到第一个条目（core）上——语义错了却不报错。故必须按结构断言。</p>
     */
    @Test
    public void leafListAnnotationsAreIndexAligned() throws Exception {
        JsonNode output = serializeOnce();

        JsonNode values = output.at(NETWORK_PATH + "/tags");
        assertTrue(values.isArray() && values.size() == 2, "leaf-list 值数组异常：" + values);

        JsonNode annotations = output.at(NETWORK_PATH + "/@tags");
        assertTrue(annotations.isArray(), "缺少 leaf-list 注解数组：" + output);
        assertEquals(values.size(), annotations.size(),
                "注解数组必须与值数组等长（无注解的条目填 null），实际：" + annotations);
        assertTrue(annotations.get(0).isNull(),
                "第一个条目（core）无注解，对应位置必须是 null，实际：" + annotations);
        assertEquals("tag-edge-level",
                annotations.get(1).get(MODULE_NAME + ":comment").asText(),
                "第二个条目（edge）的注解错位了：" + annotations);
    }

    /**
     * 自产数据必须能自回读，且回读后注解仍在。
     *
     * <p>只断言"回读不报错"是不够的：注解被整个丢弃时，回读同样不会报错。
     * 这条最容易被忽略——若把注解写到了反序列化侧不接受的位置（例如 rpc 根对象上，
     * 那里要求"有且仅有一个成员"），就会出现"自己写的 JSON 自己读不回"。</p>
     */
    @Test
    public void serializedOutputCanBeParsedBack() throws Exception {
        YangDataDocument reparsed = parse(serializeOnce());

        assertEquals("document-level", annotationsOf(reparsed).get("comment"),
                "回读后文档级注解丢失");
        YangDataContainer network = networkOf(reparsed);
        assertEquals("container-level", annotationsOf((YangDataEntity) network).get("comment"),
                "回读后容器注解丢失");
        assertEquals("leaf-level", annotationsOf(childNamed(network, "name")).get("comment"),
                "回读后 leaf 注解丢失");

        List<YangData<?>> tags = childrenNamed(network, "tags");
        assertEquals(2, tags.size(), "回读后 leaf-list 条目数不对");
        assertEquals("tag-edge-level", annotationsOf(tags.get(1)).get("comment"),
                "回读后 leaf-list 注解丢失或错位");
    }

    /**
     * 序列化幂等：parse→serialize→parse→serialize 两轮输出应完全一致。
     *
     * <p>能拦住"注解被重复追加"这类不稳定写入。<b>但它拦不住"注解整体缺失"</b>——
     * 两轮都缺失时输出同样一致——也拦不住下标错位（错位是稳定的）。这两类分别由
     * {@link #annotationsAreSerialized()} 和 {@link #leafListAnnotationsAreIndexAligned()} 覆盖。</p>
     */
    @Test
    public void serializationIsIdempotent() throws Exception {
        JsonNode first = serializeOnce();
        JsonNode second = serialize(parse(first));

        assertEquals(first.toString(), second.toString(),
                "两轮序列化输出不一致，注解在往返中未保持稳定");
    }
}
