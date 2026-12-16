package org.yangcentral.yangkit.model.impl.readonly;

import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.*;

import java.util.*;

import static org.yangcentral.yangkit.base.YangBuiltinKeyword.*;

final class ImportView extends DescribedView implements Import {
    private final List<YangStatement> users = new ArrayList<>();
    private Set<YangStatement> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    ImportView(Declaration d, ModuleView owner) { super(d, owner); }
    public Prefix getPrefix() { return (Prefix) field(PREFIX); }
    public RevisionDate getRevisionDate() { return (RevisionDate) field(REVISIONDATE); }
    public Optional<MainModule> getImport() {
        RevisionDate date = getRevisionDate();
        return module().schema.getModule(getArgStr(), date == null ? null : date.getArgStr())
                .map(m -> (MainModule) m);
    }
    void record(YangStatement statement) {
        if (seen.add(statement)) users.add(statement);
    }
    void finish() { seen = null; }
    public List<YangStatement> getReferencedBy() { return Collections.unmodifiableList(users); }
    public void addReference(YangStatement statement) { throw readOnly(); }
    public void delReference(YangStatement statement) { throw readOnly(); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        result.add(getPrefix());
        if (getRevisionDate() != null) result.add(getRevisionDate());
        if (getDescription() != null) result.add(getDescription());
        if (getReference() != null) result.add(getReference());
        result.addAll(getUnknowns());
        return Collections.unmodifiableList(result);
    }
}

final class ExtensionView extends EntityView implements Extension {
    ExtensionView(Declaration d, ModuleView owner) { super(d, owner); }
    public Argument getArgument() { return (Argument) field(ARGUMENT); }
    public List<YangStatement> getEffectiveSubStatements() {
        List<YangStatement> result = new ArrayList<>();
        if (getArgument() != null) result.add(getArgument());
        appendMetadata(result);
        return Collections.unmodifiableList(result);
    }
}

final class UnknownView extends StatementView implements YangUnknown {
    UnknownView(Declaration d, StatementView owner) { super(d, owner); }
    public String getKeyword() { return declaration.extensionKeyword; }
    public Extension getExtension() {
        String name = getKeyword();
        ModuleView target = module().resolve(name, null);
        Extension extension = target.getExtension(name.substring(name.indexOf(':') + 1));
        if (extension == null) throw DeclarationContext.invalid("Unknown extension " + name);
        return extension;
    }
    public QName getYangKeyword() {
        ExtensionView extension = (ExtensionView) getExtension();
        return new QName(extension.module().binding.getUri(), extension.getArgStr());
    }
    public void setExtension(Extension extension) { throw readOnly(); }
}
