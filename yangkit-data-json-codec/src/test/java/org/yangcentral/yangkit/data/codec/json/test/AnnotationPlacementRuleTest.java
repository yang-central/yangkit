package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.JsonCodecUtil;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonParser;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonWriter;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Anyxml;
import org.yangcentral.yangkit.model.api.stmt.Container;
import org.yangcentral.yangkit.model.api.stmt.Leaf;
import org.yangcentral.yangkit.model.api.stmt.LeafList;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.model.api.stmt.YangList;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 注解放置位置的<b>判据</b>测试（RFC 7952 §5.2.2 / §5.2.3）。
 *
 * <p>回归背景：判断某个节点的注解该写在对象内部的 {@code "@"} 还是作为兄弟成员
 * {@code "@<名称>"}，一度是用"序列化产物是不是 JSON 对象"来反推的。那是拿实现的副产品
 * 去猜规范语义，只是<b>碰巧</b>对——anyxml 的注解按 §5.2.3 就该是兄弟成员，但
 * {@code AnyxmlDataJsonCodec.buildElement} 目前返回 {@code null}（JSON 侧 anyxml 序列化
 * 尚未实现），所以"不是对象"恰好成立；一旦 anyxml 被实现成返回 {@code ObjectNode}，
 * 用产物形态判断就会静默丢掉 anyxml 的注解。</p>
 *
 * <p>本测试直接锁定判据本身：{@link JsonCodecUtil#requiresAnnotationAsSibling} 必须按
 * schema 节点类型作答，而不是看序列化结果。这样即便将来 anyxml 的序列化被实现，
 * 也不会因为产物形态变化而改变注解的落点。</p>
 */
public class AnnotationPlacementRuleTest {

    private static final String YANG_RESOURCE = "annotation/annotation.yang";
    private static final String ANYXML_YANG_RESOURCE = "annotation/annotation-anyxml.yang";
    private static final String JSON_RESOURCE = "annotation/valid_annotation.json";
    private static final String MODULE_NAME = "insa-annotation";
    private static final String ANYXML_MODULE_NAME = "insa-annotation-anyxml";

    private YangSchemaContext schemaContext(String resource, String moduleName) throws Exception {
        InputStream yang = this.getClass().getClassLoader().getResourceAsStream(resource);
        assertNotNull(yang, "缺少测试资源：" + resource);
        YangSchemaContext schemaContext = YangYinParser.parse(yang, moduleName, null);
        ValidatorResult result = schemaContext.validate();
        assertTrue(result.isOk(), "测试用 yang 模块必须合法：" + result);
        return schemaContext;
    }

    private YangSchemaContext schemaContext() throws Exception {
        return schemaContext(YANG_RESOURCE, MODULE_NAME);
    }

    private JsonNode readJson() throws IOException {
        InputStream json = this.getClass().getClassLoader().getResourceAsStream(JSON_RESOURCE);
        assertNotNull(json, "缺少测试资源：" + JSON_RESOURCE);
        return new ObjectMapper().readTree(json);
    }

    /** 按本地名在一层里找 schema 子节点（避免为测试铺 namespace 管道）。 */
    private SchemaNode findChild(SchemaNodeContainer container, String localName) {
        List<SchemaNode> children = container.getTreeNodeChildren();
        if (null == children) {
            return null;
        }
        for (SchemaNode child : children) {
            if (null != child && localName.equals(child.getArgStr())) {
                return child;
            }
        }
        return null;
    }

    /** 从模块顶层开始，沿本地名逐级下钻取 schema 节点。 */
    private SchemaNode schemaNodeOf(YangSchemaContext schemaContext, String... path) {
        List<String> steps = Arrays.asList(path);
        SchemaNodeContainer container = schemaContext;
        SchemaNode current = null;
        for (String localName : steps) {
            current = findChild(container, localName);
            assertNotNull(current, "找不到 schema 节点：" + String.join("/", path));
            if (!steps.get(steps.size() - 1).equals(localName)) {
                assertTrue(current instanceof SchemaNodeContainer,
                        localName + " 不是容器，无法继续下钻：" + String.join("/", path));
                container = (SchemaNodeContainer) current;
            }
        }
        return current;
    }

    /**
     * 判据必须按 schema 类型作答：leaf 走兄弟成员，container / list 走内部 {@code "@"}。
     */
    @Test
    public void placementRuleFollowsSchemaType() throws Exception {
        YangSchemaContext schemaContext = schemaContext();

        SchemaNode leaf = schemaNodeOf(schemaContext, "network", "name");
        assertTrue(leaf instanceof Leaf, "前提不成立：name 应是 leaf，实际 " + leaf.getClass());
        assertTrue(JsonCodecUtil.requiresAnnotationAsSibling(leaf),
                "leaf 的注解应是兄弟成员（RFC 7952 §5.2.3）");

        SchemaNode leafList = schemaNodeOf(schemaContext, "network", "tags");
        assertTrue(leafList instanceof LeafList, "前提不成立：tags 应是 leaf-list");
        assertFalse(JsonCodecUtil.requiresAnnotationAsSibling(leafList),
                "leaf-list 的注解是平行数组，不走单个兄弟成员");

        SchemaNode container = schemaNodeOf(schemaContext, "network");
        assertTrue(container instanceof Container, "前提不成立：network 应是 container");
        assertFalse(JsonCodecUtil.requiresAnnotationAsSibling(container),
                "container 的注解应写在对象内部的 \"@\"（RFC 7952 §5.2.2）");

        SchemaNode list = schemaNodeOf(schemaContext, "network", "nodes");
        assertTrue(list instanceof YangList, "前提不成立：nodes 应是 list");
        assertFalse(JsonCodecUtil.requiresAnnotationAsSibling(list),
                "list 条目的注解应写在对象内部的 \"@\"（RFC 7952 §5.2.2）");
    }

    /**
     * 两类节点必须得出<b>不同</b>的落点，否则判据失去区分力。
     */
    @Test
    public void valueNodesAndObjectNodesAreDistinguished() throws Exception {
        YangSchemaContext schemaContext = schemaContext();

        SchemaNode leaf = schemaNodeOf(schemaContext, "network", "name");
        SchemaNode container = schemaNodeOf(schemaContext, "network");

        assertTrue(JsonCodecUtil.requiresAnnotationAsSibling(leaf),
                "leaf 必须判定为兄弟成员");
        assertFalse(JsonCodecUtil.requiresAnnotationAsSibling(container),
                "container 必须判定为内部 \"@\"");
        assertFalse(JsonCodecUtil.requiresAnnotationAsSibling(leaf)
                        == JsonCodecUtil.requiresAnnotationAsSibling(container),
                "两类节点必须得出不同的落点，否则判据失去区分力");
    }

    /**
     * anyxml 是"值型节点"，其注解应按 §5.2.3 作为兄弟成员——<b>与它的序列化是否已实现无关</b>。
     *
     * <p>这条正是旧判据（看序列化产物形态）会踩的坑：现在 anyxml 的 buildElement 返回 null，
     * 旧的"不是 ObjectNode 就当兄弟"恰好也对；但判据一旦依赖产物形态，anyxml 序列化一实现
     * 就会退化。这里直接对判据断言，把规范依据钉死。</p>
     */
    @Test
    public void anyxmlIsSiblingEvenThoughItsSerializationIsUnimplemented() throws Exception {
        YangSchemaContext schemaContext = schemaContext(ANYXML_YANG_RESOURCE, ANYXML_MODULE_NAME);

        SchemaNode anyxml = schemaNodeOf(schemaContext, "root", "payload");
        assertTrue(anyxml instanceof Anyxml, "前提不成立：payload 应是 anyxml，实际 " + anyxml.getClass());
        assertTrue(JsonCodecUtil.requiresAnnotationAsSibling(anyxml),
                "anyxml 的注解应是兄弟成员（RFC 7952 §5.2.3），不应取决于其序列化产物形态");
    }

    /**
     * 端到端确认：注解确实落在正确的位置上（leaf 走兄弟成员，container 走内部）。
     *
     * <p>与 {@link JsonCodecAnnotationTest} 中 leaf-list 下标对齐的断言互补——
     * 这条管"两种落点没有互换"。</p>
     */
    @Test
    public void annotationsLandInTheRightPlace() throws Exception {
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument document = new YangDataDocumentJsonParser(schemaContext())
                .parse(readJson(), builder);
        assertNotNull(document, "解析结果不应为 null");
        assertTrue(builder.build().isOk(), "解析不应产生错误：" + builder.build().getRecords());

        JsonNode output = new YangDataDocumentJsonWriter().write(document);
        String network = "/ietf-restconf:data/insa-annotation:network";

        assertFalse(output.at(network + "/@").isMissingNode(),
                "container 的注解应在对象内部（RFC 7952 §5.2.2）：" + output);
        assertFalse(output.at(network + "/@name").isMissingNode(),
                "leaf 的注解应是兄弟成员 \"@name\"（RFC 7952 §5.2.3）：" + output);
        assertTrue(output.at(network + "/name/@").isMissingNode(),
                "leaf 是值型节点，不可能持有内部的 \"@\"：" + output);
        assertEquals("container-level", output.at(network + "/@").get(MODULE_NAME + ":comment").asText(),
                "container 注解的值不对：" + output);
    }
}
