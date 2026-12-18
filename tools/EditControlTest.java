import com.minime.ime.EditUndoStack;

/**
 * Pure-Java unit tests for multi-step editor Undo (Ctrl+Z) and cursor/selection/paragraph
 * jump geometry (including the "今天北京下了初雪" select-on-move scenario under host
 * editors that normalize backward selections into [min, max]).
 */
public final class EditControlTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    private static String selectedSlice(String text, EditUndoStack.SelectionResult r) {
        int a = Math.min(r.start, r.end);
        int b = Math.max(r.start, r.end);
        return text.substring(a, b);
    }

    public static void main(String[] args) {
        // 1. Multi-step Undo (Ctrl+Z): insert N times -> undo N times rolls back N states
        EditUndoStack stack = new EditUndoStack();
        StringBuilder doc = new StringBuilder();
        String[] commits = {"今天", "北京", "下了", "初雪"};
        for (String w : commits) {
            doc.append(w);
            stack.recordInsert(w);
        }
        check("stack size == 4", stack.size() == 4, "size=" + stack.size());
        String[] expectedAfterUndo = {"今天北京下了", "今天北京", "今天", ""};
        for (int i = 0; i < expectedAfterUndo.length; i++) {
            EditUndoStack.Step s = stack.pop();
            check("pop step " + i, s != null && !s.inserted.isEmpty(), "step=" + s);
            doc.delete(doc.length() - s.inserted.length(), doc.length());
            check("after undo #" + (i + 1) + " == " + expectedAfterUndo[i],
                    expectedAfterUndo[i].equals(doc.toString()), "got=" + doc);
        }
        check("stack empty after 4 undos", stack.isEmpty(), "size=" + stack.size());

        // 2. Delete & Cut -> Undo restores exact text; Replace -> Undo restores replaced selection
        stack.recordDelete("北京");
        EditUndoStack.Step delStep = stack.pop();
        check("undo delete restores 北京", delStep != null && "北京".equals(delStep.deleted) && delStep.inserted.isEmpty(),
                "step=" + delStep);
        stack.recordReplace("初雪", "大雪");
        EditUndoStack.Step repStep = stack.pop();
        check("undo replace restores 初雪 over 大雪",
                repStep != null && "初雪".equals(repStep.deleted) && "大雪".equals(repStep.inserted),
                "step=" + repStep);

        // 3. Ring-buffer cap at MAX_STEPS (24)
        for (int i = 0; i < 40; i++) stack.recordInsert("w" + i);
        check("stack capped at MAX_STEPS", stack.size() == EditUndoStack.MAX_STEPS, "size=" + stack.size());
        check("newest step preserved", "w39".equals(stack.pop().inserted), "top mismatch");
        stack.clear();
        check("clear empties stack", stack.isEmpty(), "size=" + stack.size());

        // 4. Exact user scenario: "今天北京下了初雪", cursor after "了" (index 6)
        String sample = "今天北京下了初雪"; // indices: 0今 1天 2北 3京 4下 5了 6初 7雪
        // 4a. Default OFF (selectOnMove = false): only moves cursor, never selects
        int sStart = 6, sEnd = 6, anchor = -1;
        for (int i = 0; i < 2; i++) {
            EditUndoStack.SelectionResult r = EditUndoStack.moveHorizontal(
                    sample, 0, sStart, sEnd, anchor, false, -1);
            anchor = r.anchor;
            sStart = Math.min(r.start, r.end);
            sEnd = Math.max(r.start, r.end);
        }
        check("selectOnMove=false left 2 moves cursor only to 4",
                anchor == -1 && sStart == 4 && sEnd == 4,
                "anchor=" + anchor + " sel=[" + sStart + "," + sEnd + "]");

        // 4b. Enabled (selectOnMove = true): simulate host normalizing backward (6,5) -> (5,6)!
        sStart = 6; sEnd = 6; anchor = -1;
        String[] wantLeft = {"了", "下了", "京下了", "北京下了"};
        for (int tap = 0; tap < wantLeft.length; tap++) {
            EditUndoStack.SelectionResult r = EditUndoStack.moveHorizontal(
                    sample, 0, sStart, sEnd, anchor, true, -1);
            anchor = r.anchor;
            check("selectOnMove=true left " + (tap + 1) + " selects " + wantLeft[tap],
                    wantLeft[tap].equals(selectedSlice(sample, r)),
                    "got=" + selectedSlice(sample, r) + " r=[" + r.start + "," + r.end + "]");
            // Simulate Android host normalizing backward selection into [min, max]!
            sStart = Math.min(r.start, r.end);
            sEnd = Math.max(r.start, r.end);
        }
        // Pressing right 2 times shrinks "北京下了" back to "下了"
        for (int tap = 0; tap < 2; tap++) {
            EditUndoStack.SelectionResult r = EditUndoStack.moveHorizontal(
                    sample, 0, sStart, sEnd, anchor, true, 1);
            anchor = r.anchor;
            sStart = Math.min(r.start, r.end);
            sEnd = Math.max(r.start, r.end);
        }
        check("selectOnMove=true right 2 shrinks back to 下了",
                "下了".equals(sample.substring(sStart, sEnd)),
                "got=" + sample.substring(sStart, sEnd));

        // 4c. Selecting rightward from after "了" (index 6)
        sStart = 6; sEnd = 6; anchor = -1;
        EditUndoStack.SelectionResult r1 = EditUndoStack.moveHorizontal(sample, 0, sStart, sEnd, anchor, true, 1);
        check("right 1 selects 初", "初".equals(selectedSlice(sample, r1)), "got=" + selectedSlice(sample, r1));
        EditUndoStack.SelectionResult r2 = EditUndoStack.moveHorizontal(
                sample, 0, Math.min(r1.start, r1.end), Math.max(r1.start, r1.end), r1.anchor, true, 1);
        check("right 2 selects 初雪", "初雪".equals(selectedSlice(sample, r2)), "got=" + selectedSlice(sample, r2));

        // 5. Paragraph start (首) & paragraph end (尾) jumps on multi-line text
        String multi = "第一行内容\n今天北京下了初雪\n第三行";
        int curInLine2 = multi.indexOf('初'); // right after "了" in line 2
        EditUndoStack.SelectionResult pStart = EditUndoStack.jumpParagraph(multi, 0, curInLine2, curInLine2, -1, false, false);
        check("段首 jumps to line 2 start",
                pStart.start == multi.indexOf("今天") && pStart.end == pStart.start,
                "pos=" + pStart.start);
        EditUndoStack.SelectionResult pStart2 = EditUndoStack.jumpParagraph(multi, 0, pStart.start, pStart.end, -1, false, false);
        check("second 段首 jumps to doc start 0", pStart2.start == 0 && pStart2.end == 0, "pos=" + pStart2.start);
        EditUndoStack.SelectionResult pEnd = EditUndoStack.jumpParagraph(multi, 0, curInLine2, curInLine2, -1, false, true);
        check("段尾 jumps to line 2 end",
                pEnd.start == multi.indexOf("\n第三行") && pEnd.end == pEnd.start,
                "pos=" + pEnd.start);
        EditUndoStack.SelectionResult pStartSel = EditUndoStack.jumpParagraph(multi, 0, curInLine2, curInLine2, -1, true, false);
        check("段首 with selectOnMove=true selects 今天北京下了",
                "今天北京下了".equals(selectedSlice(multi, pStartSel)),
                "got=" + selectedSlice(multi, pStartSel));

        // 6. Vertical movement preserves column and selects when enabled
        EditUndoStack.SelectionResult up = EditUndoStack.moveVertical(multi, 0, curInLine2, curInLine2, -1, false, -1);
        check("up moves to end of shorter line 1", up.start == 5 && up.end == 5, "pos=" + up.start);
        EditUndoStack.SelectionResult downSel = EditUndoStack.moveVertical(multi, 0, curInLine2, curInLine2, -1, true, 1);
        check("down with selectOnMove=true selects to line 3",
                selectedSlice(multi, downSel).equals("初雪\n第三行"),
                "got=" + selectedSlice(multi, downSel));

        // 7. Emoji surrogate pair safety
        String withEmoji = "你好😊世界";
        EditUndoStack.SelectionResult eLeft = EditUndoStack.moveHorizontal(withEmoji, 0, 4, 4, -1, true, -1);
        check("surrogate emoji selected whole", "😊".equals(selectedSlice(withEmoji, eLeft)),
                "got=" + selectedSlice(withEmoji, eLeft));

        // 8. Plan B correction backspace undo window (Space-only + <=2000ms) & contextual reedit label
        check("Plan B: Space + T9 correction within 500ms restores",
                EditUndoStack.shouldRestoreOnBackspace(true, true, 10000L, 10500L), "expected true");
        check("Plan B: Space + T9 correction at exact 2000ms boundary restores",
                EditUndoStack.shouldRestoreOnBackspace(true, true, 10000L, 12000L), "expected true");
        check("Plan B: Space + T9 correction after 2001ms deletes normally",
                !EditUndoStack.shouldRestoreOnBackspace(true, true, 10000L, 12001L), "expected false");
        check("Plan B: Explicit finger tap on T9 correction NEVER restores on backspace",
                !EditUndoStack.shouldRestoreOnBackspace(true, false, 10000L, 10200L), "expected false");
        check("Plan B: Space on normal non-correction word NEVER restores on backspace",
                !EditUndoStack.shouldRestoreOnBackspace(false, true, 10000L, 10200L), "expected false");
        check("Plan B: Invalid/negative clock delta NEVER restores",
                !EditUndoStack.shouldRestoreOnBackspace(true, true, 10000L, 9999L)
                        && !EditUndoStack.shouldRestoreOnBackspace(true, true, 0L, 500L),
                "expected false");
        check("Reedit label shows exact short word",
                "撤回重选「到手收入」".equals(EditUndoStack.formatReeditLabel("到手收入")),
                "got=" + EditUndoStack.formatReeditLabel("到手收入"));
        check("Reedit label truncates long word cleanly",
                "撤回重选「今天天气…」".equals(EditUndoStack.formatReeditLabel("今天天气很好")),
                "got=" + EditUndoStack.formatReeditLabel("今天天气很好"));
        check("Reedit label handles blank gracefully",
                "撤回重选".equals(EditUndoStack.formatReeditLabel("  ")),
                "got=" + EditUndoStack.formatReeditLabel("  "));

        System.out.printf("EditControlTest %s: %d checks (%d failures)%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures);
        if (failures > 0) System.exit(1);
    }
}
