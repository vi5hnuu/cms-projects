package com.example.filesync.sync;

import static com.example.filesync.sync.SyncPlanner.Step.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.filesync.sync.SyncPlanner.Node;
import com.example.filesync.sync.SyncPlanner.Plan;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Article 308's runnable, case by case: the laptop and the server have drifted apart in seven ways. */
class SyncPlannerTest {
    final Map<String, Node> synced = Map.of(
            "f_91", new Node("/Projects/garden-plan.xlsx", "h-b5d1"), "f_93", new Node("/Projects/notes.txt", "h-11aa"),
            "f_94", new Node("/Projects/budget.ods", "h-22bb"), "f_95", new Node("/Projects/old-draft.txt", "h-33cc"),
            "f_96", new Node("/Projects/photo.jpg", "h-44dd"), "f_99", new Node("/Projects/readme.md", "h-55ee"));
    Map<String, Node> local, remote;
    SyncPlanner planner;

    @BeforeEach
    void drift() {
        local = new HashMap<>(synced);
        remote = new HashMap<>(synced);
        local.put("f_91", new Node("/Projects/garden-plan.xlsx", "h-c7e2"));         // laptop edited...
        remote.put("f_91", new Node("/Projects/garden-plan-2027.xlsx", "h-b5d1"));   // ...the phone renamed
        local.remove("f_93"); remote.put("f_93", new Node("/Projects/notes.txt", "h-11ab"));
        local.put("f_94", new Node("/Projects/budget.ods", "h-22bc")); remote.put("f_94", new Node("/Projects/budget.ods", "h-22bd"));
        local.remove("f_95"); remote.remove("f_95");
        local.put("f_96", new Node("/Projects/pond.jpg", "h-44dd")); remote.put("f_96", new Node("/Projects/garden.jpg", "h-44dd"));
        local.put("new1", new Node("/Projects/todo.md", "h-66ff"));
        remote.put("f_98", new Node("/Projects/TODO.md", "h-77aa"));
        planner = new SyncPlanner(synced, local, remote);
    }

    @Test
    void editHereAndRenameThereMergeFieldByField() {
        assertThat(planner.plan("f_91"))
                .isEqualTo(new Plan(MERGE_AND_UPLOAD, new Node("/Projects/garden-plan-2027.xlsx", "h-c7e2")));
    }

    @Test
    void anEditBeatsADeleteInBothDirections() {
        assertThat(planner.plan("f_93").step()).isEqualTo(KEEP_SERVER_EDIT);
        local.put("f_93", new Node("/Projects/notes.txt", "h-11ac"));   // mirror: edited here, deleted there
        remote.remove("f_93");
        assertThat(planner.plan("f_93").step()).isEqualTo(UPLOAD_AS_RESTORE);
    }

    @Test
    void onlyContentAgainstContentIsAConflict() {
        assertThat(planner.plan("f_94")).isEqualTo(new Plan(CONFLICTED_COPY, new Node("/Projects/budget.ods", "h-22bc")));
        assertThat(SyncPlanner.conflictedCopyName("/Projects/budget.ods", "laptop"))
                .isEqualTo("/Projects/budget (laptop's conflicted copy).ods");
    }

    @Test
    void twoRenamesFollowTheServerWithoutACopy() {
        assertThat(planner.plan("f_96")).isEqualTo(new Plan(FOLLOW_SERVER_NAME, new Node("/Projects/garden.jpg", "h-44dd")));
    }

    @Test
    void theSyncedTreeTellsDeletedHereFromCreatedThere() {
        assertThat(planner.plan("f_95").step()).isEqualTo(NOTHING);              // deleted on both
        assertThat(planner.plan("f_98").step()).isEqualTo(APPLY_SERVER_CHANGE);  // absent here, created there
        assertThat(planner.plan("new1").step()).isEqualTo(UPLOAD);              // created here, absent there
        assertThat(planner.plan("f_99").step()).isEqualTo(NOTHING);              // untouched

        // Without the synced tree, "on the server but not here" would be ambiguous: here it means deleted here.
        local.remove("f_99");
        assertThat(planner.plan("f_99").step()).isEqualTo(UPLOAD);   // upload the delete, don't download it back
    }

    @Test
    void theSameEditOnBothSidesIsNotAConflict() {
        remote.put("f_94", new Node("/Projects/budget.ods", "h-22bc"));
        assertThat(planner.plan("f_94").step()).isEqualTo(NOTHING);
    }

    @Test
    void newNamesAreComparedTheWayWindowsAndMacosCompareThem() {
        assertThat(planner.clashFreeName("new1")).contains("/Projects/todo (1).md");
        local.put("new2", new Node("/Projects/Café.txt", "h-88aa"));   // macOS-style NFD...
        remote.put("f_97", new Node("/Projects/CAFÉ.TXT", "h-99bb"));   // ...against NFC, other case
        assertThat(planner.clashFreeName("new2")).contains("/Projects/Café (1).txt");
        local.put("new3", new Node("/Projects/plan.md", "h-aaaa"));
        assertThat(planner.clashFreeName("new3")).isEmpty();
    }
}
