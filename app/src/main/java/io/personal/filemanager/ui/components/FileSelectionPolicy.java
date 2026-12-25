package io.personal.filemanager.ui.components;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** File selection is a set of exact visible file path identities, never list indices. */
public final class FileSelectionPolicy {
    private FileSelectionPolicy() {}

    public static Set<String> all(Collection<String> visible) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(visible));
    }

    public static Set<String> reconcile(Set<String> selected, Collection<String> visible) {
        LinkedHashSet<String> current = new LinkedHashSet<>(selected);
        current.retainAll(visible instanceof Set ? visible : new LinkedHashSet<>(visible));
        return Collections.unmodifiableSet(current);
    }

    public static Set<String> toggle(Set<String> selected, String path) {
        LinkedHashSet<String> result = new LinkedHashSet<>(selected);
        if (!result.remove(path)) result.add(path);
        return Collections.unmodifiableSet(result);
    }

    /** A stationary long press starts selection and is idempotent even on an already selected file. */
    public static Set<String> begin(Set<String> selected, String path, Collection<String> visible) {
        LinkedHashSet<String> result = new LinkedHashSet<>(reconcile(selected, visible));
        if (visible.contains(path)) result.add(path);
        return Collections.unmodifiableSet(result);
    }

    public static final class Tap {
        public final boolean handled;
        public final Set<String> paths;
        Tap(boolean handled, Set<String> paths) { this.handled = handled; this.paths = paths; }
    }

    /** Returns handled=true for a selection tap or an obsolete/nonvisible cell, never opens either. */
    public static Tap tap(Set<String> selected, String path, Collection<String> visible) {
        Set<String> valid = reconcile(selected, visible);
        if (!visible.contains(path)) return new Tap(true, valid);
        if (valid.isEmpty()) return new Tap(false, valid);
        return new Tap(true, toggle(valid, path));
    }

    public static Set<String> dragRange(List<String> orderedVisible, Set<String> base,
                                       int anchorIndex, int currentIndex, boolean selecting) {
        LinkedHashSet<String> result = new LinkedHashSet<>(reconcile(base, orderedVisible));
        if (anchorIndex < 0 || currentIndex < 0 ||
            anchorIndex >= orderedVisible.size() || currentIndex >= orderedVisible.size()) return Collections.unmodifiableSet(result);
        List<String> range = orderedVisible.subList(Math.min(anchorIndex, currentIndex), Math.max(anchorIndex, currentIndex) + 1);
        if (selecting) result.addAll(range); else result.removeAll(range);
        return Collections.unmodifiableSet(result);
    }
}
