package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.base.YangElement;
import org.yangcentral.yangkit.model.api.stmt.MainModule;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;
import org.yangcentral.yangkit.register.YangStatementRegister;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Detached syntax for one UTF-8 YANG input. Positions use a content identifier,
 * never the path of the request that populated the repository.
 */
public final class DeclarationFile {
    private final String text;
    private final List<Declaration> roots;
    private final long weight;
    private final boolean editable;

    private DeclarationFile(String text, List<YangElement> elements, boolean editable) {
        this.editable = editable;
        this.text = text;
        List<Declaration> captured = new ArrayList<>();
        long estimate = 128L + 2L * text.length();
        boolean module = false;
        if (elements != null) {
            for (YangElement element : elements) {
                if (element instanceof YangStatement) {
                    if (!(element instanceof Module) || (!editable && !(element instanceof MainModule)) || module) {
                        throw DeclarationContext.unsupported("Expected a single supported module per YANG file");
                    }
                    module = true;
                }
                Declaration root = editable ? Declaration.syntax(element) : Declaration.capture(element, null);
                captured.add(root);
                estimate += weight(root);
            }
        }
        if (!module) throw DeclarationContext.invalid("Missing module");
        roots = Collections.unmodifiableList(captured);
        weight = estimate;
    }

    // Admission estimate, not an exact object graph size. Account separately
    // for input bytes in the repository and for compiled expressions here.
    private static long weight(Declaration d) {
        long bytes = 192L + (d.argument == null ? 0 : 2L * d.argument.length());
        if (d.xpath != null || d.regex != null) bytes += 1024L + 32L * d.argument.length();
        if (d.enumValues != null) bytes += 96L * d.children.size();
        for (Declaration child : d.children) bytes += weight(child);
        return bytes;
    }

    List<Declaration> roots() { return roots; }

    public long estimatedBytes() { return weight; }

    public Input newInput() { return new Input(this, null); }

    /** Per-request grammar input. Only its detached file may enter a shared future or cache. */
    public static final class Input {
        private final DeclarationFile file;
        private final List<YangElement> parsed;

        public Input(String text, List<YangElement> parsed, boolean editable) {
            this(new DeclarationFile(text, parsed, editable), parsed);
        }

        private Input(DeclarationFile file, List<YangElement> parsed) {
            this.file = file;
            this.parsed = parsed;
        }

        public DeclarationFile file() { return file; }
        public String text() { return file.text; }

        public List<YangElement> instantiate(String source) {
            if (!file.editable) throw new IllegalStateException("Expected editable syntax");
            return elements(source, null);
        }

        void attach(DeclarationContext target, String source, SourceIndex index) {
            if (file.editable) throw new IllegalStateException("Expected read-only declarations");
            List<YangElement> elements = elements(source, index);
            for (int i = 0; i < elements.size(); i++) {
                if (elements.get(i) instanceof MainModule) {
                    MainModule module = (MainModule) elements.get(i);
                    module.setOriginalString(file.text);
                    index.bind(file.roots.get(i), source, file);
                    target.addModule(module);
                }
            }
            target.getParseResult().put(source, elements);
        }

        private List<YangElement> elements(String source, SourceIndex index) {
            if (parsed != null) {
                // Only the parsing request owns these statements. Keep the original
                // tree and replace its neutral locations before grammar processing.
                for (int i = 0; i < parsed.size(); i++) {
                    localize(parsed.get(i), file.roots.get(i), source, index);
                }
                return parsed;
            }
            List<YangElement> result = new ArrayList<>(file.roots.size());
            for (Declaration root : file.roots) result.add(materialize(root, source, null, index));
            return result;
        }

        private static void localize(YangElement element, Declaration d, String source, SourceIndex index) {
            element.setElementPosition(new Position(source, d.position.getLocation()));
            if (!(element instanceof YangStatement)) return;
            YangStatement statement = (YangStatement) element;
            if (index != null) index.put(statement, d);
            List<YangElement> children = statement.getSubElements();
            for (int i = 0; i < children.size(); i++) localize(children.get(i), d.children.get(i), source, index);
        }
    }

    // The existing grammar builder mutates parser statements. Recreate its
    // temporary inputs, never share them or parse the text again on a hit.
    private static YangElement materialize(Declaration d, String source, YangStatement parent, SourceIndex index) {
        Position position = new Position(source, d.position.getLocation());
        if (d.isComment()) {
            YangElement comment = d.comment(position);
            if (parent != null) parent.addChild(comment);
            return comment;
        }
        YangStatementRegister registry = YangStatementRegister.getInstance();
        YangStatement statement = d.extensionKeyword == null
                ? registry.getYangStatementInstance(d.kind.getQName(), d.argument)
                : registry.getDefaultUnknownInstance(d.extensionKeyword, d.argument);
        if (statement == null) throw DeclarationContext.unsupported("Missing statement handler at " + position);
        statement.setElementPosition(position);
        if (parent != null) parent.addChild(statement);
        if (index != null) index.put(statement, d);
        for (Declaration child : d.children) materialize(child, source, statement, index);
        return statement;
    }
}
