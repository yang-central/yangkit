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

    private final Map<Declaration, DeclarationFile> files = new IdentityHashMap<>();

    DeclarationFile file(Declaration root) { return files.get(root); }

    boolean detached() { return !files.isEmpty(); }

    void bind(Declaration root, String source, DeclarationFile file) {
        files.put(root, file);
        if (origins.put(root.position.getSource(), source) != null) {
            throw DeclarationContext.unsupported("Expected one distinct main module per source");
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

    Address address(YangStatement source) {
        List<Declaration> steps = new ArrayList<>();
        while (!(source instanceof MainModule)) {
            Declaration declaration = declarations.get(source);
            YangStatement parent = parents.get(source);
            if (declaration == null || parent == null) {
                throw DeclarationContext.unsupported("Unmapped source statement " + source.getElementPosition());
            }
            steps.add(declaration);
            source = parent;
        }
        return new Address(source.getArgStr(), steps.toArray(new Declaration[0]));
    }

    static final class Address {
        private final String module;
        private final Declaration[] steps;

        Address(String module, Declaration[] steps) {
            this.module = module;
            this.steps = steps;
        }

        long weight() { return 64L + 8L * steps.length; }

        StatementView locate(Map<String, ModuleView> modules) {
            StatementView view = modules.get(module);
            for (int i = steps.length - 1; i >= 0; i--) view = view.child(steps[i]);
            return view;
        }
    }
}
