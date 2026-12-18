package com.minime.ime;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Pure-Java multi-step editor undo stack and selection/cursor geometry helpers.
 *
 * Tracks MiniIME-initiated insertions, deletions, and replacements (up to 24 steps)
 * so pressing Undo multiple times cleanly rolls back N states even in Android apps
 * that ignore Ctrl+Z key events.
 */
public final class EditUndoStack {

    public static final int MAX_STEPS = 24;

    public static final class Step {
        /** Text removed from the editor by this edit (non-empty for delete/cut/replace). */
        public final String deleted;
        /** Text inserted into the editor by this edit (non-empty for insert/paste/replace). */
        public final String inserted;

        Step(String deleted, String inserted) {
            this.deleted = deleted == null ? "" : deleted;
            this.inserted = inserted == null ? "" : inserted;
        }
    }

    /** Result of a cursor/selection calculation in absolute document coordinates. */
    public static final class SelectionResult {
        public final int anchor;
        public final int start;
        public final int end;

        SelectionResult(int anchor, int start, int end) {
            this.anchor = anchor;
            this.start = start;
            this.end = end;
        }
    }

    private final Deque<Step> stack = new ArrayDeque<>();

    public void recordInsert(String inserted) {
        if (inserted == null || inserted.isEmpty()) return;
        push(new Step("", inserted));
    }

    public void recordDelete(String deleted) {
        if (deleted == null || deleted.isEmpty()) return;
        push(new Step(deleted, ""));
    }

    public void recordReplace(String deleted, String inserted) {
        String d = deleted == null ? "" : deleted;
        String ins = inserted == null ? "" : inserted;
        if (d.isEmpty() && ins.isEmpty()) return;
        push(new Step(d, ins));
    }

    private void push(Step step) {
        while (stack.size() >= MAX_STEPS) {
            stack.removeFirst();
        }
        stack.addLast(step);
    }

    public Step pop() {
        return stack.isEmpty() ? null : stack.removeLast();
    }

    public Step peek() {
        return stack.isEmpty() ? null : stack.peekLast();
    }

    public boolean isEmpty() {
        return stack.isEmpty();
    }

    public int size() {
        return stack.size();
    }

    public void clear() {
        stack.clear();
    }

    /**
     * Resolves the active moving end of a selection relative to {@code currentAnchor},
     * correctly handling host editors that normalize backward selections (start > end)
     * into (min, max) pairs.
     */
    public static int activeEnd(int startOffset, int selStart, int selEnd, int currentAnchor) {
        int absStart = startOffset + Math.max(0, selStart);
        int absEnd = startOffset + Math.max(0, selEnd);
        if (currentAnchor >= 0) {
            if (absStart == currentAnchor) return absEnd;
            if (absEnd == currentAnchor) return absStart;
        }
        return absEnd;
    }

    /**
     * Computes the new selection range after moving horizontally by {@code steps} code points.
     * When {@code selectOnMove} is true (or {@code currentAnchor >= 0}), anchors at the
     * starting cursor position and extends/shrinks the selection in the requested direction.
     */
    public static SelectionResult moveHorizontal(CharSequence text, int startOffset,
                                                 int selStart, int selEnd,
                                                 int currentAnchor, boolean selectOnMove,
                                                 int steps) {
        int len = text == null ? 0 : text.length();
        boolean selecting = selectOnMove || currentAnchor >= 0;
        int absActive = activeEnd(startOffset, selStart, selEnd, currentAnchor);
        int anchor = currentAnchor;
        if (selecting && anchor < 0) {
            anchor = startOffset + Math.max(0, Math.min(len, selStart));
            absActive = startOffset + Math.max(0, Math.min(len, selEnd));
        }
        int pos = Math.max(0, Math.min(len, absActive - startOffset));
        for (int i = 0; i < Math.abs(steps); i++) {
            if (steps < 0 && pos > 0) pos = Character.offsetByCodePoints(text, pos, -1);
            else if (steps > 0 && pos < len) pos = Character.offsetByCodePoints(text, pos, 1);
        }
        int target = startOffset + pos;
        if (selecting) {
            return new SelectionResult(anchor, anchor, target);
        }
        return new SelectionResult(-1, target, target);
    }

    /**
     * Computes the new selection range after moving vertically by {@code direction}
     * (-1 = up, +1 = down), preserving the column in code points.
     */
    public static SelectionResult moveVertical(String text, int startOffset,
                                               int selStart, int selEnd,
                                               int currentAnchor, boolean selectOnMove,
                                               int direction) {
        int len = text == null ? 0 : text.length();
        boolean selecting = selectOnMove || currentAnchor >= 0;
        int absActive = activeEnd(startOffset, selStart, selEnd, currentAnchor);
        int anchor = currentAnchor;
        if (selecting && anchor < 0) {
            anchor = startOffset + Math.max(0, Math.min(len, selStart));
            absActive = startOffset + Math.max(0, Math.min(len, selEnd));
        }
        int pos = Math.max(0, Math.min(len, absActive - startOffset));
        int lineStart = pos == 0 ? 0 : text.lastIndexOf('\n', pos - 1) + 1;
        int column = text.codePointCount(lineStart, pos);
        int targetStart, targetEnd;
        if (direction < 0) {
            targetEnd = Math.max(0, lineStart - 1);
            targetStart = lineStart == 0 ? 0 : text.lastIndexOf('\n', targetEnd - 1) + 1;
        } else {
            int nl = text.indexOf('\n', pos);
            targetStart = nl < 0 ? len : nl + 1;
            targetEnd = text.indexOf('\n', targetStart);
            if (targetEnd < 0) targetEnd = len;
        }
        int targetPos = text.offsetByCodePoints(targetStart,
                Math.min(column, text.codePointCount(targetStart, targetEnd)));
        int target = startOffset + targetPos;
        if (selecting) {
            return new SelectionResult(anchor, anchor, target);
        }
        return new SelectionResult(-1, target, target);
    }

    /**
     * Jumps to the start ({@code toEnd == false}) or end ({@code toEnd == true}) of the
     * current paragraph; if already at that paragraph boundary, jumps to document start/end.
     */
    public static SelectionResult jumpParagraph(String text, int startOffset,
                                                int selStart, int selEnd,
                                                int currentAnchor, boolean selectOnMove,
                                                boolean toEnd) {
        int len = text == null ? 0 : text.length();
        boolean selecting = selectOnMove || currentAnchor >= 0;
        int absActive = activeEnd(startOffset, selStart, selEnd, currentAnchor);
        int anchor = currentAnchor;
        if (selecting && anchor < 0) {
            anchor = startOffset + Math.max(0, Math.min(len, selStart));
            absActive = startOffset + Math.max(0, Math.min(len, selEnd));
        }
        int pos = Math.max(0, Math.min(len, absActive - startOffset));
        int targetPos;
        if (!toEnd) {
            int paraStart = pos == 0 ? 0 : text.lastIndexOf('\n', pos - 1) + 1;
            targetPos = (pos == paraStart && paraStart > 0) ? 0 : paraStart;
        } else {
            int nl = text.indexOf('\n', pos);
            int paraEnd = nl < 0 ? len : nl;
            targetPos = (pos == paraEnd && paraEnd < len) ? len : paraEnd;
        }
        int target = startOffset + targetPos;
        if (selecting) {
            return new SelectionResult(anchor, anchor, target);
        }
        return new SelectionResult(-1, target, target);
    }

    /** Plan-B instant undo window: only Space-committed T9 corrections within 2s restore on Backspace. */
    public static final long SPACE_CORRECTION_UNDO_WINDOW_MS = 2000L;

    /**
     * Decides whether tapping Backspace immediately after committing a candidate should
     * pull the word back into raw pinyin editing (Plan B):
     *   1) must be a 9-key auto-corrected candidate;
     *   2) must have been committed via the Space key (never explicit finger tap);
     *   3) must occur within {@link #SPACE_CORRECTION_UNDO_WINDOW_MS} (2 seconds).
     */
    public static boolean shouldRestoreOnBackspace(boolean wasCorrection, boolean viaSpace,
                                                   long committedAtMs, long nowMs) {
        if (!wasCorrection || !viaSpace || committedAtMs <= 0L) return false;
        long elapsed = nowMs - committedAtMs;
        return elapsed >= 0L && elapsed <= SPACE_CORRECTION_UNDO_WINDOW_MS;
    }

    /**
     * Formats the contextual edit-panel re-edit button label in plain Chinese,
     * showing the exact just-committed word (e.g. {@code 撤回重选「到手收入」}).
     */
    public static String formatReeditLabel(String committedWord) {
        if (committedWord == null) return "撤回重选";
        String clean = committedWord.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.isEmpty()) return "撤回重选";
        if (clean.length() > 4) clean = clean.substring(0, 4) + "…";
        return "撤回重选「" + clean + "」";
    }
}
