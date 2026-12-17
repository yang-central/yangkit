package org.yangcentral.yangkit.data.codec.proto;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.*;

import static org.yangcentral.yangkit.data.codec.proto.ProtoSchemaGenerator.toSnakeCase;

/** Per-message layout shared by descriptor generation and both codec directions. */
final class ProtoFields {
    // A null value reserves a SIMPLE slot previously allocated to an inactive node.
    final Map<String, DataNode> fields = new LinkedHashMap<>();
    private final Map<QName, String> names = new HashMap<>();

    ProtoFields(DataDefContainer parent) {
        // The original generator numbered keys first, then lexical fields and choice cases.
        // A uses or augment did not itself consume a slot.
        Map<QName, DataNode> declared = new LinkedHashMap<>();
        if (parent instanceof YangList) {
            Key key = ((YangList) parent).getKey();
            List<Leaf> keys = key == null ? null : key.getkeyNodes();
            if (keys != null) {
                for (Leaf leaf : keys) declared.put(leaf.getIdentifier(), leaf);
            }
        }
        collect(parent, declared);
        Map<QName, DataNode> active = new LinkedHashMap<>();
        Collection<DataNode> children = parent instanceof SchemaNodeContainer
                ? ((SchemaNodeContainer) parent).getDataNodeChildren() : declared.values();
        for (DataNode node : children) {
            if (supported(node) && node.isActive()) active.put(node.getIdentifier(), node);
        }
        for (DataNode node : declared.values()) {
            add(node, active.remove(node.getIdentifier()), false);
        }

        // Several extensions may contribute the same local name. Preserve a
        // historical field's plain name and qualify conflicting new fields.
        if (active.isEmpty()) return;
        List<DataNode> appended = new ArrayList<>(active.values());
        // Input file order must not change the wire numbers of augment fields.
        appended.sort(Comparator.comparing((DataNode n) -> n.getIdentifier().getNamespace().toString())
                .thenComparing(n -> n.getIdentifier().getLocalName()));
        Set<String> seen = new HashSet<>(fields.keySet());
        Set<String> conflicts = new HashSet<>();
        for (DataNode node : appended) {
            String plain = toSnakeCase(node.getIdentifier().getLocalName());
            if (!seen.add(plain)) conflicts.add(plain);
        }
        for (DataNode node : appended) {
            add(node, node, conflicts.contains(toSnakeCase(node.getIdentifier().getLocalName())));
        }
    }

    private static boolean supported(DataDefinition node) {
        return node instanceof Leaf || node instanceof LeafList || node instanceof Container
                || node instanceof YangList || node instanceof Anydata;
    }

    private static void collect(DataDefContainer parent, Map<QName, DataNode> declared) {
        List<DataDefinition> children = parent.getDataDefChildren();
        if (children == null) return;
        for (DataDefinition child : children) {
            if (child instanceof Choice) {
                for (Case variant : ((Choice) child).getCases()) collect(variant, declared);
            } else if (supported(child)) {
                declared.putIfAbsent(child.getIdentifier(), (DataNode) child);
            }
        }
    }

    private void add(DataNode node, DataNode active, boolean qualify) {
        QName id = node.getIdentifier();
        String plain = toSnakeCase(id.getLocalName());
        String name = plain;
        if (qualify || fields.containsKey(plain)) {
            // An imported grouping has a lexical module and an effective namespace.
            String module = node.getContext().getSchemaContext().getModule(id.getNamespace()).stream()
                    .map(m -> m.getArgStr()).findFirst().orElse(node.getContext().getCurModule().getArgStr());
            String base = plain + "__" + toSnakeCase(module).replace('.', '_');
            name = base;
            for (int suffix = 2; fields.containsKey(name); suffix++) name = base + "_" + suffix;
        }
        fields.put(name, active);
        if (active != null) names.put(id, name);
    }

    String name(DataNode node) { return names.get(node.getIdentifier()); }
}
