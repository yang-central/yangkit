package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.impl.schema.AbsoluteSchemaPath;
import org.yangcentral.yangkit.model.impl.schema.DescendantSchemaPath;

import java.util.Arrays;
import java.util.EmptyStackException;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class SchemaPathSharingTest {
    @Test
    void additionsToParentOrChildDoNotChangeSnapshots() {
        QName root = new QName("urn:test", "root");
        QName a = new QName("urn:test", "a");
        QName b = new QName("urn:test", "b");
        AbsoluteSchemaPath parent = new AbsoluteSchemaPath();
        assertThrows(EmptyStackException.class, parent::getLast);
        parent.addStep(root);
        AbsoluteSchemaPath first = new AbsoluteSchemaPath(parent, a);
        AbsoluteSchemaPath second = new AbsoluteSchemaPath(parent, b);
        parent.addStep(b);
        first.addStep(b);
        second.getPath().clear();
        assertEquals(Arrays.asList(root, a, b), first.getPath());
        assertEquals(Arrays.asList(root, b), second.getPath());
        assertEquals(second, parent);
        assertEquals(second.hashCode(), parent.hashCode());
        assertEquals(Objects.hash(Arrays.asList(root, b)), second.hashCode());
        assertEquals(b, second.getLast());
        assertNotEquals(first, second);
        // Legacy equality only compares steps, including across absolute/descendant paths.
        DescendantSchemaPath relative = new DescendantSchemaPath(second.getPath(), null);
        assertEquals(second, relative);
        assertEquals(relative, second);
        assertEquals(relative.hashCode(), second.hashCode());
    }
}
