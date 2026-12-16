package org.yangcentral.yangkit.parser;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationFile;
import org.yangcentral.yangkit.register.YangStatementRegister;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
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
        bytes = 0;
    }

    public synchronized Stats stats() {
        return new Stats(files.size(), loading.size(), bytes, hits, loads, joins, failures, evictions);
    }

    /** Point-in-time sizes and cumulative counters, preserved across clear(). */
    public static final class Stats {
        public final int entries, inFlight;
        public final long estimatedBytes, hits, loads, joins, failures, evictions;

        private Stats(int entries, int inFlight, long bytes, long hits, long loads, long joins,
                      long failures, long evictions) {
            this.entries = entries;
            this.inFlight = inFlight;
            this.estimatedBytes = bytes;
            this.hits = hits;
            this.loads = loads;
            this.joins = joins;
            this.failures = failures;
            this.evictions = evictions;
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
            oldest.remove();
            evictions++;
        }
        files.put(key, file);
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
