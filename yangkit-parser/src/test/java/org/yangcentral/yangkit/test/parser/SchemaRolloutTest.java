package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.DataNode;
import org.yangcentral.yangkit.parser.YangLibraryParser;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.test.parser.ReadOnlySchemaTest.snapshot;

/** Application-level rollout drill. A request keeps the version it started with. */
class SchemaRolloutTest {
    private final YangSourceRepository repo = new YangSourceRepository(128, 64L << 20);
    private final AtomicReference<YangSchemaContext> active = new AtomicReference<>();

    private boolean publish(YangSchemaContext expected, Map<String, String> files, boolean readOnly) throws Exception {
        YangSchemaContext candidate = readOnly ? YangYinParser.compileReadOnly(files, repo) : ArchiveFixture.legacy(files);
        assertTrue(candidate.validate().isOk());
        return active.compareAndSet(expected, candidate);
    }

    @Test
    void featureProfilesRemainExplicitAndIndependent(@TempDir Path dir) throws Exception {
        String source = "module sites {yang-version 1.1;namespace 'urn:sites';prefix s;revision 2024-01-01;"
                + "feature enabled; container form {if-feature enabled; leaf url {type string;}}}";
        Files.write(dir.resolve("sites@2024-01-01.yang"), source.getBytes(StandardCharsets.UTF_8));
        SchemaCompilationException error = assertThrows(SchemaCompilationException.class,
                () -> YangYinParser.compileReadOnly(dir.toFile(), repo));
        assertEquals(SchemaCompilationException.Reason.UNSUPPORTED, error.getReason());
        String library = "<yang-library xmlns='urn:ietf:params:xml:ns:yang:ietf-yang-library'>"
                + "<module-set><name>test</name><module><name>sites</name>"
                + "<revision>2024-01-01</revision><namespace>urn:sites</namespace>%s"
                + "</module></module-set><content-id>test</content-id></yang-library>";
        Path xml = dir.resolve("library.xml");
        Files.write(xml, String.format(library, "<feature>enabled</feature>").getBytes(StandardCharsets.UTF_8));
        YangSchemaContext enabled = YangLibraryParser.parse(xml.toFile(), dir.toFile());
        assertTrue(enabled.validate().isOk());
        DataNode form = enabled.getDataNodeChildren().get(0);
        assertTrue(form.isActive());
        Files.write(xml, String.format(library, "").getBytes(StandardCharsets.UTF_8));
        YangSchemaContext disabled = YangLibraryParser.parse(xml.toFile(), dir.toFile());
        assertTrue(disabled.validate().isOk());
        assertFalse(disabled.getLatestModule("sites").get().getSchemaNodeChildren().get(0).isActive());
        assertTrue(form.isActive());
        assertSame(enabled, form.getContext().getSchemaContext());
    }

    @Test
    void rollbackWhileOldRequestsStillHoldFields() throws Exception {
        drill(GroupingFixture.sources(4, 4));
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.archive", matches = ".+")
    void archiveRollback() throws Exception {
        drill(ArchiveFixture.sources());
    }

    private void drill(Map<String, String> files) throws Exception {
        assertTrue(publish(null, files, false));
        YangSchemaContext original = active.get();
        List<String> fields = snapshot(original);
        assertFalse(fields.isEmpty());
        assertTrue(publish(original, files, true));
        YangSchemaContext shared = active.get();
        assertTrue(fields.equals(snapshot(shared)), "Initial UI field order or values changed");
        DataNode held = shared.getDataNodeChildren().get(0);

        for (String body : Arrays.asList("uses missing;", "feature optional;")) {
            Map<String, String> bad = Collections.singletonMap("bad.yang",
                    "module bad {namespace 'urn:bad';prefix b;" + body + "}");
            SchemaCompilationException error = assertThrows(SchemaCompilationException.class,
                    () -> publish(shared, bad, true));
            assertEquals(body.startsWith("uses") ? SchemaCompilationException.Reason.INVALID_MODEL
                    : SchemaCompilationException.Reason.UNSUPPORTED, error.getReason());
            assertSame(shared, active.get());
        }

        // Keep the reader blocked across publication and cache clearing.
        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> reader = executor.submit(() -> {
                YangSchemaContext version = active.get();
                DataNode node = version.getDataNodeChildren().get(0);
                captured.countDown();
                assertTrue(resume.await(60, TimeUnit.SECONDS));
                return held == node && node.getContext().getSchemaContext() == version
                        && fields.equals(snapshot(version));
            });
            assertTrue(captured.await(10, TimeUnit.SECONDS));
            assertTrue(publish(shared, files, false));
            YangSchemaContext restored = active.get();
            assertNotSame(original, restored);
            assertNotSame(shared, restored);
            assertTrue(fields.equals(snapshot(restored)), "Rollback changed UI fields");
            assertFalse(publish(shared, files, true), "A stale writer replaced the restored schema");
            assertSame(restored, active.get());
            assertEquals(1, repo.stats().grammarHits);
            repo.clear();
            resume.countDown();
            assertTrue(reader.get(60, TimeUnit.SECONDS));
            assertTrue(fields.equals(snapshot(original)));
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.release", matches = "true")
    void retiredGraphsAreCollectibleEvenWithWarmGrammar() throws Exception {
        List<WeakReference<?>> retired = new ArrayList<>();
        for (int i = 0; i < 32; i++) replace(retired);
        assertEquals(1, repo.stats().plans);
        assertEquals(31, repo.stats().grammarHits);
        awaitRelease(retired);
        assertTrue(active.get().validate().isOk());
        assertEquals(1, repo.stats().plans);

        WeakReference<String> text = new WeakReference<>(active.getAndSet(null).getModules().get(0).getOriginalString());
        assertNotNull(text.get());
        repo.clear();
        awaitRelease(Collections.singletonList(text));
    }

    private void replace(List<WeakReference<?>> retired) throws Exception {
        YangSchemaContext previous = active.get();
        assertTrue(publish(previous, GroupingFixture.sources(12, 12), true));
        if (previous != null) {
            retired.add(new WeakReference<>(previous));
            retired.add(new WeakReference<>(previous.getModules().get(0)));
            retired.add(new WeakReference<>(previous.getDataNodeChildren().get(0)));
        }
    }

    private static void awaitRelease(List<WeakReference<?>> refs) throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            System.gc();
            Thread.sleep(100);
            if (refs.stream().noneMatch(ref -> ref.get() != null)) return;
        }
        assertEquals(0, refs.stream().filter(ref -> ref.get() != null).count());
    }
}
