package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yangcentral.yangkit.base.YangBuiltinKeyword;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.restriction.YangString;
import org.yangcentral.yangkit.model.api.restriction.Enumeration;
import org.yangcentral.yangkit.model.api.stmt.type.YangEnum;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.model.api.schema.SchemaCompilationException.Reason.*;

class ReadOnlySchemaTest {
    private static final String HEADER = "module sites { yang-version 1.1; namespace 'urn:sites'; prefix s;\n";
    private static final String ADAPTER = "grouping adapter { container request {"
            + " leaf url { type string; description 'Request URL'; }"
            + " leaf enabled { type boolean; default true; } } }\n";
    private static final String BODY = ADAPTER
            + "container a { uses adapter; } container b { config false; uses adapter; }";
    private static final String SOURCE = "sites.yang";

    static YangSchemaContext compile(String body) throws Exception {
        return YangYinParser.compileReadOnly(new ByteArrayInputStream(
                (HEADER + body + "}").getBytes(StandardCharsets.UTF_8)), SOURCE);
    }

    static List<String> snapshot(SchemaNodeContainer parent) {
        List<String> lines = new ArrayList<>();
        for (DataNode node : parent.getDataNodeChildren()) {
            StringBuilder line = new StringBuilder().append(node.getSchemaPath()).append(" ")
                    .append(node.getJsonIdentifier()).append(" config=").append(node.isConfig())
                    .append(" mandatory=").append(node.isMandatory()).append(" default=").append(node.hasDefault());
            line.append(" module=").append(node.getContext().getCurModule().getArgStr());
            if (node instanceof YangList) {
                YangList list = (YangList) node;
                if (list.getKey() != null) {
                    for (Leaf key : list.getKey().getkeyNodes()) line.append(" key=").append(key.getSchemaPath());
                }
                for (Unique unique : list.getUniques()) {
                    for (Leaf key : unique.getUniqueNodes()) line.append(" unique=").append(key.getSchemaPath());
                }
            }
            if (node instanceof Leaf) {
                Leaf leaf = (Leaf) node;
                line.append(" key=").append(leaf.isKey()).append(" type=").append(leaf.getType().getArgStr());
                if (leaf.getType().getRestriction() instanceof Enumeration) {
                    Enumeration values = (Enumeration) leaf.getType().getRestriction();
                    for (YangEnum member : values.getEffectiveEnums()) {
                        line.append(" enum=").append(member.getArgStr()).append("=").append(values.getEnumActualValue(member.getArgStr()));
                    }
                }
                if (leaf.getDefault() != null) line.append(" value=").append(leaf.getDefault().getValue());
                if (leaf.getDescription() != null) line.append(" description=").append(leaf.getDescription().getArgStr());
            }
            for (YangStatement statement : node.getEffectiveSubStatements()) {
                line.append(" ").append(statement.getYangKeyword().getLocalName())
                        .append("=").append(statement.getArgStr());
            }
            appendExtensions(line, node);
            lines.add(line.toString());
            if (node instanceof SchemaNodeContainer) lines.addAll(snapshot((SchemaNodeContainer) node));
        }
        return lines;
    }

    private static void appendExtensions(StringBuilder line, YangStatement statement) {
        for (YangUnknown extension : statement.getUnknowns()) {
            line.append(" {").append(extension.getYangKeyword().getNamespace()).append("}")
                    .append(extension.getKeyword()).append("=").append(extension.getArgStr());
            appendExtensions(line, extension);
        }
    }

    private static Leaf url(YangSchemaContext schema, String site) {
        Container parent = (Container) schema.getDataNodeChild(new QName("urn:sites", site));
        Container request = (Container) parent.getDataNodeChild(new QName("urn:sites", "request"));
        return (Leaf) request.getDataNodeChild(new QName("urn:sites", "url"));
    }

    @Test
    void typedViewsShareDeclarationsButKeepOccurrenceIdentity() throws Exception {
        YangSchemaContext legacy = GroupingFixture.parse("sites", HEADER + BODY + "}", null);
        assertTrue(legacy.validate().isOk());
        YangSchemaContext compiled = compile(BODY);
        assertEquals(snapshot(legacy), snapshot(compiled));
        assertEquals(8, snapshot(compiled).size());
        Leaf a = url(compiled, "a");
        Leaf b = url(compiled, "b");
        assertNotSame(a, b);
        assertSame(a, compiled.getSchemaNode(a.getSchemaPath()).get());
        assertSame(b, b.getSchemaPath().getSchemaNode(compiled));
        assertSame(a.clonedBy(), b.clonedBy());
        assertNotNull(a.clonedBy());
        assertSame(a, a.getType().getParentStatement());
        assertSame(b, b.getDescription().getParentStatement());
        assertSame(a, a.getContext().getSelf());
        assertSame(compiled, a.getContext().getSchemaContext());
        assertTrue(a.isConfig());
        assertFalse(b.isConfig());
        YangStatement implicitMandatory = a.getEffectiveSubStatements().get(0);
        assertSame(a, implicitMandatory.getParentStatement());
        assertSame(a.getElementPosition(), implicitMandatory.getElementPosition());
        assertNull(implicitMandatory.clonedBy());
        assertTrue(a.getType().getRestriction() instanceof YangString);
        Container req = (Container) a.getParentSchemaNode();
        Uses use = (Uses) req.getParentSchemaNode();
        assertSame(req, use.getSchemaNodeChildren().get(0));
        assertSame(req, use.getEffectiveSchemaNodeChildren().get(0));
        assertSame(req, use.getTreeNodeChild(req.getIdentifier()));
        assertSame(req, a.getClosestAncestorNode());
        assertSame(compiled.getDataNodeChildren().get(0), req.getClosestAncestorNode());
        Grouping group = use.getRefGrouping();
        assertSame(group.getDataDefChildren().get(0), req.clonedBy());
        assertSame(group, a.getContext().getGrouping("adapter"));
        assertEquals(2, group.getReferencedBy().size());
        assertSame(use, group.getReferencedBy().get(0));
        assertSame(compiled.getModules().get(0), compiled.getParseResult().get(SOURCE).get(0));
        assertSame(compiled.getModules().get(0), a.getContext().getCurModule());
        assertFalse(a instanceof org.yangcentral.yangkit.model.impl.stmt.YangStatementImpl);
        // Legacy still supports mutation.
        url(legacy, "a").setKey(true);
        assertTrue(url(legacy, "a").isKey());
    }

    @Test
    void noMutableAliasThroughMetadataCollectionsOrPaths() throws Exception {
        YangSchemaContext schema = compile(BODY);
        Leaf a = url(schema, "a");
        List<String> original = snapshot(schema);
        Module module = schema.getModules().get(0);
        assertThrows(UnsupportedOperationException.class, () -> a.setKey(true));
        assertThrows(UnsupportedOperationException.class, () -> a.getType().setArgStr("boolean"));
        assertThrows(UnsupportedOperationException.class, () -> a.getContext().setSelf(null));
        assertThrows(UnsupportedOperationException.class, () -> a.getContext().getCurModule().setOriginalString("x"));
        assertThrows(UnsupportedOperationException.class, () -> a.getDescription().clear());
        assertThrows(UnsupportedOperationException.class, () -> a.getSubElements().clear());
        assertThrows(UnsupportedOperationException.class, () -> a.getEffectiveSubStatements().clear());
        assertThrows(UnsupportedOperationException.class, () -> module.getGrouping("adapter").getReferencedBy().clear());
        assertThrows(UnsupportedOperationException.class, () -> schema.getParseResult().get(SOURCE).clear());
        assertThrows(UnsupportedOperationException.class, () -> schema.getModules().remove(0));
        assertThrows(UnsupportedOperationException.class, schema::clearValidateResult);
        assertThrows(UnsupportedOperationException.class, () -> ((YangString) a.getType().getRestriction()).setLength(null));
        QName keyword = YangBuiltinKeyword.LEAF.getQName();
        a.getContext().getYangSpecification().removeStatementDef(keyword);
        assertNotNull(a.getContext().getYangSpecification().getStatementDef(keyword));
        a.getSchemaPath().addStep(new QName("urn:sites", "unexpected"));
        assertThrows(UnsupportedOperationException.class, () -> a.getSchemaPath().getLast().setPrefix("changed"));
        assertThrows(UnsupportedOperationException.class, () -> a.getIdentifier().setPrefix("changed"));
        assertEquals(original, snapshot(schema));
    }

    @Test
    void originalUsesNeverBuildClonedChildren() throws Exception {
        DeclarationContext input = new DeclarationContext();
        YangYinParser.parse(new ByteArrayInputStream((HEADER + BODY + "}").getBytes(StandardCharsets.UTF_8)),
                SOURCE, input);
        YangSchemaContext compiled = input.compile();
        for (DataNode site : input.getDataNodeChildren()) {
            Uses declaration = (Uses) ((Container) site).getSchemaNodeChildren().get(0);
            assertNotNull(declaration.getRefGrouping());
            assertTrue(declaration.getSchemaNodeChildren().isEmpty());
        }
        assertEquals(2, input.getDataNodeChildren().size());
        // Discarding the compiler's statements must leave the published schema usable.
        input.getModules().get(0).clear();
        assertEquals("Request URL", url(compiled, "a").getDescription().getArgStr());
    }

    @Test
    void mandatoryAndPresenceApplyToTheCorrectAncestor() throws Exception {
        String body = "grouping fields {leaf id {type string; mandatory true; units text;}}"
                + "container a {uses s:fields;} container b {presence optional; uses fields;}";
        YangSchemaContext legacy = GroupingFixture.parse("sites", HEADER + body + "}", null);
        assertTrue(legacy.validate().isOk());
        YangSchemaContext compiled = compile(body);
        assertEquals(snapshot(legacy), snapshot(compiled));
        Container a = (Container) compiled.getDataNodeChildren().get(0);
        Container b = (Container) compiled.getDataNodeChildren().get(1);
        assertTrue(a.isMandatory());
        assertFalse(b.isMandatory());
        assertSame(a.getDataNodeChildren().get(0), compiled.getMandatoryDescendant());
        assertSame(b.getDataNodeChildren().get(0), b.getMandatoryDescendant());
    }

    @Test
    void rejectsUnsupportedInputFiles(@TempDir Path directory) throws Exception {
        Path yin = Files.createFile(directory.resolve("unsupported.yin"));
        assertEquals(UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                () -> YangYinParser.compileReadOnly(yin.toFile())).getReason());
        Files.createFile(directory.resolve(SOURCE));
        assertEquals(UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                () -> YangYinParser.compileReadOnly(directory.toFile())).getReason());
    }

    @Test
    void unsupportedInputsAreDistinctFromInvalidModels() {
        for (String body : new String[]{"leaf-list entries {type string;}",
                ADAPTER + "container a {uses adapter {refine request/url {mandatory true;}}}",
                "leaf x {type string; when 'true()';}", "leaf id { type int32; }",
                "leaf id {type string {length '1..5';}}", "container c {must 'true()';}"}) {
            assertEquals(UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                    () -> compile(body)).getReason(), body);
        }
        for (String body : new String[]{"leaf bad;", "container c {uses missing;}",
                "leaf bad {type string; config bad;}", "leaf bad {type string; mandatory true; default x;}",
                "grouping g {leaf bad {type boolean;default garbage;}} container c {uses g;}",
                ADAPTER + "container a {uses adapter;leaf request {type string;}}",
                "grouping g {leaf wrong {type string;config true;}} container a {config false; uses g;}"}) {
            assertEquals(INVALID_MODEL, assertThrows(SchemaCompilationException.class,
                    () -> compile(body)).getReason(), body);
        }
    }

    @Test
    void independentVersionsAndConcurrentReaders(@TempDir Path directory) throws Exception {
        Path file = directory.resolve(SOURCE);
        Files.write(file, (HEADER + BODY + "}").getBytes(StandardCharsets.UTF_8));
        YangSchemaContext first = YangYinParser.compileReadOnly(file.toFile());
        YangSchemaContext second = compile(BODY.replace("Request URL", "Replacement"));
        assertNotSame(url(first, "a").clonedBy(), url(second, "a").clonedBy());
        assertEquals("Request URL", url(first, "a").getDescription().getArgStr());
        assertEquals("Replacement", url(second, "a").getDescription().getArgStr());
        List<String> expected = snapshot(first);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<String>>> reads = new ArrayList<>();
            for (int i = 0; i < 40; i++) reads.add(pool.submit(() -> snapshot(first)));
            for (Future<List<String>> read : reads) assertEquals(expected, read.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void warningsUsePublishedElementsAndSurviveClearingReturnedResult() throws Exception {
        YangSchemaContext schema = compile(ADAPTER);
        assertSame(schema.getModules().get(0).getGrouping("adapter"),
                schema.validate().getRecords().get(0).getBadElement());
        schema.validate().clear();
        assertEquals(1, schema.validate().getRecords().size());
    }
}
