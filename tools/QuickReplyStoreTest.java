import com.minime.ime.QuickReplyStore;
import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * Self-test suite for MiniIME 1.41.0 QuickReplyStore:
 *   - First-launch starter phrases seeded cleanly
 *   - Deleting all phrases stays permanently empty across reload (starters never resurrect)
 *   - Add, deduplicate, multi-line / tab / backslash escaping round-trip
 *   - Update, togglePin ordering (pinned first), remove, max-100 cap, max-500-char clamp
 *   - Atomic temp-file write leaves zero lingering .tmp files
 */
public final class QuickReplyStoreTest {
    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + name);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("minime-quickreply").toFile();
        try {
            QuickReplyStore store = new QuickReplyStore(dir);
            store.load();
            List<QuickReplyStore.Entry> initial = store.entries();
            check("initial starter phrases >= 3", initial.size() >= 3);
            check("no lingering .tmp file", !new File(dir, "quick_replies.tsv.tmp").exists());

            // Add + deduplicate + multi-line / tab / backslash round-trip
            String special = "第一行\\路径\t带制表符\n第二行：收到，马上处理";
            QuickReplyStore.Entry added = store.add(special);
            check("add special phrase succeeds", added != null);
            check("containsText finds added phrase", store.containsText(special));
            check("duplicate add rejected", store.add(special) == null);
            check("blank add rejected", store.add("   \n\t  ") == null);

            // Pin ordering: pinned moves to index 0
            check("togglePin succeeds", store.togglePin(added.id));
            check("pinned item moves to #0", store.entries().get(0).id.equals(added.id));
            check("pinned flag true", store.entries().get(0).pinned);

            // Reload from disk preserves exact text, pin state, and ordering
            QuickReplyStore reloaded = new QuickReplyStore(dir);
            reloaded.load();
            check("reloaded #0 matches special text bit-for-bit",
                    special.equals(reloaded.entries().get(0).text));
            check("reloaded #0 retains pinned=true", reloaded.entries().get(0).pinned);

            // Update phrase
            check("update succeeds", reloaded.update(added.id, "更新后的快捷回复"));
            check("findById reflects updated text",
                    "更新后的快捷回复".equals(reloaded.findById(added.id).text));
            check("duplicate update rejected",
                    !reloaded.update(added.id, reloaded.entries().get(1).text));

            // Delete all entries -> reload must stay EMPTY (no starter resurrection)
            for (QuickReplyStore.Entry e : reloaded.entries()) {
                check("remove " + e.id, reloaded.remove(e.id));
            }
            check("empty after removing all", reloaded.entries().isEmpty());
            QuickReplyStore afterEmpty = new QuickReplyStore(dir);
            afterEmpty.load();
            check("starters do NOT resurrect after clearing all", afterEmpty.entries().isEmpty());

            // Max length (500) clamp & max count (100) cap
            StringBuilder longStr = new StringBuilder();
            for (int i = 0; i < 620; i++) longStr.append('哈');
            QuickReplyStore.Entry clamped = afterEmpty.add(longStr.toString());
            check("long phrase clamped to 500 chars", clamped != null && clamped.text.length() == 500);
            for (int i = 0; i < 115; i++) afterEmpty.add("自定义短句 #" + i);
            check("store capped at 100 entries", afterEmpty.entries().size() == 100);
            check("no lingering .tmp file after heavy writes",
                    !new File(dir, "quick_replies.tsv.tmp").exists());

            System.out.println("QuickReplyStoreTest PASS: " + checks + " checks");
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }
}
