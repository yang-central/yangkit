package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.yangcentral.yangkit.base.YangComment;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Container;
import org.yangcentral.yangkit.model.api.stmt.DataNode;
import org.yangcentral.yangkit.model.api.stmt.Import;
import org.yangcentral.yangkit.model.api.stmt.Leaf;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;
import org.yangcentral.yangkit.model.impl.stmt.DefaultYangUnknown;
import org.yangcentral.yangkit.parser.YangParserException;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;
import org.yangcentral.yangkit.register.YangStatementParserPolicy;
import org.yangcentral.yangkit.register.YangStatementRegister;
import org.yangcentral.yangkit.register.YangUnknownRegister;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.test.parser.ReadOnlySchemaTest.snapshot;

class YangSourceRepositoryTest {
    private static final String MODEL = "// header\nmodule colors {yang-version 1.1; namespace 'urn:colors';prefix c;"
            + "revision 2026-01-01; /* comment */ typedef unused {type string;}"
            + "container palette {leaf name {type string;description '颜色';default red;}}}\n";

    private static YangSourceRepository repository() { return new YangSourceRepository(32, 8L << 20); }

    private static YangSchemaContext load(YangSourceRepository repo, String path, String text) throws Exception {
        return YangYinParser.compileReadOnly(Collections.singletonMap(path, text), repo);
    }

    private static Leaf name(YangSchemaContext context) {
        return (Leaf) ((Container) context.getDataNodeChildren().get(0)).getDataNodeChildren().get(0);
    }

    private static void checkSource(YangSchemaContext context, String path) {
        assertEquals(Collections.singleton(path), context.getParseResult().keySet());
        assertEquals(path, name(context).getElementPosition().getSource());
        assertEquals(path, name(context).getDescription().getElementPosition().getSource());
        assertEquals("颜色", name(context).getDescription().getArgStr());
        assertEquals(path, ((YangComment) context.getParseResult().get(path).get(0)).getElementPosition().getSource());
        Module module = context.getModules().get(0);
        assertEquals(path, module.getElementPosition().getSource());
        assertEquals(path, module.getSubElements().stream().filter(YangComment.class::isInstance)
                .findFirst().get().getElementPosition().getSource());
        assertEquals(1, context.validate().getRecords().size());
        assertTrue(context.validate().getRecords().get(0).getErrorPath().toString().contains(path));
        assertSame(context, name(context).getContext().getSchemaContext());
    }

    @Test
    void contentSharedAcrossAllInputsButPathsAndWarningsAreLocal(@TempDir Path dir) throws Exception {
        YangSourceRepository repo = repository();
        Path file = dir.resolve("colors.yang");
        Files.write(file, MODEL.getBytes(StandardCharsets.UTF_8));
        YangSchemaContext a = YangYinParser.compileReadOnly(file.toFile(), repo);
        YangSchemaContext b = load(repo, "other/colors.yang", new String(MODEL));
        YangSchemaContext c = YangYinParser.compileReadOnly(new ByteArrayInputStream(MODEL.getBytes(StandardCharsets.UTF_8)),
                "stream.yang", repo);
        assertEquals(1, repo.stats().grammarBuilds);
        assertEquals(2, repo.stats().grammarHits);
        assertEquals(1, repo.stats().loads);
        assertEquals(2, repo.stats().hits);
        assertSame(a.getModules().get(0).getOriginalString(), b.getModules().get(0).getOriginalString());
        assertNotSame(a.getModules().get(0), b.getModules().get(0));
        assertNotSame(name(a), name(b));
        checkSource(c, "stream.yang");
        checkSource(b, "other/colors.yang");
        checkSource(a, file.toAbsolutePath().toString());
        assertEquals(MODEL, load(repo, "crlf.yang", MODEL.replace("\n", "\r\n")).getModules().get(0).getOriginalString());
        assertEquals(2, repo.stats().loads);
        Files.write(file, MODEL.replace("default red", "default tan").getBytes(StandardCharsets.UTF_8));
        YangSchemaContext changed = YangYinParser.compileReadOnly(dir.toFile(), repo);
        assertEquals(3, repo.stats().loads);
        assertEquals("tan", name(changed).getDefault().getArgStr());
        assertEquals("red", name(a).getDefault().getArgStr());
    }

    @Test
    void unchangedImporterBindsToCurrentDependency() throws Exception {
        YangSourceRepository repo = repository();
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("sites.yang", "module sites {yang-version 1.1;namespace 'urn:sites';prefix s;"
                + "import colors {prefix c;} container c {uses c:g;}}");
        assertThrows(SchemaCompilationException.class, () -> YangYinParser.compileReadOnly(sources, repo));
        String base = "module colors {yang-version 1.1; namespace 'urn:colors';prefix c;revision 2026-01-01;"
                + "grouping g {leaf x {type string;default red;}}}";
        sources.put("colors.yang", base);
        YangSchemaContext first = YangYinParser.compileReadOnly(sources, repo);
        sources.put("colors.yang", base.replace("red", "tan"));
        YangSchemaContext second = YangYinParser.compileReadOnly(sources, repo);
        assertEquals("red", name(first).getDefault().getArgStr());
        assertEquals("tan", name(second).getDefault().getArgStr());
        assertNotSame(name(first).clonedBy(), name(second).clonedBy());
        assertEquals(3, repo.stats().loads);
        assertEquals(2, repo.stats().hits);
        assertEquals(3, repo.stats().grammarBuilds);
        assertEquals(0, repo.stats().grammarHits);
    }

    @Test
    void grammarReuseRequiresTheSameOrderedFilesAndRebindsReferences() throws Exception {
        String base = "module base {yang-version 1.1;namespace 'urn:base';prefix b;typedef t {type string;}}";
        String use = "module consumer {yang-version 1.1;namespace 'urn:c';prefix c;import base {prefix b;}"
                + "leaf value {type b:t;}}";
        YangSourceRepository repo = repository();
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one/base", base);
        files.put("one/use", use);
        YangSchemaContext first = YangYinParser.compileReadOnly(files, repo);
        files.clear();
        files.put("two/base", base);
        files.put("two/use", use);
        YangSchemaContext second = YangYinParser.compileReadOnly(files, repo);
        assertEquals(1, repo.stats().grammarHits);
        Import before = first.getLatestModule("consumer").get().getImports().get(0);
        Import after = second.getLatestModule("consumer").get().getImports().get(0);
        assertEquals(1, after.getReferencedBy().size());
        YangStatement type = after.getReferencedBy().get(0);
        assertNotSame(before.getReferencedBy().get(0), type);
        assertSame(second, type.getContext().getSchemaContext());
        assertEquals("two/use", type.getElementPosition().getSource());
        assertSame(second.getLatestModule("base").get(), after.getImport().get());

        files.remove("two/base");
        files.put("two/base", base);
        YangSchemaContext reversed = YangYinParser.compileReadOnly(files, repo);
        assertEquals("consumer", reversed.getModules().get(0).getArgStr());
        assertEquals(2, repo.stats().grammarBuilds);
        assertEquals(2, repo.stats().loads);
        assertEquals(2, repo.stats().plans);
        assertEquals(snapshot(YangYinParser.compileReadOnly(files)), snapshot(reversed));
        repo.clear();
        assertEquals(0, repo.stats().plans);
        assertEquals(0, repo.stats().planBytes);
        assertEquals(snapshot(second), snapshot(first));
    }

    @Test
    void grammarCapacityIsBoundedIndependentlyOfFileHits() throws Exception {
        YangSourceRepository repo = new YangSourceRepository(2, 1 << 20);
        String second = "module another {namespace 'urn:another'; prefix a; container other;}";
        load(repo, "first", MODEL);
        load(repo, "second", second);
        assertEquals(2, repo.stats().plans);
        Map<String, String> both = new LinkedHashMap<>();
        both.put("first", MODEL);
        both.put("second", second);
        YangYinParser.compileReadOnly(both, repo);
        assertEquals(2, repo.stats().plans);
        assertTrue(repo.stats().planBytes > 0);
        assertTrue(repo.stats().estimatedBytes <= (1 << 20));
        load(repo, "first", MODEL);
        assertEquals(2, repo.stats().loads);
        assertEquals(4, repo.stats().grammarBuilds);
        assertEquals(2, repo.stats().plans);
        load(repo, "third", MODEL.replace("red", "tan"));
        // Evicting second also drops the plan for the pair.
        assertEquals(2, repo.stats().plans);
        assertEquals(1, repo.stats().evictions);
        checkSource(load(repo, "first", MODEL), "first");
        assertEquals(1, repo.stats().grammarHits);
    }

    @Test
    void failedBindingsAreNeverPublishedAndRetainLocalDiagnostics() {
        YangSourceRepository repo = repository();
        String broken = MODEL.replace("container palette", "augment /c:missing {leaf z {type string;}} container palette");
        for (String path : Arrays.asList("first.yang", "second.yang")) {
            SchemaCompilationException error = assertThrows(SchemaCompilationException.class,
                    () -> load(repo, path, broken));
            assertTrue(error.getMessage().contains(path));
            assertEquals(0, repo.stats().plans);
            assertEquals(0, repo.stats().inFlight);
        }
        assertEquals(1, repo.stats().hits);
        assertEquals(2, repo.stats().grammarBuilds);
    }

    @Test
    void evictionClearAndBypassLeaveActiveContextsUsable() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new YangSourceRepository(-1, 1));
        YangSourceRepository repo = new YangSourceRepository(2, Long.MAX_VALUE);
        YangSchemaContext old = load(repo, "old", MODEL);
        long weight = repo.stats().estimatedBytes - repo.stats().planBytes;
        String other = MODEL.replace("red", "tan");
        load(repo, "other", other);
        load(repo, "old", MODEL); // refresh the oldest
        load(repo, "new", MODEL.replace("red", "sky"));
        load(repo, "old", MODEL);
        assertEquals(2, repo.stats().hits);
        assertEquals(1, repo.stats().evictions);
        assertEquals(2, repo.stats().plans);
        load(repo, "other", other);
        assertEquals(4, repo.stats().loads);
        assertEquals(4, repo.stats().grammarBuilds);
        assertEquals(2, repo.stats().entries);
        repo.clear();
        assertEquals(0, repo.stats().entries);
        assertEquals(0, repo.stats().estimatedBytes);
        load(repo, "old", MODEL);
        assertEquals(5, repo.stats().loads);
        checkSource(old, "old");

        YangSourceRepository limited = new YangSourceRepository(10, weight);
        load(limited, "one", MODEL);
        load(limited, "two", other);
        assertEquals(1, limited.stats().evictions);
        assertEquals(weight, limited.stats().estimatedBytes);
        assertEquals(0, limited.stats().plans);
        load(limited, "two", other);
        assertEquals(1, limited.stats().hits);
        assertEquals(3, limited.stats().grammarBuilds);
        for (YangSourceRepository bypass : Arrays.asList(new YangSourceRepository(0, weight),
                new YangSourceRepository(1, 0), new YangSourceRepository(1, weight - 1))) {
            for (int i = 0; i < 2; i++) checkSource(load(bypass, "one", MODEL), "one");
            assertEquals(2, bypass.stats().loads);
            assertEquals(0, bypass.stats().entries);
        }
    }

    @Test
    void failedFilesAreRetriedWithLocalDiagnostics() throws Exception {
        YangSourceRepository repo = repository();
        for (String path : Arrays.asList("first.yang", "second.yang")) {
            YangParserException syntax = assertThrows(YangParserException.class,
                    () -> load(repo, path, "module invalid { unknown-key value; }"));
            assertEquals(path, syntax.getPosition().getSource());
            SchemaCompilationException error = assertThrows(SchemaCompilationException.class,
                    () -> load(repo, path, MODEL.replace("container palette", "feature f;container palette")));
            assertTrue(error.getMessage().contains(path));
            assertFalse(error.getMessage().contains("sha256:"));
        }
        assertEquals(4, repo.stats().failures);
        assertEquals(0, repo.stats().inFlight);
        assertEquals(0, repo.stats().entries);
        checkSource(load(repo, "second.yang", MODEL), "second.yang");
    }

    @Test
    void editableSyntaxAndCompiledDeclarationsAreSeparate(@TempDir Path dir) throws Exception {
        YangSourceRepository repo = repository();
        Path file = dir.resolve("model.yang");
        Files.write(file, MODEL.getBytes(StandardCharsets.UTF_8));
        YangSchemaContext a = YangYinParser.parseWithRepository(dir.toFile(), repo);
        YangSchemaContext b = YangYinParser.parseWithRepository(file.toFile(), repo);
        assertTrue(a.validate().isOk());
        assertTrue(b.validate().isOk());
        assertEquals(snapshot(YangYinParser.compileReadOnly(file.toFile(), repo)), snapshot(a));
        assertEquals(2, repo.stats().loads);
        assertEquals(1, repo.stats().hits);
        Module first = a.getModules().get(0), second = b.getModules().get(0);
        assertNotSame(first, second);
        assertNotSame(name(a), name(b));
        assertSame(first.getOriginalString(), second.getOriginalString());
        first.setOriginalString("edit");
        assertEquals(MODEL, second.getOriginalString());
        Files.write(file, MODEL.replace("container palette", "feature f;container palette").getBytes(StandardCharsets.UTF_8));
        assertTrue(YangYinParser.parseWithRepository(dir.toFile(), repo).validate().isOk());
        assertThrows(SchemaCompilationException.class, () -> YangYinParser.compileReadOnly(file.toFile(), repo));
    }

    @Test
    void unregisterExtensionRestoresGenericParsing() throws Exception {
        YangSourceRepository repo = repository();
        String source = MODEL.replace("container palette", "extension tag; c:tag; container palette");
        YangUnknownRegister extensions = YangUnknownRegister.getInstance();
        YangStatementRegister factories = YangStatementRegister.getInstance();
        QName name = new QName(java.net.URI.create("urn:colors"), "tag");
        load(repo, "before", source);
        assertTrue(extensions.register(name, DefaultYangUnknown.class));
        long generation = factories.getGeneration();
        try {
            assertThrows(SchemaCompilationException.class, () -> load(repo, "during", source));
        } finally {
            extensions.unRegister(name);
        }
        assertNull(factories.getStatementParserPolicy(name));
        assertTrue(factories.getGeneration() > generation);
        extensions.unRegister(name);
        load(repo, "after", source);
        assertEquals(3, repo.stats().loads);
    }

    @Test
    void malformedBytesNeverEnterTheRepository(@TempDir Path dir) throws Exception {
        YangSourceRepository repo = repository();
        Path file = dir.resolve("invalid.yang");
        byte[] bytes = MODEL.replace("颜色", "é").getBytes(StandardCharsets.ISO_8859_1);
        Files.write(file, bytes);
        assertThrows(CharacterCodingException.class, () -> YangYinParser.compileReadOnly(file.toFile()));
        assertThrows(CharacterCodingException.class, () -> YangYinParser.compileReadOnly(file.toFile(), repo));
        assertThrows(CharacterCodingException.class, () -> YangYinParser.parseWithRepository(dir.toFile(), repo));
        assertEquals(0, repo.stats().entries);
        assertEquals(2, repo.stats().failures);
        ByteArrayInputStream input = new ByteArrayInputStream(bytes);
        assertThrows(NullPointerException.class, () -> YangYinParser.compileReadOnly(input, "bad", null));
        assertEquals(bytes.length, input.available());
    }

    @Test
    void duplicateFilesHaveSameReasonOnBothPaths() {
        YangSourceRepository repo = repository();
        Map<String, String> files = new LinkedHashMap<>();
        files.put("one", MODEL);
        for (String copy : Arrays.asList(MODEL, MODEL + " ")) {
            files.put("two", copy);
            assertEquals(SchemaCompilationException.Reason.UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                    () -> YangYinParser.compileReadOnly(files)).getReason());
            assertEquals(SchemaCompilationException.Reason.UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                    () -> YangYinParser.compileReadOnly(files, repo)).getReason());
        }
    }

    @Test
    void factoryChangesInvalidateCachedSyntax() throws Exception {
        YangSourceRepository repo = repository();
        load(repo, "first", MODEL);
        YangStatementRegister register = YangStatementRegister.getInstance();
        QName keyword = new QName(java.net.URI.create("urn:repo-test"), "temporary");
        try {
            register.register(keyword, new YangStatementParserPolicy(keyword, DefaultYangUnknown.class));
            load(repo, "next", MODEL);
        } finally {
            register.unRegister(keyword);
        }
        load(repo, "last", MODEL);
        assertEquals(3, repo.stats().loads);
    }

    @Test
    void simultaneousContextsHaveIndependentMounts() throws Exception {
        YangSourceRepository repo = repository();
        Map<String, String> model = GroupingFixture.sources(12, 12);
        int n = 8;
        CyclicBarrier start = new CyclicBarrier(n);
        ExecutorService workers = Executors.newFixedThreadPool(n);
        try {
            List<Future<YangSchemaContext>> jobs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String path = "vendor-" + i + "/";
                jobs.add(workers.submit(() -> {
                    Map<String, String> local = new LinkedHashMap<>();
                    model.forEach((key, value) -> local.put(path + key, value));
                    start.await(10, TimeUnit.SECONDS);
                    return YangYinParser.compileReadOnly(local, repo);
                }));
            }
            Set<DataNode> unique = Collections.newSetFromMap(new IdentityHashMap<>());
            List<String> expected = snapshot(YangYinParser.compileReadOnly(model));
            for (int i = 0; i < n; i++) {
                YangSchemaContext schema = jobs.get(i).get(30, TimeUnit.SECONDS);
                DataNode site = schema.getDataNodeChildren().get(0);
                assertTrue(unique.add(site));
                assertTrue(site.getElementPosition().getSource().startsWith("vendor-" + i + "/"));
                assertSame(schema, site.getContext().getSchemaContext());
                assertEquals(expected, snapshot(schema));
            }
            assertEquals(1, repo.stats().grammarBuilds);
            assertEquals(n - 1, repo.stats().grammarHits + repo.stats().grammarJoins);
            assertEquals(model.size(), repo.stats().loads);
            assertEquals((n - 1) * model.size(), repo.stats().hits + repo.stats().joins);
            assertEquals(0, repo.stats().inFlight);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.directory", matches = ".+")
    void editableDirectoryMatchesOrdinaryParseOnColdLoadAndHit() throws Exception {
        File dir = new File(System.getProperty("schema.directory"));
        YangSourceRepository repo = new YangSourceRepository(128, 64L << 20);
        YangSchemaContext baseline = YangYinParser.parse(dir);
        assertTrue(baseline.validate().isOk());
        List<String> expected = snapshot(baseline);
        for (int i = 0; i < 2; i++) {
            YangSchemaContext result = YangYinParser.parseWithRepository(dir, repo);
            assertTrue(result.validate().isOk());
            assertEquals(baseline.getParseResult().keySet(), result.getParseResult().keySet());
            assertEquals(baseline.getModules().size(), result.getModules().size());
            assertTrue(expected.equals(snapshot(result)), "Editable data snapshot differs");
            for (int j = 0; j < result.getModules().size(); j++) {
                Module module = result.getModules().get(j);
                Module original = baseline.getModules().get(j);
                assertEquals(original.getElementPosition(), module.getElementPosition());
                assertTrue(original.getOriginalString().equals(module.getOriginalString()));
            }
        }
        assertEquals(baseline.getParseResult().size(), repo.stats().hits);
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.archive", matches = ".+")
    void archiveHitUsesSameOrderedFieldsAndDiagnostics() throws Exception {
        Map<String, String> model = ArchiveFixture.sources();
        YangSourceRepository repo = repository();
        YangSchemaContext baseline = YangYinParser.compileReadOnly(model);
        List<String> expected = snapshot(baseline);
        for (int i = 0; i < 2; i++) {
            YangSchemaContext result = YangYinParser.compileReadOnly(model, repo);
            assertTrue(expected.equals(snapshot(result)), "Ordered data snapshot differs");
            assertEquals(baseline.validate().getRecords().size(), result.validate().getRecords().size());
            for (int j = 0; j < baseline.validate().getRecords().size(); j++) {
                assertTrue(MountedSchemaTest.sameDiagnostic(baseline.validate().getRecords().get(j),
                        result.validate().getRecords().get(j)), "Diagnostic mismatch at " + j);
            }
        }
        assertEquals(model.size(), repo.stats().hits);
        assertEquals(1, repo.stats().grammarHits);
    }
}
