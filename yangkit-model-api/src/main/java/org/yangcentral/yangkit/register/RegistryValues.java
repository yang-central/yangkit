package org.yangcentral.yangkit.register;

import org.yangcentral.yangkit.common.api.QName;

import java.util.AbstractCollection;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BiConsumer;

/** Live values view. All destructive Collection operations delegate to iterator.remove(). */
final class RegistryValues<T> extends AbstractCollection<T> {
    private final Map<QName, T> entries;
    private final BiConsumer<QName, T> unregister;

    RegistryValues(Map<QName, T> entries, BiConsumer<QName, T> unregister) {
        this.entries = entries;
        this.unregister = unregister;
    }

    @Override public int size() { return entries.size(); }

    @Override public Iterator<T> iterator() {
        Iterator<Map.Entry<QName, T>> source = entries.entrySet().iterator();
        return new Iterator<T>() {
            private Map.Entry<QName, T> current;

            @Override public boolean hasNext() { return source.hasNext(); }
            @Override public T next() {
                current = source.next();
                return current.getValue();
            }
            @Override public void remove() {
                if (current == null) throw new IllegalStateException();
                // A replacement installed since next() must survive a stale iterator.
                unregister.accept(current.getKey(), current.getValue());
                current = null;
            }
        };
    }
}
