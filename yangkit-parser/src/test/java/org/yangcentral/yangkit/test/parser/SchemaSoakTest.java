package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Leaf;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Sustained version changes with concurrent readers. Never forces a GC or logs model contents. */
@EnabledIfSystemProperty(named = "schema.soak.seconds", matches = "[1-9][0-9]*")
class SchemaSoakTest {
    private static final String MODULE = "yangkit-m5-version";
    private static final int[] VERSIONS = {0, 1, 0, 2, 0, 1};
    private static final long LIMIT = 64L << 20;
    private final Map<String, String> base;
    private final YangSourceRepository repository;
    private final long[] expected = new long[3];
    private final AtomicReference<Version> active = new AtomicReference<>();
    private final List<WeakReference<YangSchemaContext>> retired = new ArrayList<>();
    private long collected;
    private long rejected;

    SchemaSoakTest() throws Exception {
        base = System.getProperty("schema.archive") == null ? GroupingFixture.sources(12, 12) : ArchiveFixture.sources();
        repository = new YangSourceRepository(base.size() + 2, LIMIT);
        for (int id = 0; id < expected.length; id++) {
            YangSchemaContext control = YangYinParser.compileReadOnly(sources("control", id));
            expected[id] = digest(control);
        }
    }

    private Map<String, String> sources(String path, int id) {
        Map<String, String> files = new LinkedHashMap<>();
        base.forEach((name, text) -> files.put(path + "/" + name, text));
        files.put(path + "/version.yang", "module " + MODULE + " {yang-version 1.1;"
                + "namespace 'urn:yangkit:m5:version';prefix mv;revision 2026-01-01;"
                + "leaf version {type uint32;default " + id + ";}}");
        return files;
    }

    private static long digest(YangSchemaContext context) {
        assertTrue(context.validate().isOk());
        return new SchemaMemoryTest().scan(context, false);
    }

    private static final class Version {
        final String path;
        final int id;
        final YangSchemaContext context;
        final Leaf field;

        Version(String path, int id, YangSchemaContext context) {
            this.path = path;
            this.id = id;
            this.context = context;
            field = (Leaf) context.getLatestModule(MODULE).get().getDataDefChild("version");
        }

        void check() {
            assertEquals(path + "/version.yang", field.getElementPosition().getSource());
            assertEquals(Integer.toString(id), field.getEffectiveDefault().getArgStr());
            assertSame(context, field.getContext().getSchemaContext());
            assertTrue(context.getModules().stream().allMatch(m ->
                    m.getElementPosition().getSource().startsWith(path + "/")));
        }
    }

    private Version load(long iteration) throws Exception {
        int id = VERSIONS[(int) (iteration % VERSIONS.length)];
        String path = "v" + iteration;
        Version candidate = new Version(path, id, YangYinParser.compileReadOnly(sources(path, id), repository));
        candidate.check();
        assertEquals(expected[id], digest(candidate.context));
        return candidate;
    }

    private void rotate(ExecutorService reader, long iteration) throws Exception {
        Version old = active.get();
        Future<Long> scan = reader.submit(() -> digest(old.context));
        if (iteration % 17 == 0) {
            assertThrows(SchemaCompilationException.class, () -> YangYinParser.compileReadOnly(
                    Collections.singletonMap("bad.yang", "module bad {namespace 'urn:bad';prefix b;uses missing;}"),
                    repository));
            assertSame(old, active.get());
            rejected++;
        }
        if (iteration % 127 == 0) repository.clear();
        Version next = load(iteration);
        assertTrue(active.compareAndSet(old, next));
        assertEquals(expected[old.id], scan.get(60, TimeUnit.SECONDS).longValue());
        old.check();
        next.check();
        retired.add(new WeakReference<>(old.context));
        int before = retired.size();
        retired.removeIf(ref -> ref.get() == null);
        collected += before - retired.size();
        YangSourceRepository.Stats stats = repository.stats();
        assertEquals(0, stats.inFlight);
        assertTrue(stats.entries <= base.size() + 2 && stats.plans <= base.size() + 2);
        assertTrue(stats.estimatedBytes <= LIMIT);
    }

    private void report(String state, long seconds, long switches, long low, long high) {
        YangSourceRepository.Stats s = repository.stats();
        long gc = ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> b.getCollectionCount()).sum();
        System.out.printf(Locale.ROOT, "%s state=%s activeSeconds=%d switches=%d rejected=%d collected=%d pending=%d "
                        + "gc=%d minMiB=%.2f maxMiB=%.2f entries=%d plans=%d bytes=%d hits=%d grammarHits=%d evictions=%d%n",
                Instant.now(), state, seconds, switches, rejected, collected, retired.size(), gc,
                low / 1048576.0, high / 1048576.0, s.entries, s.plans, s.estimatedBytes, s.hits, s.grammarHits, s.evictions);
    }

    @Test
    void run() throws Exception {
        long seconds = Long.getLong("schema.soak.seconds", 86400L);
        int pause = Integer.getInteger("schema.soak.pauseMillis", 2000);
        assertTrue(seconds > 0 && pause >= 0 && pause <= 5000);
        ExecutorService reader = Executors.newSingleThreadExecutor();
        Runtime runtime = Runtime.getRuntime();
        long elapsed = 0, switches = 0, low = Long.MAX_VALUE, high = 0, last = 0;
        try {
            active.set(load(0));
            while (elapsed < TimeUnit.SECONDS.toNanos(seconds)) {
                long start = System.nanoTime();
                rotate(reader, ++switches);
                long heap = runtime.totalMemory() - runtime.freeMemory();
                low = Math.min(low, heap);
                high = Math.max(high, heap);
                if (switches == 1 || elapsed - last >= TimeUnit.MINUTES.toNanos(1)) {
                    report("running", TimeUnit.NANOSECONDS.toSeconds(elapsed), switches, low, high);
                    low = heap;
                    high = heap;
                    last = elapsed;
                }
                Thread.sleep(pause);
                // A suspended host must not turn a few iterations into a 24-hour result.
                elapsed += Math.min(System.nanoTime() - start, TimeUnit.SECONDS.toNanos(10));
            }
            if (switches >= 127) {
                assertTrue(collected > 0);
                assertTrue(repository.stats().grammarHits > 0 && repository.stats().evictions > 0);
            }
            report("finished", TimeUnit.NANOSECONDS.toSeconds(elapsed), switches, low, high);
        } finally {
            reader.shutdownNow();
            active.set(null);
            repository.clear();
        }
    }

    public static void main(String[] args) throws Exception {
        new SchemaSoakTest().run();
    }
}
