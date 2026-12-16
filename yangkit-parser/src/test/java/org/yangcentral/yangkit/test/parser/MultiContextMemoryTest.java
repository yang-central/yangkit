package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Run each workload and capacity in its own JVM. Report GC samples, never assert a heap threshold. */
@EnabledIfSystemProperty(named = "schema.multi", matches = "app6|archive|partial|distinct")
class MultiContextMemoryTest {
    private static final com.sun.management.ThreadMXBean ALLOCATIONS = allocationCounter();

    private static com.sun.management.ThreadMXBean allocationCounter() {
        java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (!(bean instanceof com.sun.management.ThreadMXBean)) return null;
        com.sun.management.ThreadMXBean counter = (com.sun.management.ThreadMXBean) bean;
        return counter.isThreadAllocatedMemorySupported() && counter.isThreadAllocatedMemoryEnabled() ? counter : null;
    }

    private static long allocated() {
        return ALLOCATIONS == null ? 0 : ALLOCATIONS.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    private final String workload = System.getProperty("schema.multi");
    private final int capacity = Integer.getInteger("schema.entries", 128);

    private YangSchemaContext load(int index, YangSourceRepository repo) throws Exception {
        YangSchemaContext schema;
        if ("app6".equals(workload)) {
            File dir = new File(System.getProperty("schema.directory", "../yangkit-examples/src/main/resources/App6/yangs"));
            schema = repo == null ? YangYinParser.parse(dir) : YangYinParser.parseWithRepository(dir, repo);
        } else {
            Map<String, String> sources;
            if ("archive".equals(workload)) {
                sources = ArchiveFixture.sources();
            } else {
                sources = GroupingFixture.sources(12, 12);
                sources.put("sites.yang", "// vendor " + index + "\n" + sources.get("sites.yang"));
                if ("distinct".equals(workload)) {
                    sources.put("definitions.yang", "// revision " + index + "\n" + sources.get("definitions.yang"));
                }
            }
            schema = repo == null ? YangYinParser.compileReadOnly(sources) : YangYinParser.compileReadOnly(sources, repo);
        }
        assertFalse(schema.getModules().isEmpty());
        assertTrue(schema.validate().isOk());
        return schema;
    }

    private YangSourceRepository repository() {
        return capacity < 0 ? null : new YangSourceRepository(capacity, 64L << 20);
    }

    private static long used() throws InterruptedException {
        System.gc();
        Thread.sleep(150);
        System.gc();
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static double mib(long bytes) { return bytes / 1048576.0; }

    @Test
    void measure() throws Exception {
        warmup();
        long baseline = used();
        YangSourceRepository repo = repository();
        if (Boolean.getBoolean("schema.peak")) {
            if (Boolean.getBoolean("schema.prime")) {
                load(0, repo);
                baseline = used();
            }
            concurrentPeak(repo, baseline);
            return;
        }
        List<WeakReference<YangSchemaContext>> refs = new ArrayList<>();
        measureLive(repo, refs, baseline);
        long retained = used() - baseline;
        long alive = refs.stream().filter(ref -> ref.get() != null).count();
        if (repo != null) {
            YangSourceRepository.Stats stats = repo.stats();
            assertEquals(0, stats.inFlight);
            assertTrue(stats.entries <= capacity);
            System.out.printf("multi entries=%d bytes=%d loads=%d hits=%d evictions=%d%n",
                    stats.entries, stats.estimatedBytes, stats.loads, stats.hits, stats.evictions);
            repo.clear();
        }
        System.out.printf(Locale.ROOT, "multi alive=%d retained=%.3f cleared=%.3f%n",
                alive, mib(retained), mib(used() - baseline));
    }

    private void concurrentPeak(YangSourceRepository repo, long baseline) throws Exception {
        int count = 8;
        CyclicBarrier start = new CyclicBarrier(count);
        Runtime runtime = Runtime.getRuntime();
        AtomicLong allocations = new AtomicLong();
        AtomicLong peak = new AtomicLong(baseline);
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        ExecutorService workers = Executors.newFixedThreadPool(count);
        List<Future<YangSchemaContext>> results = new ArrayList<>();
        try {
            sampler.scheduleAtFixedRate(() -> peak.accumulateAndGet(runtime.totalMemory() - runtime.freeMemory(),
                    Math::max), 0, 2, TimeUnit.MILLISECONDS);
            long nanos = System.nanoTime();
            for (int i = 0; i < count; i++) {
                int index = i;
                results.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    long before = allocated();
                    YangSchemaContext context = load(index, repo);
                    allocations.addAndGet(allocated() - before);
                    return context;
                }));
            }
            for (Future<YangSchemaContext> result : results) result.get(90, TimeUnit.SECONDS);
            long elapsed = System.nanoTime() - nanos;
            System.out.printf(Locale.ROOT, "multi concurrent %s cap=%d peakMiB=%.2f ms=%.2f loads=%d joins=%d%n",
                    workload, capacity, mib(peak.get() - baseline), elapsed / 1e6,
                    repo == null ? 0 : repo.stats().loads, repo == null ? 0 : repo.stats().joins);
            if (ALLOCATIONS != null) System.out.printf(Locale.ROOT,
                    "multi concurrent allocatedMiB=%.3f%n", mib(allocations.get()));
            for (Future<YangSchemaContext> result : results) assertFalse(result.get().getModules().isEmpty());
        } finally {
            sampler.shutdownNow();
            workers.shutdownNow();
        }
    }

    private void warmup() throws Exception {
        YangSourceRepository repo = repository();
        // Use three empty repositories for like-for-like cold grammar warmup.
        boolean fresh = Boolean.getBoolean("schema.freshWarmup");
        for (int i = 0; i < 3; i++) load(i, fresh ? repository() : repo);
    }

    private void measureLive(YangSourceRepository repo, List<WeakReference<YangSchemaContext>> refs,
                             long baseline) throws Exception {
        List<YangSchemaContext> contexts = new ArrayList<>();
        long[] heap = new long[32];
        long cold = 0, subsequent = 0;
        long allocations = 0;
        for (int i = 1; i <= 31; i++) {
            long before = allocated();
            long start = System.nanoTime();
            YangSchemaContext context = load(i, repo);
            long elapsed = System.nanoTime() - start;
            if (i == 1) cold = elapsed;
            else {
                subsequent += elapsed;
                allocations += allocated() - before;
            }
            contexts.add(context);
            refs.add(new WeakReference<>(context));
            if (i == 1 || i == 11 || i == 31) heap[i] = used() - baseline;
        }
        for (YangSchemaContext context : contexts) assertFalse(context.getModules().isEmpty());
        System.out.printf(Locale.ROOT,
                "multi %s capacity=%d MiB H1=%.3f H11=%.3f H31=%.3f marginal=%.3f firstMs=%.2f nextMs=%.2f%n",
                workload, capacity, mib(heap[1]), mib(heap[11]), mib(heap[31]), mib(heap[31] - heap[1]) / 30,
                cold / 1e6, subsequent / 30e6);
        if (ALLOCATIONS != null) System.out.printf(Locale.ROOT, "multi nextAllocatedMiB=%.3f%n", mib(allocations) / 30);
    }
}
