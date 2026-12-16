package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.model.api.stmt.Import;
import org.yangcentral.yangkit.model.api.stmt.MainModule;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

/**
 * Build-only correspondence. Record lexical parents before the grammar builder
 * synthesizes cases or rewrites statements. Never retain parser objects in views.
 */
final class SourceIndex {
    private final Map<YangStatement, Declaration> declarations = new IdentityHashMap<>();
    private final Map<YangStatement, YangStatement> parents = new IdentityHashMap<>();
    private final List<YangStatement> paths = new ArrayList<>();

    private final Map<String, String> origins = new HashMap<>();

    void bind(Declaration root, String source) {
        if (origins.put(root.position.getSource(), source) != null) {
            throw DeclarationContext.invalid("Duplicate module " + root.argument + " at " + source);
        }
    }

    Declaration definition(MainModule module) {
        Declaration cached = declarations.get(module);
        return cached == null ? Declaration.capture(module, this) : cached;
    }

    Map<String, String> origins() { return new HashMap<>(origins); }

    Position position(Position position) { return at(origins, position); }

    static Position at(Map<String, String> origins, Position position) {
        if (position == null || origins.isEmpty()) return position;
        String source = origins.get(position.getSource());
        return source == null ? position : new Position(source, position.getLocation());
    }

    void put(YangStatement source, Declaration d) {
        declarations.put(source, d);
        parents.put(source, source.getParentStatement());
        if (d.kind == AUGMENT || d.kind == DEVIATION || d.kind == REFINE || d.kind == UNIQUE || d.kind == KEY) {
            paths.add(source);
        }
    }

    // The ordinary parser registers type and XPath prefixes during grammar
    // building. Path targets are normally resolved in later phases we skip.
    void recordPathImports() {
        paths.forEach(source -> {
            Declaration d = declarations.get(source);
            for (String step : d.argument.split("[/\\s]+")) {
                int colon = step.indexOf(':');
                if (colon < 0) continue;
                Import link = source.getContext().getCurModule().getImportByPrefix(step.substring(0, colon));
                if (link != null) link.addReference(source);
            }
        });
    }

    StatementView locate(YangStatement source, Map<String, ModuleView> modules) {
        if (source instanceof MainModule) return modules.get(source.getArgStr());
        Declaration d = declarations.get(source);
        YangStatement parent = parents.get(source);
        if (d == null || parent == null) {
            throw DeclarationContext.unsupported("Unmapped source statement " + source.getElementPosition());
        }
        return locate(parent, modules).child(d);
    }
}
