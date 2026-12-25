package io.personal.filemanager.ui.components;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class FileSelectionPolicyTest {
    private static Set<String> set(String... xs) { return new LinkedHashSet<>(Arrays.asList(xs)); }
    private static List<String> list(String... xs) { return Arrays.asList(xs); }
    private static void test(boolean ok, String id) { if (!ok) throw new AssertionError(id); }
    private static void cases() {
        List<String> visible = list("/a", "/b", "/c");
        Set<String> initial = set();
        FileSelectionPolicy.Tap normal = FileSelectionPolicy.tap(initial, "/a", visible);
        test(!normal.handled && normal.paths.isEmpty(), "ordinary tap opens without selecting");
        Set<String> first = FileSelectionPolicy.begin(initial, "/a", visible);
        test(first.equals(set("/a")), "stationary first long press selects exactly one");
        test(FileSelectionPolicy.begin(first, "/a", visible).equals(first), "repeat hold is idempotent");
        FileSelectionPolicy.Tap next = FileSelectionPolicy.tap(first, "/b", visible);
        test(next.handled && next.paths.equals(set("/a","/b")), "add only tapped path");
        FileSelectionPolicy.Tap remove = FileSelectionPolicy.tap(next.paths, "/a", visible);
        test(remove.handled && remove.paths.equals(set("/b")), "remove only tapped path");
        FileSelectionPolicy.Tap last = FileSelectionPolicy.tap(remove.paths, "/b", visible);
        test(last.handled && last.paths.isEmpty(), "last selection clears mode");
        test(FileSelectionPolicy.tap(first, "/deleted", visible).handled, "stale cell cannot open");
        test(FileSelectionPolicy.reconcile(next.paths, list("/c","/b","/a")).equals(next.paths), "refresh reorder retains stable paths");
        test(FileSelectionPolicy.reconcile(next.paths, list("/a","/c")).equals(set("/a")), "authoritative deletion prunes only removed path");
        test(FileSelectionPolicy.reconcile(next.paths, list("/b")).equals(set("/b")), "filter prunes hidden path");
        test(FileSelectionPolicy.all(list("/b","/c","/b")).equals(set("/b","/c")), "select all current visible, no duplicate/stale");
        test(FileSelectionPolicy.begin(first, "/deleted", visible).equals(first), "stale long press ignored");
        List<String> order = list("/a","/c","/b","/d"); // actual grouped visual order
        test(FileSelectionPolicy.dragRange(order,set(),0,1,true).equals(set("/a","/c")), "actual visual order for range");
        test(FileSelectionPolicy.dragRange(order,set("/d"),0,2,true).equals(set("/a","/b","/c","/d")), "range adds from base");
        test(FileSelectionPolicy.dragRange(order,set("/d"),0,1,true).equals(set("/a","/c","/d")), "reverse drag shrinks from base");
        test(FileSelectionPolicy.dragRange(order,set("/a","/b","/c","/d"),0,1,false).equals(set("/b","/d")), "intentional drag from selected removes range");
        test(FileSelectionPolicy.dragRange(order,set("/stale","/a"),-1,2,true).equals(set("/a")), "invalid range cannot retain stale id");
    }
    @Test public void actualReducerTransitions() { cases(); }
    public static void main(String[] args) { cases(); System.out.println("FileSelectionPolicy: 17 real reducer assertions passed"); }
}
