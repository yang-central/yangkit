package org.yangcentral.yangkit.data.codec.proto;

import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import org.yangcentral.yangkit.data.codec.proto.convention.YangProtoConvention;
import org.yangcentral.yangkit.data.codec.proto.convention.YangProtoConventionRegistry;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages protobuf {@link Descriptors.Descriptor} objects for YANG schema nodes.
 *
 * <p>Instances are keyed by convention name. Use {@link #getInstance()} for the
 * default convention, or {@link #getInstance(String)} / {@link #getInstance(ProtoCodecMode)}
 * for a specific one.
 */
public class ProtoDescriptorManager {

    // Convention-keyed cache of manager instances
    private static final ConcurrentHashMap<String, ProtoDescriptorManager> INSTANCES =
            new ConcurrentHashMap<>();

    // Legacy per-mode fields kept for backward compatibility
    private static volatile ProtoDescriptorManager instanceSimple;
    private static volatile ProtoDescriptorManager instanceYgot;

    private final YangProtoConvention convention;
    /** @deprecated Use {@link #convention}. Kept for legacy bridge methods. */
    @Deprecated
    private final ProtoCodecMode mode;
    // A generated file contains the entire module. Protobuf descriptors have no
    // back-reference to the schema. Never key by Module.equals or a path string.
    private final ConcurrentHashMap<ModuleRef, Descriptors.FileDescriptor> cache = new ConcurrentHashMap<>();
    private final ReferenceQueue<Module> retired = new ReferenceQueue<>();

    private static final class ModuleRef extends WeakReference<Module> {
        private final int hash;
        ModuleRef(Module module, ReferenceQueue<Module> queue) {
            super(module, queue);
            hash = System.identityHashCode(module);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object obj) {
            if (this == obj) return true;
            Module module = get();
            return module != null && obj instanceof ModuleRef && module == ((ModuleRef) obj).get();
        }
    }

    private ProtoDescriptorManager(YangProtoConvention convention) {
        this.convention = convention;
        this.mode = "ygot".equals(convention.getName()) ? ProtoCodecMode.YGOT : ProtoCodecMode.SIMPLE;
    }

    // ── Singleton accessors ───────────────────────────────────────────────────

    /** Returns the manager for the registry default convention. */
    public static ProtoDescriptorManager getInstance() {
        return getInstance(YangProtoConventionRegistry.getDefault().getName());
    }

    /** Returns the manager for the given convention name. */
    public static ProtoDescriptorManager getInstance(String conventionName) {
        return INSTANCES.computeIfAbsent(conventionName, name -> {
            YangProtoConvention c = YangProtoConventionRegistry.get(name);
            if (c == null) throw new IllegalArgumentException(
                    "Convention '" + name + "' is not registered.");
            return new ProtoDescriptorManager(c);
        });
    }

    /** @deprecated Use {@link #getInstance(String)}. */
    @Deprecated
    public static ProtoDescriptorManager getInstance(ProtoCodecMode mode) {
        return getInstance(mode.name().toLowerCase());
    }

    // ── Main API ──────────────────────────────────────────────────────────────

    /** Returns the convention this manager uses. */
    public YangProtoConvention getConvention() { return convention; }

    /**
     * Returns the protobuf {@link Descriptors.Descriptor} for the given schema node,
     * creating and caching it if necessary.
     */
    public Descriptors.Descriptor getDescriptor(SchemaNode schemaNode) {
        if (schemaNode == null) return null;
        for (Reference<? extends Module> ref; (ref = retired.poll()) != null;) cache.remove(ref);

        // Follow the owning message path. A local type name can occur in many
        // branches, and a mounted child may be declared in a different module.
        Deque<SchemaNode> path = new ArrayDeque<>();
        SchemaNode root = schemaNode;
        for (SchemaNode node = schemaNode; node != null;) {
            if (!(node instanceof VirtualSchemaNode || node instanceof Choice || node instanceof Case)) {
                path.push(node);
            }
            root = node;
            SchemaNodeContainer parent = node.getParentSchemaNode();
            node = parent instanceof SchemaNode ? (SchemaNode) parent : null;
        }
        if (path.isEmpty()) return null;
        Module module = findModule(root);
        if (module == null) return null;
        Descriptors.FileDescriptor file = cache.computeIfAbsent(new ModuleRef(module, retired),
                ignored -> createFile(module));
        if (file == null) return null;

        SchemaNode owner = path.pop();
        Descriptors.Descriptor result = file.findMessageTypeByName(ProtoSchemaGenerator.messageName(owner));
        while (result != null && !path.isEmpty()) {
            SchemaNode child = path.pop();
            if (child instanceof Input || child instanceof Output) {
                result = result.findNestedTypeByName(ProtoSchemaGenerator.messageName(child));
            } else if (owner instanceof DataDefContainer && child instanceof DataNode) {
                String name = new ProtoFields((DataDefContainer) owner).name((DataNode) child);
                Descriptors.FieldDescriptor field = name == null ? null : result.findFieldByName(name);
                if (field == null || field.getJavaType() != Descriptors.FieldDescriptor.JavaType.MESSAGE) return null;
                result = field.getMessageType();
            } else {
                return null;
            }
            owner = child;
        }
        return result;
    }

    /** Clears all cached descriptors (useful for testing). */
    public void clearCache() { cache.clear(); }

    // ── Descriptor creation ───────────────────────────────────────────────────

    private Descriptors.FileDescriptor createFile(Module module) {
        try {
            DescriptorProtos.FileDescriptorProto file = new ProtoSchemaGenerator(convention)
                    .generateFileDescriptor(module);
            return Descriptors.FileDescriptor.buildFrom(file, convention.getDependencies());
        } catch (Exception e) {
            System.err.println("[ProtoDescriptorManager] Failed to create descriptor for "
                    + module.getArgStr() + ": " + e.getMessage());
            return null;
        }
    }

    // ── Module resolution ─────────────────────────────────────────────────────

    private static Module findModule(SchemaNode schemaNode) {
        try {
            Module m = schemaNode.getContext().getCurModule();
            if (m != null) return m.getMainModule();
        } catch (Exception ignored) {}
        try {
            String prefix = schemaNode.getIdentifier().getPrefix();
            if (prefix != null) {
                java.util.Optional<Module> opt =
                        schemaNode.getContext().getSchemaContext().getLatestModule(prefix);
                if (opt.isPresent()) return opt.get();
            }
        } catch (Exception ignored) {}
        try {
            SchemaNodeContainer parent = schemaNode.getParentSchemaNode();
            while (parent != null) {
                if (parent instanceof Module) return (Module) parent;
                if (parent instanceof SchemaNode) {
                    parent = ((SchemaNode) parent).getParentSchemaNode();
                } else break;
            }
        } catch (Exception ignored) {}
        return null;
    }
}
