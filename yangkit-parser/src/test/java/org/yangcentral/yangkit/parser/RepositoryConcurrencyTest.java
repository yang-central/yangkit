package org.yangcentral.yangkit.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.impl.stmt.DefaultYangUnknown;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationFile;
import org.yangcentral.yangkit.register.YangStatementRegister;
import org.yangcentral.yangkit.register.YangUnknownRegister;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

class RepositoryConcurrencyTest {
    private static final String MODEL = "module test {namespace 'urn:test';prefix t;}";

    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        final YangSourceRepository repo = new YangSourceRepository(2, 1 << 20, (input, id, editable) -> {
            if (attempts.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("Gate timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            return YangYinParser.parseDeclaration(input, id, editable);
        });

        YangSchemaContext load(String path, String model) throws Exception {
            return YangYinParser.compileReadOnly(Collections.singletonMap(path, model), repo);
        }
    }

    @Test
    void clearDetachesOldLoadWithoutOverwritingNewEntry() throws Exception {
        Gate gate = new Gate();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<YangSchemaContext> old = executor.submit(() -> gate.load("old", MODEL));
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            assertEquals(1, gate.repo.stats().inFlight);
            gate.repo.clear();
            YangSchemaContext current = gate.load("new", MODEL);
            gate.resume.countDown();
            String text = current.getModules().get(0).getOriginalString();
            assertNotSame(text, old.get(10, TimeUnit.SECONDS).getModules().get(0).getOriginalString());
            assertSame(text, gate.load("again", MODEL).getModules().get(0).getOriginalString());
            assertEquals(2, gate.attempts.get());
            assertEquals(1, gate.repo.stats().entries);
            assertEquals(1, gate.repo.stats().plans);
            assertEquals(1, gate.repo.stats().grammarHits);
        } finally {
            gate.resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void registryChangeDuringPreparationDoesNotRetainAnObsoletePlan() throws Exception {
        YangYinParser.compileReadOnly(Collections.singletonMap("init", MODEL));
        YangSourceRepository repo = new YangSourceRepository(4, 1 << 20);
        YangUnknownRegister extensions = YangUnknownRegister.getInstance();
        QName keyword = new QName(java.net.URI.create("urn:repo-test"), "revision");
        long generation = YangStatementRegister.getInstance().getGeneration();
        LinkedHashMap<String, DeclarationFile.Input> inputs = new LinkedHashMap<String, DeclarationFile.Input>() {
            @Override
            public void forEach(BiConsumer<? super String, ? super DeclarationFile.Input> action) {
                super.forEach(action);
                // Change the registry after attachment but before the plan is prepared.
                assertTrue(extensions.register(keyword, DefaultYangUnknown.class));
            }
        };
        inputs.put("old", repo.load("old", MODEL.getBytes(StandardCharsets.UTF_8), generation));
        try {
            repo.compile(inputs, generation);
            assertNotEquals(generation, YangStatementRegister.getInstance().getGeneration());
            assertEquals(0, repo.stats().plans);
            assertEquals(0, repo.stats().planBytes);
            assertEquals(0, repo.stats().inFlight);
            YangYinParser.compileReadOnly(Collections.singletonMap("fresh", MODEL), repo);
            YangYinParser.compileReadOnly(Collections.singletonMap("again", MODEL), repo);
            assertEquals(1, repo.stats().plans);
            assertEquals(1, repo.stats().grammarHits);
        } finally {
            extensions.unRegister(keyword);
        }
    }

    @Test
    void clearingDuringGrammarBuildDetachesOwnerAndWaiter() throws Exception {
        YangYinParser.compileReadOnly(Collections.singletonMap("init", MODEL));
        YangSourceRepository repo = new YangSourceRepository(2, 1 << 20);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        // Block the first attachment, after file loading and grammar reservation.
        LinkedHashMap<String, DeclarationFile.Input> inputs = new LinkedHashMap<String, DeclarationFile.Input>() {
            @Override
            public void forEach(BiConsumer<? super String, ? super DeclarationFile.Input> action) {
                entered.countDown();
                try {
                    assertTrue(resume.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                super.forEach(action);
            }
        };
        long generation = YangStatementRegister.getInstance().getGeneration();
        inputs.put("old", repo.load("old", MODEL.getBytes(StandardCharsets.UTF_8), generation));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<YangSchemaContext> owner = executor.submit(() -> repo.compile(inputs, generation));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            Future<YangSchemaContext> waiter = executor.submit(() ->
                    YangYinParser.compileReadOnly(Collections.singletonMap("waiter", MODEL), repo));
            long start = System.nanoTime();
            while (repo.stats().grammarJoins == 0 && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                Thread.sleep(1);
            }
            assertEquals(1, repo.stats().grammarJoins);
            repo.clear();
            assertEquals(0, repo.stats().inFlight);
            YangSchemaContext fresh = YangYinParser.compileReadOnly(Collections.singletonMap("new", MODEL), repo);
            resume.countDown();
            assertEquals("old", owner.get(10, TimeUnit.SECONDS).getModules().get(0).getElementPosition().getSource());
            assertEquals("waiter", waiter.get(10, TimeUnit.SECONDS).getModules().get(0).getElementPosition().getSource());
            assertEquals("new", fresh.getModules().get(0).getElementPosition().getSource());
            assertEquals(1, repo.stats().plans);
            assertEquals(2, repo.stats().grammarBuilds);
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void cancellingAWaiterDoesNotCancelTheSharedParse() throws Exception {
        Gate gate = new Gate();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        try {
            Future<YangSchemaContext> owner = executor.submit(() -> gate.load("owner", MODEL));
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            Future<?> waiter = executor.submit(() -> {
                try {
                    gate.load("waiter", MODEL);
                    interrupted.complete(false);
                } catch (InterruptedIOException expected) {
                    interrupted.complete(Thread.currentThread().isInterrupted());
                } catch (Exception error) {
                    interrupted.completeExceptionally(error);
                }
            });
            long start = System.nanoTime();
            while (gate.repo.stats().joins == 0 && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                Thread.sleep(1);
            }
            assertEquals(1, gate.repo.stats().joins);
            assertTrue(waiter.cancel(true));
            assertTrue(interrupted.get(10, TimeUnit.SECONDS));
            gate.resume.countDown();
            assertTrue(owner.get(10, TimeUnit.SECONDS).validate().isOk());
            assertTrue(gate.load("after", MODEL).validate().isOk());
            assertEquals(1, gate.attempts.get());
            assertEquals(0, gate.repo.stats().inFlight);
            assertEquals(1, gate.repo.stats().grammarHits);
        } finally {
            gate.resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void oneFailedParseServesBothPathsAndCanBeRetried() throws Exception {
        Gate gate = new Gate();
        String invalid = "module test { unknown-key value; }";
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<YangSchemaContext> first = executor.submit(() -> gate.load("first", invalid));
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            Future<YangSchemaContext> second = executor.submit(() -> gate.load("second", invalid));
            long start = System.nanoTime();
            while (gate.repo.stats().joins == 0 && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                Thread.sleep(1);
            }
            assertEquals(1, gate.repo.stats().joins);
            // A different key can complete while the owner and its waiter are blocked.
            assertTrue(gate.load("independent", MODEL).validate().isOk());
            gate.resume.countDown();
            assertSyntaxPath(first, "first");
            assertSyntaxPath(second, "second");
            assertEquals(1, gate.repo.stats().failures);
            assertEquals(0, gate.repo.stats().inFlight);
            assertThrows(YangParserException.class, () -> gate.load("retry", invalid));
            assertEquals(2, gate.repo.stats().failures);
            assertEquals(3, gate.attempts.get());
        } finally {
            gate.resume.countDown();
            executor.shutdownNow();
        }
    }

    private static void assertSyntaxPath(Future<?> result, String expected) {
        Throwable error = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS)).getCause();
        assertTrue(error instanceof YangParserException);
        assertEquals(expected, ((YangParserException) error).getPosition().getSource());
    }
}
