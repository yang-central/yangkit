package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.RpcDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * rpc 文档级注解（RFC 7952 §5.2.2）的读写对称性测试。
 *
 * <p>回归背景：{@code RpcDocumentJsonCodec} 一度处于"半修复"状态——序列化侧不写文档级注解，
 * 理由是 deserialize 侧要求根对象"有且仅有一个成员"，而注解也占一个成员，写出来会
 * "自己生成的数据自己读不回"。后来把 deserialize 的计数改成<b>跳过 {@code @} 开头的成员</b>，
 * 这个理由就不再成立，注解得以正常输出。</p>
 *
 * <p>本测试锁定两件事：</p>
 * <ul>
 *   <li>带 {@code "@"} 的 rpc 文档能被解析，且 {@code "@"} 不被误判成第二个根节点；</li>
 *   <li>序列化输出保留该注解，且产物能再次被解析（自回读）。</li>
 * </ul>
 *
 * <p>同时保留"无注解的 rpc 文档照常工作"的断言，防止放宽计数时把原有的单根节点约束改坏。</p>
 */
public class RpcDocumentAnnotationTest {

    private static final String YANG_DIR = "rpc/yang";
    private static final String WITH_ANNOTATION = "rpc/example_annotation.json";
    private static final String WITHOUT_ANNOTATION = "rpc/example1.json";

    private YangSchemaContext schemaContext() throws Exception {
        URL yangUrl = this.getClass().getClassLoader().getResource(YANG_DIR);
        assertNotNull(yangUrl, "缺少测试资源目录：" + YANG_DIR);
        YangSchemaContext schemaContext = YangYinParser.parse(yangUrl.getFile());
        ValidatorResult result = schemaContext.validate();
        assertTrue(result.isOk(), "测试用 yang 模块必须合法：" + result);
        return schemaContext;
    }

    private JsonNode readJson(String resource) throws IOException {
        InputStream in = this.getClass().getClassLoader().getResourceAsStream(resource);
        assertNotNull(in, "缺少测试资源：" + resource);
        return new ObjectMapper().readTree(in);
    }

    private YangDataDocument parse(RpcDocumentJsonCodec codec, JsonNode json) {
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument document = codec.deserialize(json, builder);
        assertNotNull(document, "解析结果不应为 null：" + builder.build().getRecords());
        assertTrue(builder.build().isOk(), "解析不应产生错误：" + builder.build().getRecords());
        return document;
    }

    /**
     * 根对象上的 {@code "@"} 不得被计入"仅允许一个根节点"的判定。
     *
     * <p>这条是修复的核心：若把 {@code "@"} 也计数，带注解的 rpc 文档会命中
     * {@code size > 1} 分支，报 BAD_ELEMENT 并返回 null。</p>
     */
    @Test
    public void rpcDocumentAnnotationIsDeserialized() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());
        YangDataDocument document = parse(codec, readJson(WITH_ANNOTATION));

        assertEquals(1, document.getAttributes().size(),
                "文档级注解未落到 document 上：" + document.getAttributes());
        assertEquals("comment", document.getAttributes().get(0).getName().getLocalName(),
                "注解本地名不对");
        assertEquals("rpc-document-level", document.getAttributes().get(0).getValue(),
                "注解值不对");
    }

    /** 文档级注解必须出现在序列化输出中。 */
    @Test
    public void rpcDocumentAnnotationIsSerialized() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());
        JsonNode output = codec.serialize(parse(codec, readJson(WITH_ANNOTATION)));

        JsonNode annotations = output.at("/@");
        assertFalse(annotations.isMissingNode(), "缺少文档级 \"@\" 注解成员：" + output);
        assertEquals("rpc-document-level", annotations.get("example-ops:comment").asText(),
                "注解值丢失或成员名不带模块名：" + output);
    }

    /**
     * 带注解的 rpc 文档必须自回读，且回读后注解仍在。
     *
     * <p>这正是当初"不写注解"要规避的场景——现在必须证明它成立。</p>
     */
    @Test
    public void rpcDocumentWithAnnotationRoundTrips() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());
        JsonNode output = codec.serialize(parse(codec, readJson(WITH_ANNOTATION)));
        YangDataDocument reparsed = parse(codec, output);

        assertEquals(1, reparsed.getAttributes().size(), "回读后文档级注解丢失");
        assertEquals("rpc-document-level", reparsed.getAttributes().get(0).getValue(),
                "回读后注解值变了");
    }

    /**
     * 无注解的 rpc 文档行为不变（放宽计数不应影响原有语义）。
     */
    @Test
    public void rpcDocumentWithoutAnnotationStillWorks() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());
        YangDataDocument document = parse(codec, readJson(WITHOUT_ANNOTATION));

        assertTrue(document.getAttributes() == null || document.getAttributes().isEmpty(),
                "无注解文档不该凭空多出注解");
        JsonNode output = codec.serialize(document);
        assertTrue(output.at("/@").isMissingNode(),
                "无注解文档不该输出 \"@\" 成员：" + output);
        assertFalse(output.at("/example-ops:reboot").isMissingNode(),
                "rpc 操作节点丢失：" + output);
    }

    /** 解析并返回校验记录的条数，用于校验"畸形输入必须被记账"。 */
    @SuppressWarnings("rawtypes")
    private int recordCount(RpcDocumentJsonCodec codec, String json) throws Exception {
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        codec.deserialize(new ObjectMapper().readTree(json), builder);
        List records = builder.build().getRecords();
        return null == records ? 0 : records.size();
    }

    /**
     * 只有注解、没有任何 rpc 操作的文档必须被<b>记账</b>，不能静默返回 null。
     *
     * <p>回归背景：为了让带注解的 rpc 文档通过"有且仅有一个根节点"的判定，计数时
     * 跳过了 {@code "@"} 成员。这带来一个副作用——{@code {"@":{...}}} 这种"有注解但
     * 无操作"的输入会变成零成员，若此时直接返回 null，就<b>连一条校验记录都不产出</b>。
     * 而修复之前它至少会走 {@code invalid root node} 记账。
     *
     * <p>换句话说，那是"用一次静默换另一次静默"。这条测试把记账行为钉死。</p>
     */
    @Test
    public void annotationOnlyDocumentIsReportedNotSilentlyDropped() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());

        int records = recordCount(codec,
                "{\"@\":{\"example-ops:comment\":\"rpc-document-level\"}}");
        assertTrue(records > 0,
                "只有注解、没有 rpc 操作的文档必须产出校验记录，不能静默返回 null");
    }

    /**
     * 真正空文档保持原行为（静默返回 null，不记账）——上一条的放宽不能反过来把
     * 空文档也变成报错。
     */
    @Test
    public void trulyEmptyDocumentStaysSilent() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());

        assertEquals(0, recordCount(codec, "{}"),
                "空文档原本就是静默返回 null，不应新增报错");
    }

    /**
     * {@code "@"} 的判据必须是精确匹配，不能是"以 @ 开头就放过"。
     *
     * <p>rpc 文档根层的子节点是 rpc，而 {@code serializeChildren} 只对 leaf / anyxml
     * 输出 {@code "@<名称>"} 兄弟成员，所以根层不可能出现合法的 {@code "@foo"}。
     * 若用 startsWith 判定，{@code "@foo"} 这类畸形成员会被一并跳过，从而从
     * "因多根节点而报错"退化成"被静默忽略"。</p>
     */
    @Test
    public void malformedAnnotationLikeMemberIsNotSwallowed() throws Exception {
        RpcDocumentJsonCodec codec = new RpcDocumentJsonCodec(schemaContext());

        int records = recordCount(codec,
                "{\"@foo\":{\"example-ops:comment\":\"x\"},\"example-ops:reboot\":{}}");
        assertTrue(records > 0,
                "\"@foo\" 不是合法的文档级注解成员，不应被静默忽略");
    }
}
