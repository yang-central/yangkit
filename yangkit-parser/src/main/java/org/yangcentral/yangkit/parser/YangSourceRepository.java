package org.yangcentral.yangkit.parser;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationContext;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationFile;
import org.yangcentral.yangkit.model.impl.readonly.GrammarPlan;
import org.yangcentral.yangkit.register.YangStatementRegister;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Caller-owned cache of detached UTF-8 YANG declarations. No loaded module,
 * schema context, device, source path or diagnostic belongs to a cache entry.
 * Both limits apply to retained entries, not active contexts or in-flight loads.
 * A zero limit disables retention. Reuse this instance across loads.
 */
public final class YangSourceRepository {
    interface Loader {
        DeclarationFile.Input parse(InputStream input, String id, boolean editable) throws IOException, YangParserException;
    }

    private final Loader loader;
    private final int maxEntries;
    private final long maxBytes;
    private final LinkedHashMap<Key, DeclarationFile> files = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Key, CompletableFuture<DeclarationFile>> loading = new HashMap<>();
    // Identity implies exact contents, parsing profile and factory generation.
    // Order affects root enumeration and diagnostic order.
    private final Set<DeclarationFile> retained = Collections.newSetFromMap(new IdentityHashMap<>());
    private final LinkedHashMap<List<DeclarationFile>, GrammarPlan> plans = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<List<DeclarationFile>, CompletableFuture<GrammarPlan>> preparing = new HashMap<>();
    private long planBytes, grammarHits, grammarBuilds, grammarJoins;
    private long bytes;
    private long hits;
    private long loads;
    private long joins;
    private long failures;
    private long evictions;

    public YangSourceRepository(int maxEntries, long maxEstimatedBytes) {
        this(maxEntries, maxEstimatedBytes, YangYinParser::parseDeclaration);
    }

    YangSourceRepository(int maxEntries, long maxEstimatedBytes, Loader loader) {
        this.loader = loader;
        if (maxEntries < 0 || maxEstimatedBytes < 0) throw new IllegalArgumentException("Negative cache capacity");
        this.maxEntries = maxEntries;
        this.maxBytes = maxEstimatedBytes;
    }

    /** Drop retained entries. Older loads can finish for their callers but cannot repopulate this cache. */
    public synchronized void clear() {
        files.clear();
        loading.clear();
        retained.clear();
        plans.clear();
        preparing.clear();
        planBytes = 0;
        bytes = 0;
    }

    public synchronized Stats stats() {
        return new Stats(this);
    }

    /** Point-in-time sizes and cumulative counters, preserved across clear(). */
    public static final class Stats {
        public final int entries, plans, inFlight;
        public final long estimatedBytes, planBytes, hits, loads, joins, failures, evictions;
        public final long grammarHits, grammarBuilds, grammarJoins;

        private Stats(YangSourceRepository repo) {
            entries = repo.files.size();
            plans = repo.plans.size();
            inFlight = repo.loading.size() + repo.preparing.size();
            estimatedBytes = repo.bytes + repo.planBytes;
            planBytes = repo.planBytes;
            hits = repo.hits;
            loads = repo.loads;
            joins = repo.joins;
            failures = repo.failures;
            evictions = repo.evictions;
            grammarHits = repo.grammarHits;
            grammarBuilds = repo.grammarBuilds;
            grammarJoins = repo.grammarJoins;
        }
    }

    YangSchemaContext compile(Map<String, DeclarationFile.Input> inputs, long generation) throws IOException {
        List<DeclarationFile> key = new ArrayList<>(inputs.size());
        for (DeclarationFile.Input input : inputs.values()) key.add(input.file());
        GrammarPlan hit;
        CompletableFuture<GrammarPlan> pending;
        boolean owner;
        synchronized (this) {
            hit = plans.get(key);
            pending = preparing.get(key);
            owner = hit == null && pending == null;
            if (owner) {
                pending = new CompletableFuture<>();
                preparing.put(key, pending);
            } else if (hit != null) {
                grammarHits++;
            } else {
                grammarJoins++;
            }
        }
        if (hit != null) return hit.bind(inputs);
        if (!owner) {
            try {
                GrammarPlan plan = pending.get();
                // If the owner failed, run locally to report our own source paths.
                return plan == null ? prepare(inputs).bind(inputs) : plan.bind(inputs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting for YANG grammar");
            } catch (ExecutionException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        GrammarPlan shared = null;
        try {
            GrammarPlan plan = prepare(inputs);
            YangSchemaContext schema = plan.bind(inputs);
            if (plan.reusable()) shared = plan;
            return schema;
        } finally {
            try {
                synchronized (this) {
                    if (preparing.remove(key, pending) && shared != null && retained.containsAll(key)
                            && generation == YangStatementRegister.getInstance().getGeneration()) {
                        retainPlan(key, shared);
                    }
                }
            } finally {
                pending.complete(shared);
            }
        }
    }

    private GrammarPlan prepare(Map<String, DeclarationFile.Input> inputs) {
        synchronized (this) { grammarBuilds++; }
        DeclarationContext context = new DeclarationContext();
        inputs.forEach(context::addSource);
        return context.prepare();
    }

    // Files take priority. Plans use only remaining byte capacity and are
    // discarded when any contributing file leaves the repository.
    private void retainPlan(List<DeclarationFile> key, GrammarPlan plan) {
        long cost = plan.estimatedBytes();
        if (cost > maxBytes - bytes || maxEntries == 0) return;
        trimPlans(maxBytes - bytes - cost, maxEntries - 1);
        plans.put(key, plan);
        planBytes += cost;
    }

    private void trimPlans(long budget, int limit) {
        Iterator<GrammarPlan> oldest = plans.values().iterator();
        while (planBytes > budget || plans.size() > limit) {
            planBytes -= oldest.next().estimatedBytes();
            oldest.remove();
        }
    }

    // Bytes are newly allocated by the parser; no caller can mutate them.
    DeclarationFile.Input load(String source, byte[] input, long generation) throws YangParserException, IOException {
        return load(source, input, generation, false);
    }

    DeclarationFile.Input load(String source, byte[] input, long generation, boolean editable) throws YangParserException, IOException {
        if (source == null) throw new IllegalArgumentException("Missing source name");
        Key key = new Key(input, generation, editable);
        CompletableFuture<DeclarationFile> pending;
        boolean owner;
        synchronized (this) {
            DeclarationFile hit = files.get(key);
            if (hit != null) {
                hits++;
                return hit.newInput();
            }
            pending = loading.get(key);
            owner = pending == null;
            if (owner) {
                loads++;
                pending = new CompletableFuture<>();
                loading.put(key, pending);
            } else {
                joins++;
            }
        }
        // Neither parsing nor waiting (including completion callbacks) holds the cache lock.
        if (owner) {
            try {
                DeclarationFile.Input parsed = loader.parse(new ByteArrayInputStream(input), key.id, editable);
                DeclarationFile file = parsed.file();
                synchronized (this) {
                    if (loading.remove(key, pending) && generation == YangStatementRegister.getInstance().getGeneration()) {
                        retain(key, file);
                    }
                }
                pending.complete(file);
                return parsed;
            } catch (Throwable failure) {
                synchronized (this) {
                    loading.remove(key, pending);
                    failures++;
                }
                pending.completeExceptionally(failure);
            }
        }
        try {
            return pending.get().newInput();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while loading " + source);
        } catch (ExecutionException e) {
            Throwable failure = e.getCause();
            if (failure instanceof YangParserException) {
                YangParserException syntax = (YangParserException) failure;
                Position p = syntax.getPosition();
                String message = syntax.getDescription();
                throw new YangParserException(syntax.getSeverity(),
                        new Position(source, p == null ? new LineColumnLocation(0, 0) : p.getLocation()),
                        message == null ? null : message.replace(key.id, source));
            }
            if (failure instanceof SchemaCompilationException) {
                SchemaCompilationException invalid = (SchemaCompilationException) failure;
                throw new SchemaCompilationException(invalid.getReason(), invalid.getMessage().replace(key.id, source));
            }
            if (failure instanceof IOException) throw (IOException) failure;
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException(failure);
        }
    }

    private void retain(Key key, DeclarationFile file) {
        long cost = key.weight(file);
        if (maxEntries == 0 || cost > maxBytes) return;
        Iterator<Map.Entry<Key, DeclarationFile>> oldest = files.entrySet().iterator();
        while (files.size() >= maxEntries || bytes > maxBytes - cost) {
            Map.Entry<Key, DeclarationFile> victim = oldest.next();
            bytes -= victim.getKey().weight(victim.getValue());
            DeclarationFile removed = victim.getValue();
            oldest.remove();
            retained.remove(removed);
            plans.entrySet().removeIf(entry -> {
                if (!entry.getKey().contains(removed)) return false;
                planBytes -= entry.getValue().estimatedBytes();
                return true;
            });
            evictions++;
        }
        trimPlans(maxBytes - bytes - cost, maxEntries);
        files.put(key, file);
        retained.add(file);
        bytes += cost;
    }

    // This repository has exactly one format, charset and two parsing profiles.
    // Never key by a vendor-supplied module name or revision.
    private static final class Key {
        final long generation;
        final String id;
        final byte[] bytes;

        final boolean editable;

        Key(byte[] bytes, long generation, boolean editable) {
            this.editable = editable;
            this.bytes = bytes;
            this.generation = generation;
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
                id = "sha256:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        long weight(DeclarationFile file) { return 256L + bytes.length + file.estimatedBytes(); }

        @Override public int hashCode() { return 31 * (31 * id.hashCode() + Long.hashCode(generation)) + Boolean.hashCode(editable); }

        @Override public boolean equals(Object value) {
            if (value == this) return true;
            if (!(value instanceof Key)) return false;
            Key other = (Key) value;
            return editable == other.editable && generation == other.generation && bytes.length == other.bytes.length
                    && id.equals(other.id) && Arrays.equals(bytes, other.bytes);
        }
    }
}
