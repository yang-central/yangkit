package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Heap sampling is opt-in. CI checks the workload shape without asserting GC timings. */
class SchemaMemoryTest {
    private final ArrayList<DataNode> held = new ArrayList<>();
    private final ArrayList<Object> metadata = new ArrayList<>();
    private YangSourceRepository repository;
    private int uses;
    private int schemaNodes;

    @Test
    void nestedTraversalMatchesLegacy() throws Exception {
        YangSchemaContext legacy = GroupingFixture.load(3, 2);
        YangSchemaContext shared = GroupingFixture.load(3, 2, true);
        assertEquals(scan(legacy, false), scan(shared, true));
        assertEquals(313, held.size());
    }

    @Test
    void flatTraversalMatchesLegacy() throws Exception {
        YangSchemaContext legacy = GroupingFixture.flat(3, 2, false);
        YangSchemaContext shared = GroupingFixture.flat(3, 2, true);
        assertEquals(scan(legacy, false), scan(shared, true));
        assertEquals(313, held.size());
    }

    private enum Workload {
        NESTED, NESTED_READ_ONLY, FLAT_LEGACY, FLAT_READ_ONLY, ARCHIVE, ARCHIVE_READ_ONLY, ARCHIVE_SHARED;

        boolean archive() { return this == ARCHIVE || this == ARCHIVE_READ_ONLY || this == ARCHIVE_SHARED; }

        YangSchemaContext load(int sites, int mounts) throws Exception {
            if (this == ARCHIVE_SHARED) throw new IllegalStateException("Repository required");
            if (archive()) return ArchiveFixture.load(this == ARCHIVE_READ_ONLY);
            if (this == NESTED || this == NESTED_READ_ONLY) {
                return GroupingFixture.load(sites, mounts, this == NESTED_READ_ONLY);
            }
            return GroupingFixture.flat(sites, mounts, this == FLAT_READ_ONLY);
        }

        int usesPerMount() { return this == NESTED || this == NESTED_READ_ONLY ? 15 : 1; }
    }

    @Test
    void mountCountsAndUiTraversalAreStable() throws Exception {
        for (int mounts : new int[]{0, 1, 3}) {
            YangSchemaContext schema = GroupingFixture.load(3, mounts);
            verifyShape(schema, 3, mounts, Workload.NESTED);
            release();
        }
    }

    private void verifyShape(YangSchemaContext schema, int sites, int mounts, Workload workload) {
        countUses(schema);
        assertEquals(workload.usesPerMount() * mounts, uses);
        long first = scan(schema, true);
        assertEquals(sites + 155 * mounts, held.size());
        assertEquals(first, scan(schema, false));
    }

    private void countUses(SchemaNodeContainer parent) {
        for (SchemaNode node : parent.getSchemaNodeChildren()) {
            schemaNodes++;
            if (node instanceof Uses) {
                uses++;
            }
            if (node instanceof SchemaNodeContainer) {
                countUses((SchemaNodeContainer) node);
            }
        }
    }

    long scan(SchemaNodeContainer parent, boolean retain) {
        long hash = 1;
        for (DataNode node : parent.getDataNodeChildren()) {
            if (retain) {
                held.add(node);
            }
            hash = 31 * hash + node.getIdentifier().hashCode();
            hash = 31 * hash + node.getSchemaPath().getPath().hashCode();
            hash = 31 * hash + (node.isConfig() ? 1 : 0);
            hash = 31 * hash + (node.isActive() ? 1 : 0);
            hash = 31 * hash + (node.isMandatory() ? 1 : 0);
            hash = 31 * hash + argument(node.getDescription());
            for (YangUnknown extension : node.getUnknowns()) {
                hash = 31 * hash + argument(extension);
                for (YangUnknown text : extension.getUnknowns()) {
                    hash = 31 * hash + argument(text);
                }
            }
            if (node instanceof TypedDataNode) {
                Type type = ((TypedDataNode) node).getType();
                hash = 31 * hash + argument(type);
                assertNotNull(type.getRestriction());
            }
            if (node instanceof Leaf) {
                hash = 31 * hash + argument(((Leaf) node).getEffectiveDefault());
            }
            for (Must must : node.getMusts()) {
                hash = 31 * hash + argument(must);
            }
            if (node instanceof WhenSupport) {
                hash = 31 * hash + argument(((WhenSupport) node).getWhen());
            }
            if (node instanceof SchemaNodeContainer) {
                hash = 31 * hash + scan((SchemaNodeContainer) node, retain);
            }
        }
        return hash;
    }

    private static int argument(YangStatement statement) {
        return statement == null ? 0 : Objects.hashCode(statement.getArgStr());
    }

    private void release() {
        held.clear();
        held.trimToSize();
        metadata.clear();
        metadata.trimToSize();
        uses = 0;
        schemaNodes = 0;
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.memory", matches = "true")
    void measure() throws Exception {
        Workload workload = Workload.valueOf(System.getProperty("schema.workload", "NESTED"));
        System.out.println("workload=" + workload);
        int sites = Integer.getInteger("schema.sites", 167);
        int mounts = Integer.getInteger("schema.mounts", sites);
        for (int i = 0; i < 3; i++) {
            Workload warmup = workload.archive()
                    ? (workload == Workload.ARCHIVE ? Workload.NESTED : Workload.NESTED_READ_ONLY) : workload;
            verifyShape(warmup.load(3, 1), 3, 1, warmup);
            release();
        }
        long base = used();
        if (workload == Workload.ARCHIVE_SHARED) {
            // Include repository retention in all samples, but time a complete hit.
            repository = new YangSourceRepository(128, 64L << 20);
            YangYinParser.compileReadOnly(ArchiveFixture.sources(), repository);
        }
        if (Boolean.getBoolean("schema.peak")) {
            measureBuildPeak(sites, mounts, base, workload);
            return;
        }
        measureLiveGraph(sites, mounts, base, workload);
        release();
        if (repository != null) {
            assertEquals(1, repository.stats().grammarHits);
            sample("T5 repository retained", base);
            repository.clear();
        }
        sample("T5 released", base);
    }

    private YangSchemaContext load(Workload workload, int sites, int mounts) throws Exception {
        if (workload == Workload.ARCHIVE_SHARED) {
            return YangYinParser.compileReadOnly(ArchiveFixture.sources(), repository);
        }
        return workload.load(sites, mounts);
    }

    // Separate process from T1–T5 so polling cannot affect the traversal timings.
    private void measureBuildPeak(int sites, int mounts, long base, Workload workload) throws Exception {
        Runtime runtime = Runtime.getRuntime();
        AtomicLong peak = new AtomicLong(base);
        Runnable sample = () -> peak.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(), Math::max);
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        try {
            sampler.scheduleAtFixedRate(sample, 0, 2, TimeUnit.MILLISECONDS);
            YangSchemaContext schema = load(workload, sites, mounts);
            sample.run();
            assertNotNull(schema);
        } finally {
            sampler.shutdownNow();
            assertTrue(sampler.awaitTermination(5, TimeUnit.SECONDS));
        }
        System.out.printf(Locale.ROOT, "Sampled build peak: %.2f MiB%n", (peak.get() - base) / 1048576.0);
    }

    private void measureLiveGraph(int sites, int mounts, long base, Workload workload) throws Exception {
        long start = System.nanoTime();
        YangSchemaContext schema = load(workload, sites, mounts);
        long build = System.nanoTime() - start;
        sample("T1 validated", base);
        countUses(schema);
        if (!workload.archive()) assertEquals(workload.usesPerMount() * mounts, uses);
        start = System.nanoTime();
        long hash = scan(schema, true);
        long first = System.nanoTime() - start;
        if (!workload.archive()) assertEquals(sites + 155 * mounts, held.size());
        sample("T2 first traversal", base);
        start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            assertEquals(hash, scan(schema, false));
        }
        long repeat = System.nanoTime() - start;
        sample("T3 ten more traversals", base);
        for (DataNode node : held) {
            metadata.add(node.getContext());
            metadata.add(node.getSchemaPath().getPath());
            metadata.addAll(node.getEffectiveSubStatements());
        }
        sample("T4 held metadata", base);
        System.out.printf(Locale.ROOT,
                "schemaNodes=%d uses=%d nodes=%d hash=%016x build=%.2fms first=%.2fms repeatMean=%.2fms%n",
                schemaNodes, uses, held.size(), hash, build / 1e6, first / 1e6, repeat / 1e7);
    }

    private static long used() throws InterruptedException {
        System.gc();
        Thread.sleep(150);
        System.gc();
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static void sample(String stage, long base) throws InterruptedException {
        System.out.printf(Locale.ROOT, "%s: %.2f MiB%n", stage, (used() - base) / 1048576.0);
    }
}
