package org.yangcentral.yangkit.data.codec.xml.test;

import org.dom4j.DocumentHelper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.xml.YangDataDocumentXmlCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;
import org.yangcentral.yangkit.xpath.impl.function.EnumValueFunction;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class MandatoryWhenFailureTest {
    private static final String REQUIRED = "leaf required { type string; mandatory true; }";
    private static final String GUARDED = "leaf guarded { type string; mandatory true;"
            + " when 'enum-value(../../mode) = 7'; }";

    private YangDataDocument parse(String options, String content) throws Exception {
        String model = "module demo { yang-version 1.1; namespace 'urn:demo'; prefix d;"
                + " container root { presence 'enabled';"
                + "   leaf mode { type enumeration { enum off; enum on { value 7; } } }"
                + "   leaf pattern { type string; }"
                + "   container options { " + options + " } } }";
        YangSchemaContext context = YangYinParser.parse(new ByteArrayInputStream(model.getBytes(StandardCharsets.UTF_8)),
                "demo.yang", null);
        ValidatorResult schema = context.validate();
        assertTrue(schema.isOk(), schema::toString);
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        String xml = "<data><root xmlns='urn:demo'>" + content + "</root></data>";
        YangDataDocument doc = new YangDataDocumentXmlCodec(context)
                .deserialize(DocumentHelper.parseText(xml), errors);
        assertTrue(errors.build().isOk(), () -> errors.build().toString());
        return doc;
    }

    private void assertMissing(YangDataDocument doc) {
        YangDataContainer root = (YangDataContainer) doc.getDataChildren().get(0);
        int children = root.getChildren().size();
        ValidatorResult result = doc.validate();
        assertFalse(result.isOk());
        assertEquals(1, result.getRecords().size(), result::toString);
        assertEquals(ErrorTag.DATA_MISSING, result.getRecords().get(0).getErrorTag());
        assertEquals(children, root.getChildren().size());
    }

    @Test
    void failingXPathDoesNotHideMandatorySiblingInEitherOrder() throws Exception {
        // An invalid runtime pattern raises a JaxenException independently of enum-value().
        String failing = "leaf conditional { type string; mandatory true;"
                + " when \"re-match('x', string(../../pattern))\"; }";
        String content = "<pattern>[</pattern>";
        assertMissing(parse(failing + REQUIRED, content));
        assertMissing(parse(REQUIRED + failing, content));
    }

    @Test
    void absentEnumDoesNotHideMandatorySiblingInEitherOrder() throws Exception {
        assertMissing(parse(GUARDED + REQUIRED, ""));
        assertMissing(parse(REQUIRED + GUARDED, ""));
    }

    @Test
    void onlyTheMatchingEnumValueRequiresTheGuardedLeaf() throws Exception {
        assertTrue(parse(GUARDED, "").validate().isOk());
        assertTrue(parse(GUARDED, "<mode>off</mode>").validate().isOk());
        assertMissing(parse(GUARDED, "<mode>on</mode>"));
    }

    @Test
    void nonEnumerationNodesReturnNumericNaN() throws Exception {
        YangDataDocument doc = parse(GUARDED, "<pattern>text</pattern>");
        YangDataContainer root = (YangDataContainer) doc.getDataChildren().get(0);
        EnumValueFunction function = new EnumValueFunction();
        assertEquals(Double.NaN, function.call(null, Collections.singletonList(doc.getDataChildren())));
        assertEquals(Double.NaN, function.call(null, Collections.singletonList(root.getDataChildren())));
    }
}
