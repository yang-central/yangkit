package org.yangcentral.yangkit.data.codec.xml.test;

import org.dom4j.DocumentHelper;
import org.dom4j.Element;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.xml.YangDataDocumentXmlCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class ReadOnlyXmlTest {
    @Test
    void referencesAndValuesStayWithTheirParent() throws Exception {
        String yang = "module sites {yang-version 1.1; namespace 'urn:sites'; prefix s;"
                + "grouping g {leaf id {type string;} leaf ref {type leafref {path '../id';}}}"
                + "container a {uses g;} container b {uses g;}}";
        YangSchemaContext schema = YangYinParser.compileReadOnly(Collections.singletonMap("sites.yang", yang));
        YangDataDocumentXmlCodec codec = new YangDataDocumentXmlCodec(schema);
        String xml = "<data xmlns='urn:ietf:params:xml:ns:netconf:base:1.0'>"
                + "<a xmlns='urn:sites'><id>one</id><ref>one</ref></a>"
                + "<b xmlns='urn:sites'><id>two</id><ref>two</ref></b></data>";
        ValidatorResultBuilder diagnostics = new ValidatorResultBuilder();
        YangDataDocument doc = codec.deserialize(DocumentHelper.parseText(xml), diagnostics);
        assertTrue(diagnostics.build().isOk(), diagnostics.build().toString());
        assertTrue(doc.validate().isOk());
        Element output = codec.serialize(doc);
        assertEquals("one", output.element("a").elementText("ref"));
        assertEquals("two", output.element("b").elementText("ref"));
        String bad = xml.replace("<ref>two", "<ref>one");
        YangDataDocument invalid = codec.deserialize(DocumentHelper.parseText(bad), new ValidatorResultBuilder());
        assertFalse(invalid.validate().isOk());
        assertTrue(doc.validate().isOk());
    }
}
