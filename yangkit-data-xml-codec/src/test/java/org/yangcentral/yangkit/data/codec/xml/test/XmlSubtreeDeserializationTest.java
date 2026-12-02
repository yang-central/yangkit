package org.yangcentral.yangkit.data.codec.xml.test;

import org.dom4j.DocumentHelper;
import org.dom4j.Element;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecord;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.LeafData;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.codec.xml.YangDataDocumentXmlCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.net.URL;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code YangDataDocumentXmlCodec#deserializeSubtree}: parsing an XML fragment with a non top-level
 * node as the anchor.
 *
 * <p>Locks the two properties that make the API different from a hand-written
 * {@code buildChildrenData} copy: the anchor node is mounted <b>before</b> its children are parsed
 * (so the recursion actually happens and the whole subtree shows up), and every child is added with
 * {@code addDataChild} (so a duplicate container is recorded instead of silently merged).</p>
 */
public class XmlSubtreeDeserializationTest {
    private static final String NS = "urn:test:subtree";
    private static YangSchemaContext schemaContext;
    private static SchemaNode cardSchema;

    @BeforeAll
    static void setUp() throws Exception {
        URL yangUrl = XmlSubtreeDeserializationTest.class.getClassLoader().getResource("yang/test-subtree.yang");
        assertNotNull(yangUrl);
        schemaContext = YangYinParser.parse(yangUrl.getFile());
        assertTrue(schemaContext.validate().isOk());

        org.yangcentral.yangkit.model.api.stmt.Module module = schemaContext.getModules().stream()
                .filter(m -> "test-subtree".equals(m.getArgStr())).findFirst().orElseThrow(AssertionError::new);
        SchemaNode rootSchema = module.getTreeNodeChild(new QName(NS, "root"));
        assertNotNull(rootSchema);
        cardSchema = ((SchemaNodeContainer) rootSchema).getTreeNodeChild(new QName(NS, "card"));
        assertNotNull(cardSchema);
    }

    private static Element fragment(String content) throws Exception {
        return DocumentHelper.parseText("<card xmlns=\"" + NS + "\">" + content + "</card>").getRootElement();
    }

    private static YangDataContainer container(YangDataContainer parent, String name) {
        for (YangData<?> child : parent.getDataChildren()) {
            if (name.equals(child.getQName().getLocalName())) {
                return (YangDataContainer) child;
            }
        }
        throw new AssertionError("child '" + name + "' not found");
    }

    @Test
    public void anchorsAtNonTopLevelNodeAndBuildsTheWholeSubtree() throws Exception {
        Element element = fragment("<id>c1</id>"
                + "<nested><value>v1</value></nested>"
                + "<entry><name>a</name><count>1</count></entry>"
                + "<entry><name>b</name><count>2</count></entry>");
        ValidatorResultBuilder builder = new ValidatorResultBuilder();

        YangData<?> subtree = new YangDataDocumentXmlCodec(schemaContext)
                .deserializeSubtree(cardSchema, element, builder);

        assertNotNull(subtree);
        assertSame(cardSchema, subtree.getSchemaNode(), "the anchor node itself must be the subtree root");
        ValidatorResult result = builder.build();
        assertTrue(result.isOk(), "well-formed fragment must not produce errors: " + result);

        YangDataContainer card = (YangDataContainer) subtree;
        assertEquals("c1", ((LeafData<?>) card.getDataChildren("id", NS).get(0)).getStringValue());
        // Two levels down: only reachable when the anchor was mounted before descending.
        YangDataContainer nested = container(card, "nested");
        assertEquals("v1", ((LeafData<?>) nested.getDataChildren("value", NS).get(0)).getStringValue());
        // list entries keep their keys and both instances survive.
        List<YangData<?>> entries = card.getDataChildren("entry", NS);
        assertEquals(2, entries.size());
        assertEquals("a", ((LeafData<?>) ((YangDataContainer) entries.get(0))
                .getDataChildren("name", NS).get(0)).getStringValue());
        assertEquals("b", ((LeafData<?>) ((YangDataContainer) entries.get(1))
                .getDataChildren("name", NS).get(0)).getStringValue());
    }

    @Test
    public void duplicateContainerIsRecordedInsteadOfSilentlyMerged() throws Exception {
        Element element = fragment("<nested><value>a</value></nested><nested><value>b</value></nested>");
        ValidatorResultBuilder builder = new ValidatorResultBuilder();

        YangData<?> subtree = new YangDataDocumentXmlCodec(schemaContext)
                .deserializeSubtree(cardSchema, element, builder);

        assertNotNull(subtree);
        ValidatorResult result = builder.build();
        assertFalse(result.isOk(), "a duplicate container must not be silently merged: " + result);
        assertTrue(hasRecord(result, ErrorTag.DATA_EXISTS),
                "expected DATA_EXISTS record, got: " + result);
        // Only the first instance is kept.
        assertEquals(1, ((YangDataContainer) subtree).getDataChildren("nested", NS).size());
    }

    @Test
    public void leafAnchorReturnsTheLeafWithoutTryingToRecurse() throws Exception {
        SchemaNode idSchema = ((SchemaNodeContainer) cardSchema).getTreeNodeChild(new QName(NS, "id"));
        assertNotNull(idSchema);
        Element element = DocumentHelper.parseText("<id xmlns=\"" + NS + "\">leaf</id>").getRootElement();

        YangData<?> subtree = new YangDataDocumentXmlCodec(schemaContext)
                .deserializeSubtree(idSchema, element, new ValidatorResultBuilder());

        assertNotNull(subtree);
        assertSame(idSchema, subtree.getSchemaNode());
        assertEquals("leaf", ((LeafData<?>) subtree).getStringValue());
    }

    @Test
    public void nullAnchorOrFragmentReturnsNull() {
        YangDataDocumentXmlCodec codec = new YangDataDocumentXmlCodec(schemaContext);
        assertNull(codec.deserializeSubtree(null, null, new ValidatorResultBuilder()));
        assertNull(codec.deserializeSubtree(cardSchema, null, new ValidatorResultBuilder()));
    }

    private static boolean hasRecord(ValidatorResult result, ErrorTag tag) {
        if (result.getRecords() == null) {
            return false;
        }
        for (ValidatorRecord<?, ?> record : result.getRecords()) {
            if (record.getErrorTag() == tag) {
                return true;
            }
        }
        return false;
    }
}
