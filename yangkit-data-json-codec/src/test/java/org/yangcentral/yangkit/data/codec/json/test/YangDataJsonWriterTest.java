package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.JsonCodecUtil;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonParser;
import org.yangcentral.yangkit.data.codec.json.YangDataJsonCodec;
import org.yangcentral.yangkit.data.codec.json.YangDataJsonWriter;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.MultiInstancesDataNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.YangList;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link YangDataJsonWriter#write} 的回归测试。
 *
 * <p><b>回归背景</b>：{@code write()} 原先每次调用都 {@code new ObjectMapper()} 并
 * {@code enable(INDENT_OUTPUT)}，只为拿一个空 {@code ObjectNode}。这与同包 per-node 序列化路径
 * （{@code JsonCodecUtil.serializeChildren} 等）早已改用共享 mapper 的做法不一致，属于漏改；
 * 现改为复用 {@link JsonCodecUtil#newObjectNode()}。</p>
 *
 * <p><b>为什么必须有这个测试</b>：本模块原有 31 个用例<b>没有任何一个覆盖
 * {@code YangDataJsonWriter}</b>（它们走的是 {@code YangDataDocumentJsonWriter}，
 * 后者不调用本类）。也就是说改这里之前，模块全绿与本次改动无关，属"假绿"。
 * 本测试把 {@code write()} 的输出形状钉死，使这次"补完一致性"的改动可回归。</p>
 *
 * <p><b>诚实边界</b>：这次改动的收益（复用 mapper，省去约 1 微秒/次的构造）在<b>输出上不可见</b>
 * ——两种写法产出的 JSON 逐字相同。因此本测试无法"证明性能变好了"，它证明的是
 * <b>行为没变</b>（这正是该改动可以安全提交的依据）；收益由基准测试
 * （{@code repro/WriterEndToEnd.java}）度量，不由单元测试度量。</p>
 */
public class YangDataJsonWriterTest {

    private static final String YANG_RESOURCE = "complex/complex.yang";
    private static final String JSON_RESOURCE = "complex/valid1.json";
    private static final String MODULE_NAME = "insa-test";

    private YangSchemaContext schemaContext() throws Exception {
        InputStream yang = this.getClass().getClassLoader().getResourceAsStream(YANG_RESOURCE);
        assertNotNull(yang, "缺少测试资源：" + YANG_RESOURCE);
        YangSchemaContext schemaContext = YangYinParser.parse(yang, MODULE_NAME, null);
        ValidatorResult result = schemaContext.validate();
        assertTrue(result.isOk(), "测试用 yang 模块必须合法：" + result);
        return schemaContext;
    }

    private YangDataDocument document() throws Exception {
        InputStream json = this.getClass().getClassLoader().getResourceAsStream(JSON_RESOURCE);
        assertNotNull(json, "缺少测试资源：" + JSON_RESOURCE);
        JsonNode jsonNode = new ObjectMapper().readTree(json);
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument document = new YangDataDocumentJsonParser(schemaContext()).parse(jsonNode, builder);
        assertNotNull(document, "解析结果不应为 null");
        assertTrue(builder.build().isOk(), "解析不应产生错误：" + builder.build().getRecords());
        return document;
    }

    /** 按本地名取直接子节点（避免为测试铺 namespace 管道）。 */
    private YangData<?> childNamed(YangDataContainer container, String localName) {
        List<YangData<?>> matched = childrenNamed(container, localName);
        return matched.isEmpty() ? null : matched.get(0);
    }

    /**
     * 按本地名取<b>全部</b>直接子节点。
     *
     * <p>list 的每个条目在数据树里是父节点下的一个<b>同名子节点</b>（不是一个聚合节点），
     * 所以"取 nodes"会拿到多个对象——这点与本测试的断言直接相关。</p>
     */
    private List<YangData<?>> childrenNamed(YangDataContainer container, String localName) {
        List<YangData<?>> matched = new java.util.ArrayList<>();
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

    /**
     * 用<b>改动前的写法</b>独立造一份输出：一次性 mapper + {@code enable(INDENT_OUTPUT)}
     * + {@code createObjectNode()}。作为对照基线，不调用被测代码。
     */
    private ObjectNode oldStyleOutput(YangData<?> yangData) {
        JsonNode root = YangDataJsonCodec.getInstance(yangData.getSchemaNode()).serialize(yangData);
        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        SchemaNode schemaNode = yangData.getSchemaNode();
        ObjectNode objectNode = mapper.createObjectNode();
        if (schemaNode instanceof MultiInstancesDataNode) {
            ArrayNode arrayNode = new ArrayNode(JsonNodeFactory.instance);
            arrayNode.add(root);
            objectNode.put(schemaNode.getJsonIdentifier(), arrayNode);
        } else {
            objectNode.put(schemaNode.getJsonIdentifier(), root);
        }
        return objectNode;
    }

    /**
     * 单实例（container）分支：返回对象，字段名 = schema 的 JSON 标识。
     *
     * <p>附带确认输出<b>不是 pretty-print 的</b>：{@code write()} 只建节点、不做序列化，
     * {@code toString()} 里不应出现换行。</p>
     *
     * <p><b>这条断言的判别力边界（实测结论，勿误读）</b>：它<b>不能</b>用来发现
     * "有人在共享 mapper 上 enable 了 {@code INDENT_OUTPUT}"。变异实测证明：
     * 在 {@code JsonCodecUtil.newObjectNode()} 里加上 {@code MAPPER.enable(INDENT_OUTPUT)}
     * 后，本测试<b>依然全绿</b>——这是<b>等价变异</b>，不是漏测。
     * 原因是 {@code ObjectNode.toString()} 直接遍历节点、<b>不经过</b> {@code ObjectMapper}
     * 的序列化管线，因此不受任何 mapper feature 影响（{@code IndentEquivProbe} 实测：
     * 两个 mapper 的 {@code toString()} 逐字相同，而 {@code writeValueAsString()} 不同）。
     * 真正会被 {@code INDENT_OUTPUT} 影响的是"经 mapper 序列化成字符串"的调用方。</p>
     *
     * <p>至于配置污染本身：{@code JsonCodecUtil.MAPPER} 是 {@code private}，
     * 对外只暴露 {@code newObjectNode()} / {@code newArrayNode()} 两个建空节点的工厂，
     * <b>没有任何取到 mapper 的入口</b>，外部代码无从对它 {@code enable()}。</p>
     */
    @Test
    public void writesContainerAsObjectWithCompactOutput() throws Exception {
        YangData<?> network = childNamed(document(), "network");
        assertNotNull(network, "前提不成立：数据树里应有 network");
        assertFalse(network.getSchemaNode() instanceof MultiInstancesDataNode,
                "前提不成立：network 应是 container（非多实例）");

        JsonNode output = new YangDataJsonWriter().write(null, network);

        String fieldName = network.getSchemaNode().getJsonIdentifier();
        assertTrue(output.isObject(), "container 的输出应是 JSON 对象：" + output);
        assertFalse(output.get(fieldName).isMissingNode(),
                "输出缺少以 JSON 标识命名的字段 " + fieldName + "：" + output);
        assertTrue(output.get(fieldName).isObject(),
                "container 的值应是对象（而不是数组）：" + output);
        assertFalse(output.toString().contains("\n"),
                "write() 只建节点不序列化，输出不应被 pretty-print：" + output);
    }

    /**
     * 多实例（list）分支：返回数组，数组元素是条目对象。
     *
     * <p>这条锁定 {@code MultiInstancesDataNode} 分支没被改坏——两个分支的产物类型不同
     * （对象 vs 数组），是最容易被"顺手重构"搞反的地方。</p>
     *
     * <p><b>为什么断言数组长度是 1</b>：list 的每个条目在数据树里是父节点下的一个同名子节点，
     * 而 {@code write()} 的入参是<b>单个</b> {@code YangData}。所以传一个条目进去，
     * 得到的数组必然只有它自己——"多条目"是父节点上同名子节点<b>重复出现</b>形成的，
     * 由 {@code JsonCodecUtil.serializeChildren} 负责归并成同一个数组字段。
     * 用长度 1 断言的目的是确认"包装成数组"这件事发生了（而非误走 container 的对象分支），
     * 不是断言数据里有几个条目。</p>
     */
    @Test
    public void writesListAsArrayOfEntries() throws Exception {
        YangData<?> network = childNamed(document(), "network");
        assertNotNull(network, "前提不成立：数据树里应有 network");
        List<YangData<?>> nodesEntries = childrenNamed((YangDataContainer) network, "nodes");
        assertFalse(nodesEntries.isEmpty(), "前提不成立：network 下应有 nodes 条目");
        YangData<?> nodes = nodesEntries.get(0);
        assertTrue(nodes.getSchemaNode() instanceof YangList,
                "前提不成立：nodes 应是 list，实际 " + nodes.getSchemaNode().getClass());
        assertTrue(nodes.getSchemaNode() instanceof MultiInstancesDataNode,
                "前提不成立：YangList 应实现 MultiInstancesDataNode");

        JsonNode output = new YangDataJsonWriter().write(null, nodes);

        String fieldName = nodes.getSchemaNode().getJsonIdentifier();
        assertTrue(output.isObject(), "输出应是 JSON 对象：" + output);
        JsonNode value = output.get(fieldName);
        assertNotNull(value, "输出缺少字段 " + fieldName + "：" + output);
        assertTrue(value.isArray(), "list 的值应是数组（而不是对象）：" + output);
        assertEquals(1, value.size(),
                "write() 只包装传入的那一个条目，数组长度应为 1：" + output);
        assertTrue(value.get(0).isObject(), "数组元素应是条目对象：" + output);
        assertFalse(value.get(0).get("id").isMissingNode(),
                "条目应带 key 字段 id：" + output);
    }

    /**
     * <b>等价性</b>：改动后的输出必须与"改动前写法"造出的输出逐字相同。
     *
     * <p>这是本次改动可以安全提交的核心依据，且它顺带把一处附带发现钉死：
     * 原先那句 {@code mapper.enable(INDENT_OUTPUT)} 是<b>死代码</b>——
     * {@code write()} 全程只用 {@code createObjectNode()}，返回的是 {@code JsonNode}，
     * 根本不经过序列化，所以该开关对返回值没有任何影响。若它其实有影响，
     * 这里"旧写法（带 INDENT）vs 新写法（不带）"的逐字比对就会失败。</p>
     */
    @Test
    public void outputIsIdenticalToThePreRefactorConstruction() throws Exception {
        YangDataDocument document = document();

        YangData<?> network = childNamed(document, "network");
        assertNotNull(network, "前提不成立：数据树里应有 network");
        YangData<?> nodes = childNamed((YangDataContainer) network, "nodes");
        assertNotNull(nodes, "前提不成立：network 下应有 nodes 条目");

        YangDataJsonWriter writer = new YangDataJsonWriter();

        String actualContainer = writer.write(null, network).toString();
        String expectedContainer = oldStyleOutput(network).toString();
        assertEquals(expectedContainer, actualContainer,
                "container 分支的输出与改动前写法不一致");

        String actualList = writer.write(null, nodes).toString();
        String expectedList = oldStyleOutput(nodes).toString();
        assertEquals(expectedList, actualList,
                "list 分支的输出与改动前写法不一致");
    }
}
