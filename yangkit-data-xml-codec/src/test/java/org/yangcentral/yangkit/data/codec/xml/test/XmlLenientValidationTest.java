package org.yangcentral.yangkit.data.codec.xml.test;

import org.dom4j.Document;
import org.dom4j.DocumentHelper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecord;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.xml.YangDataDocumentXmlCodec;
import org.yangcentral.yangkit.model.api.LenientValidationOptions;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangLibraryParser;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * XML side of {@link LenientValidationOptions}.
 *
 * <p>Strict is the default: an element the schema does not know, and an element whose schema node is
 * inactive (if-feature / deviation), are reported as {@link Severity#ERROR}. In lenient mode the
 * unknown element is downgraded to {@link Severity#WARNING} (still observable, not blocking) and the
 * inactive element is accepted as partial device data, mirroring the JSON codec.</p>
 *
 * <p>The document must be built in every case: an unrecognized child is skipped, never a reason to
 * abort the whole parse.</p>
 */
public class XmlLenientValidationTest {
    private static final String UNKNOWN_NS = "urn:test:lenient-unknown";
    private static final String INACTIVE_NS = "urn:test:xml-lenient";

    private ValidatorResult lastResult;

    private YangSchemaContext plainSchemaContext() throws Exception {
        URL yangUrl = getClass().getClassLoader().getResource("yang/test-lenient-unknown.yang");
        assertNotNull(yangUrl);
        YangSchemaContext schemaContext = YangYinParser.parse(yangUrl.getFile());
        assertTrue(schemaContext.validate().isOk());
        return schemaContext;
    }

    /**
     * A node with {@code if-feature} is only reported inactive when the context carries a
     * {@code YangSchema} (built from a YANG Library) that enables no features — a plain
     * {@link YangYinParser} context treats every if-feature node as active.
     */
    private YangSchemaContext yangLibrarySchemaContext(LenientValidationOptions options) throws Exception {
        URL yangDirUrl = getClass().getClassLoader().getResource("lenient-xml/yang");
        assertNotNull(yangDirUrl);
        File yangDir = new File(yangDirUrl.getFile());
        String yangFile = new File(yangDir, "test-xml-lenient@2025-01-01.yang").getAbsolutePath();
        String libXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<yang-library xmlns=\"urn:ietf:params:xml:ns:yang:ietf-yang-library\">\n"
                + "  <content-id>lenient</content-id>\n"
                + "  <module-set>\n    <name>default</name>\n    <module>\n"
                + "      <name>test-xml-lenient</name>\n"
                + "      <revision>2025-01-01</revision>\n"
                + "      <namespace>urn:test:xml-lenient</namespace>\n"
                + "      <location>file://" + yangFile + "</location>\n"
                + "    </module>\n  </module-set>\n</yang-library>\n";
        Path libPath = Files.createTempFile("yanglib-xml-lenient", ".xml");
        Files.write(libPath, libXml.getBytes(StandardCharsets.UTF_8));
        YangSchemaContext schemaContext = YangLibraryParser.parse(libPath.toFile(), yangDir, options);
        assertTrue(schemaContext.validate().isOk(), "fixture schema must validate cleanly: "
                + schemaContext.validate());
        return schemaContext;
    }

    private YangDataDocument deserialize(YangSchemaContext schemaContext, String xml) throws Exception {
        Document document = DocumentHelper.parseText(xml);
        ValidatorResultBuilder builder = new ValidatorResultBuilder();
        YangDataDocument yangDataDocument = new YangDataDocumentXmlCodec(schemaContext)
                .deserialize(document, builder);
        this.lastResult = builder.build();
        return yangDataDocument;
    }

    private long countRecords(ErrorTag tag, Severity severity) {
        if (lastResult == null || lastResult.getRecords() == null) {
            return 0;
        }
        long count = 0;
        for (ValidatorRecord<?, ?> record : lastResult.getRecords()) {
            if (record.getErrorTag() == tag && record.getSeverity() == severity) {
                count++;
            }
        }
        return count;
    }

    private String childNames(YangDataContainer container) {
        StringBuilder names = new StringBuilder();
        List<YangData<?>> children = container.getDataChildren();
        if (children != null) {
            for (YangData<?> child : children) {
                if (names.length() > 0) {
                    names.append(',');
                }
                names.append(child.getQName().getLocalName());
            }
        }
        return names.toString();
    }

    private YangDataContainer container(YangDataDocument document, String localName) {
        List<YangData<?>> children = document.getDataChildren();
        assertNotNull(children);
        for (YangData<?> child : children) {
            if (localName.equals(child.getQName().getLocalName())) {
                return (YangDataContainer) child;
            }
        }
        throw new AssertionError("container '" + localName + "' not found");
    }

    // ------------------------------------------------------------------
    // unknown element
    // ------------------------------------------------------------------

    @Test
    public void strictUnknownElementIsRecordedAsErrorButDocumentStillBuilds() throws Exception {
        YangDataDocument document = deserialize(plainSchemaContext(),
                "<data><top xmlns=\"" + UNKNOWN_NS + "\"><name>a</name><bogus>x</bogus></top></data>");

        assertFalse(lastResult.isOk(), "strict mode must report the unknown element as an error");
        assertEquals(1, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.ERROR));
        assertEquals(0, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.WARNING));
        assertEquals("name", childNames(container(document, "top")));
    }

    @Test
    public void lenientUnknownElementIsRecordedAsWarning() throws Exception {
        YangSchemaContext schemaContext = plainSchemaContext();
        schemaContext.setValidationOptions(LenientValidationOptions.LENIENT);

        YangDataDocument document = deserialize(schemaContext,
                "<data><top xmlns=\"" + UNKNOWN_NS + "\"><name>a</name><bogus>x</bogus></top></data>");

        assertTrue(lastResult.isOk(), "lenient mode must not fail on an unknown element");
        assertEquals(1, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.WARNING));
        assertEquals(0, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.ERROR));
        assertEquals("name", childNames(container(document, "top")));
    }

    // ------------------------------------------------------------------
    // inactive element (if-feature disabled through YANG Library)
    // ------------------------------------------------------------------

    @Test
    public void strictInactiveElementIsRecordedAsError() throws Exception {
        YangDataDocument document = deserialize(
                yangLibrarySchemaContext(LenientValidationOptions.STRICT),
                "<data><root xmlns=\"" + INACTIVE_NS + "\"><name>a</name><value>v</value></root></data>");

        assertFalse(lastResult.isOk(), "strict mode must report the inactive element as an error");
        assertEquals(1, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.ERROR));
        assertEquals("name", childNames(container(document, "root")));
    }

    @Test
    public void lenientInactiveElementIsIgnored() throws Exception {
        YangDataDocument document = deserialize(
                yangLibrarySchemaContext(LenientValidationOptions.LENIENT),
                "<data><root xmlns=\"" + INACTIVE_NS + "\"><name>a</name><value>v</value></root></data>");

        assertTrue(lastResult.isOk(), "lenient mode must accept inactive nodes: " + lastResult);
        assertEquals(0, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.ERROR));
        assertEquals(0, countRecords(ErrorTag.UNKNOWN_ELEMENT, Severity.WARNING));
        assertEquals("name", childNames(container(document, "root")));
    }
}
