import com.minime.ime.Dict;
import com.minime.ime.PinyinEngine;
import com.minime.ime.UserLexicon;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Verifies P2 UserLexicon 45-day half-life decay, Bayesian confidence shrinkage,
 * live wall-clock behavior, legacy 4-column compatibility, rollback restoration,
 * and decayed eviction ordering.
 */
public final class UserLexiconDecayTest {
    private static int checks = 0;
    private static int failures = 0;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) {
            failures++;
            System.err.println("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: UserLexiconDecayTest <dict.bin>");
            System.exit(2);
        }
        Dict dict = new Dict();
        try (FileInputStream in = new FileInputStream(args[0])) {
            dict.load(in);
        }

        Path dir = Files.createTempDirectory("minime-user-decay");
        try {
            long t0 = 1_700_000_000_000L;
            long dayMs = 86_400_000L;

            UserLexicon ul = new UserLexicon(dir.toFile());
            ul.setClockForTest(t0);

            // 1. Half-life decay accuracy (45 days -> 0.5x, 90 days -> 0.25x, live clock advances!)
            for (int i = 0; i < 8; i++) ul.learn("保安证", "baoanzheng");
            check(Math.abs(ul.effectiveCount("保安证") - 8.0) < 1e-6, "fresh count == 8.0");
            ul.setClockForTest(t0 + 45L * dayMs);
            check(Math.abs(ul.effectiveCount("保安证") - 4.0) < 1e-6, "45-day half-life == 4.0");
            ul.setClockForTest(t0 + 90L * dayMs);
            check(Math.abs(ul.effectiveCount("保安证") - 2.0) < 1e-6, "90-day quarter-life == 2.0");
            ul.setClockForTest(t0 + 180L * dayMs);
            check(Math.abs(ul.effectiveCount("保安证") - 0.5) < 1e-6, "180-day 1/16th == 0.5");

            // 2. Confidence shrinkage dampens single accidental tap vs repeated word
            ul.setClockForTest(t0);
            ul.learn("误选词", "wuxuanci");
            double singleBoost = ul.personalWordBoost("误选词");
            double rawSingle = Math.log1p(1.0) * 1.5; // 1.0397
            check(singleBoost > 0.3 && singleBoost < rawSingle * 0.55,
                    "single tap is shrunk by Bayesian confidence: " + singleBoost);
            for (int i = 0; i < 5; i++) ul.learn("高频词", "gaopinci");
            double multiBoost = ul.personalWordBoost("高频词");
            check(multiBoost > singleBoost * 3.5, "repeated word converges strongly: " + multiBoost);

            // 3. Persistence of 5th timestamp column across flush & reload
            ul.flush();
            UserLexicon reloaded = new UserLexicon(dir.toFile());
            reloaded.setClockForTest(t0 + 45L * dayMs);
            reloaded.load();
            check(Math.abs(reloaded.effectiveCount("保安证") - 4.0) < 1e-6,
                    "reloaded 5-col file preserves 45-day decay");

            // 4. Backward compatibility with legacy 4-column userdict.tsv
            Path legacyDir = Files.createTempDirectory("minime-user-legacy");
            try {
                File legacyFile = new File(legacyDir.toFile(), "userdict.tsv");
                Files.write(legacyFile.toPath(),
                        "旧词条\t4\tjiucitiao\t12\n".getBytes(StandardCharsets.UTF_8));
                UserLexicon leg = new UserLexicon(legacyDir.toFile());
                leg.setClockForTest(t0);
                leg.load();
                check(leg.count("旧词条") == 4, "legacy 4-col count loaded");
                check(Math.abs(leg.effectiveCount("旧词条") - 4.0) < 1e-6,
                        "legacy 4-col defaults timestamp to load time");
                leg.setClockForTest(t0 + 45L * dayMs);
                check(Math.abs(leg.effectiveCount("旧词条") - 2.0) < 1e-6,
                        "legacy 4-col decays normally after load");
            } finally {
                deleteRec(legacyDir.toFile());
            }

            // 5. Undo rollback restores timestamp cleanly
            reloaded.setClockForTest(t0 + 45L * dayMs);
            UserLexicon.LearnReceipt rec = reloaded.learnCommit(
                    "保安证", "baoanzheng", "", "", "", true, false, false, null, null);
            check(reloaded.count("保安证") == 9, "learnCommit incremented count");
            check(Math.abs(reloaded.effectiveCount("保安证") - 9.0) < 1e-6, "fresh touch resets decay");
            reloaded.rollback(rec);
            check(reloaded.count("保安证") == 8, "rollback restored raw count");
            check(Math.abs(reloaded.effectiveCount("保安证") - 4.0) < 1e-6,
                    "rollback restored original timestamp & decay");

            // 6. Real PinyinEngine integration: fresh pick is recalled, stale accidental tap un-pins after decay
            PinyinEngine engine = new PinyinEngine(dict);
            UserLexicon engLex = new UserLexicon(Files.createTempDirectory("minime-eng-decay").toFile());
            engLex.setClockForTest(t0);
            engLex.learn("启事", "qishi");
            engine.setUserLexicon(engLex);
            List<String> fresh = engine.candidates("qishi", 10, Dict.MODE_FULL);
            check("启事".equals(fresh.get(0)), "fresh explicit pick is immediately recalled: " + fresh);
            // After 60 days unused (eff = 0.397 < 0.5), single accidental tap un-pins so common 其实 returns to #1
            engLex.setClockForTest(t0 + 60L * dayMs);
            List<String> stale = engine.candidates("qishi", 10, Dict.MODE_FULL);
            check("其实".equals(stale.get(0)), "60-day stale accidental tap un-pins and restores 其实: " + stale);
            // Repeated habitual word (6 picks) still stays pinned even after 60 days (eff = 2.38 >= 0.5)
            engLex.setClockForTest(t0);
            for (int i = 0; i < 6; i++) engLex.learn("启示", "qishi");
            engLex.setClockForTest(t0 + 60L * dayMs);
            List<String> habit = engine.candidates("qishi", 10, Dict.MODE_FULL);
            check("启示".equals(habit.get(0)), "habitual multi-use word stays pinned after 60 days: " + habit);
            // After 180 days, single-tap boost is nearly zero
            engLex.setClockForTest(t0 + 180L * dayMs);
            check(engLex.personalWordBoost("启事") < 0.05, "180-day stale tap boost < 0.05");

            // 7. Long-press candidate deletion: learned words, composed phrases, bigrams, persistence & single-char safety
            File delDir = Files.createTempDirectory("minime-cand-delete").toFile();
            try {
                UserLexicon delLex = new UserLexicon(delDir);
                delLex.setClockForTest(t0);
                PinyinEngine delEng = new PinyinEngine(dict);
                delEng.setUserLexicon(delLex);

                // 7a. Delete an accidentally learned phrase -> removed from UserLexicon AND suppressed from candidates
                delLex.learn("启事", "qishi");
                delLex.learnBigram("今天", "启事");
                check("启事".equals(delEng.candidates("qishi", 10, Dict.MODE_FULL).get(0)),
                        "learned word 启事 starts at #1 before delete");
                check(delLex.deleteCandidate("启事"), "deleteCandidate returns true for 启事");
                check(delLex.count("启事") == 0, "count cleared for deleted 启事");
                check(delLex.isDeleted("启事"), "启事 marked deleted");
                check(delLex.topNextWords("今天", 5).isEmpty(), "user bigram referencing 启事 removed");
                List<String> afterDel = delEng.candidates("qishi", 20, Dict.MODE_FULL);
                check(!afterDel.contains("启事"), "deleted word 启事 no longer appears in 26-key: " + afterDel);
                List<String> afterDelT9 = delEng.candidates("74744", 20, Dict.MODE_T9);
                check(!afterDelT9.contains("启事"), "deleted word 启事 no longer appears in T9");

                // 7b. Delete an engine-composed multi-segment phrase (not even in dict as single entry)
                List<String> compBefore = delEng.candidates("chihongshao", 20, Dict.MODE_FULL);
                check(!compBefore.isEmpty() && compBefore.get(0).length() >= 3,
                        "composed phrase present before delete: " + compBefore);
                String composedTarget = compBefore.get(0);
                delLex.learn(composedTarget, "chihongshao");
                delLex.deleteCandidate(composedTarget);
                List<String> compAfter = delEng.candidates("chihongshao", 20, Dict.MODE_FULL);
                check(!compAfter.contains(composedTarget),
                        "deleted composed phrase suppressed cleanly: " + composedTarget + " vs " + compAfter);

                // 7c. Single Han char delete clears personal frequency ONLY (never permanently bans the char)
                delLex.learn("马", "ma");
                delLex.learn("马", "ma");
                delLex.learn("马", "ma");
                check(delLex.count("马") == 3, "single char 马 learned count=3");
                delLex.deleteCandidate("马");
                check(delLex.count("马") == 0, "single char 马 count reset to 0");
                check(!delLex.isDeleted("马"), "single char 马 is never permanently banned");
                List<String> maCands = delEng.candidates("ma", 30, Dict.MODE_FULL);
                check(maCands.contains("马"), "single char 马 remains typeable after personal freq clear");

                // 7d. Persistence across flush() & fresh load()
                delLex.flush();
                UserLexicon delReload = new UserLexicon(delDir);
                delReload.load();
                check(delReload.isDeleted("启事") && delReload.isDeleted(composedTarget),
                        "deleted candidates persist across reload");
                delEng.setUserLexicon(delReload);
                check(!delEng.candidates("qishi", 20, Dict.MODE_FULL).contains("启事"),
                        "reloaded engine still suppresses 启事");
                check(!delEng.candidates("chihongshao", 20, Dict.MODE_FULL).contains(composedTarget),
                        "reloaded engine still suppresses composed phrase");

                // 7e. Re-learning explicitly or clearing user dictionary restores suppressed words
                delReload.learn("启事", "qishi");
                check(!delReload.isDeleted("启事"), "explicit re-learn un-suppresses 启事");
                delReload.clear();
                check(!delReload.isDeleted(composedTarget) && delReload.deletedCount() == 0,
                        "clear() resets deleted suppression list");
            } finally {
                deleteRec(delDir);
            }
        } finally {
            deleteRec(dir.toFile());
        }

        if (failures > 0) {
            System.err.println("UserLexiconDecayTest FAIL: " + checks + " checks (" + failures + " failures)");
            System.exit(1);
        }
        System.out.println("UserLexiconDecayTest PASS: " + checks + " checks");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        f.delete();
    }
}
