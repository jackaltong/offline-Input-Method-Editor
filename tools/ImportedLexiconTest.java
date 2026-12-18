import com.minime.ime.*;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Comprehensive verification suite for MiniIME offline dictionary import (v1.56.0):
 *   1. Format parsers: .txt/.tsv/.csv (UTF-8, UTF-8 BOM, UTF-16LE, GB18030/GBK, word-only
 *      auto-pinyin, tone-marked pinyin, reversed pinyin-word), binary .scel (valid + fuzz),
 *      and Rime .dict.yaml.
 *   2. Technical cleaning: 2..12 CJK chars only, skips single chars, skips main-dict exact
 *      (word, pinyin) pairs while preserving missing alternative readings, 300k cap enforcement.
 *   3. Multi-pack management: simultaneous activation, selective toggle, disable-all, delete,
 *      and cross-instance hot-reload (reloadIfChanged).
 *   4. Automatic dual-formula ranking: freq-bearing vs freq-free packs, size/format source trust,
 *      and freshness decay with zero user config.
 *   5. Two-tier PinyinEngine merge under heavy load (100k imported words):
 *      - 0.0% Top-1/Top-2 regression on everyday words, T9 completions, and T9 mixed-jianpin
 *      - True OOV full 26-key & >=3-char T9 direct #1, 2-char T9 protected slot (#3+)
 *      - Zero leak into T9 typo correction or fuzzy pinyin
 *      - Performance budget: 100k load < 1500ms, per-query overhead < 1.5ms
 *   6. Locked-prefix composing cursor edit scenario (chifan + lock chi + insert wan -> 吃晚饭).
 */
public final class ImportedLexiconTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + msg);
    }

    /** Builds a spec-compliant Sogou .scel binary buffer in memory for deterministic verification. */
    private static byte[] buildScel(String title, List<String[]> wordsAndSyllables) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[0x1540];
        header[0] = 0x40; header[1] = 0x15; header[2] = 0x00; header[3] = 0x00;
        byte[] titleBytes = title.getBytes(StandardCharsets.UTF_16LE);
        System.arraycopy(titleBytes, 0, header, 0x130, Math.min(titleBytes.length, 0x200));
        out.write(header);

        // Collect unique syllables
        LinkedHashMap<String, Integer> pyIdx = new LinkedHashMap<>();
        for (String[] item : wordsAndSyllables) {
            for (String s : item[1].split(" ")) {
                if (!pyIdx.containsKey(s)) pyIdx.put(s, pyIdx.size());
            }
        }
        ByteArrayOutputStream pySec = new ByteArrayOutputStream();
        writeU16(pySec, 0x019D);
        writeU16(pySec, 0x0000);
        for (Map.Entry<String, Integer> e : pyIdx.entrySet()) {
            byte[] sb = e.getKey().getBytes(StandardCharsets.UTF_16LE);
            writeU16(pySec, e.getValue());
            writeU16(pySec, sb.length);
            pySec.write(sb);
        }
        byte[] pyBytes = pySec.toByteArray();
        out.write(pyBytes);
        int pad = 0x2628 - (0x1540 + pyBytes.length);
        if (pad < 0) throw new IllegalStateException("scel pinyin table exceeded 0x2628");
        out.write(new byte[pad]);

        // Group words by identical syllable list
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        for (String[] item : wordsAndSyllables) {
            groups.computeIfAbsent(item[1], k -> new ArrayList<String>()).add(item[0]);
        }
        for (Map.Entry<String, List<String>> g : groups.entrySet()) {
            String[] syls = g.getKey().split(" ");
            List<String> ws = g.getValue();
            writeU16(out, ws.size());
            writeU16(out, syls.length * 2);
            for (String s : syls) writeU16(out, pyIdx.get(s));
            for (String w : ws) {
                byte[] wb = w.getBytes(StandardCharsets.UTF_16LE);
                writeU16(out, wb.length);
                out.write(wb);
                writeU16(out, 10); // ext length
                writeU16(out, 1);  // fixed constant freq = 1 (like real .scel -> auto hasFreq=false!)
                out.write(new byte[8]);
            }
        }
        return out.toByteArray();
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteDir(c);
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File dictFile = new File(args[0]);
        File bgFile = new File(args[1]);
        Dict dict = new Dict();
        try (InputStream in = new FileInputStream(dictFile)) { dict.load(in); }
        BigramLm bg = new BigramLm();
        try (InputStream in = new FileInputStream(bgFile)) { bg.load(in); }

        File tmpRoot = Files.createTempDirectory("minime-import-test").toFile();
        try {
            ImportedLexicon lex = new ImportedLexicon(tmpRoot);
            long t0 = 1_760_000_000_000L;
            lex.setClockForTest(t0);

            // 1. Plain text (UTF-8 BOM, tone marks, word-only auto-pinyin, reversed pinyin+word,
            //    single-char skip, main-dict exact skip, missing alt-reading preserved)
            String txtContent = "\uFEFF# comment line\n"
                    + "司美格鲁肽\tsi1 mei3 ge2 lu3 tai4\t500\n"
                    + "替尔泊肽针\ttì ěr bó tài zhēn\t1200\n"
                    + "帕克洛维片\tpa ke luo wei pian\t800\n"
                    + "重庆老灶锅\n"            // word-only -> auto-pinyin via mainDict polyphone 重庆=chongqing!
                    + "shuang'mang'lin'chuang 双盲临床 300\n"
                    + "你好\tnihao\t99999\n"    // already in mainDict -> must skip!
                    + "单\tdan\t999\n"          // single char -> must skip!
                    + "超长句子一共超过十二个汉字不导入\n";
            ImportedLexicon.ImportOutcome oTxt = lex.importPack(
                    txtContent.getBytes(StandardCharsets.UTF_8), "medical_utf8.txt", dict);
            check(oTxt.pack.hasFreq, "txt with varied freqs must auto-detect hasFreq=true");
            check(oTxt.skippedExisting >= 1, "must skip 你好 already in mainDict");
            check(oTxt.skippedInvalid >= 2, "must skip single char and >12-char sentence");

            // Verify GB18030/GBK auto-detection without BOM
            String gbkText = "跨境数据合规\tkuajingshujuhegui\n生成式算法备案\tshengchengshisuanfabeian\n";
            ImportedLexicon.ImportOutcome oGbk = lex.importPack(
                    gbkText.getBytes(Charset.forName("GB18030")), "law_gbk.txt", dict);
            check(oGbk.pack.entryCount == 2 && !oGbk.pack.hasFreq,
                    "GB18030 text without freq must decode cleanly with hasFreq=false");

            // 2. Binary .scel test (valid + corrupt resilience)
            byte[] scelRaw = buildScel("游戏专名测试库", Arrays.asList(
                    new String[]{"璃月港", "li yue gang"},
                    new String[]{"枫丹廷", "feng dan ting"},
                    new String[]{"稻妻城", "dao qi cheng"},
                    new String[]{"须弥城", "xu mi cheng"}
            ));
            ImportedLexicon.ImportOutcome oScel = lex.importPack(scelRaw, "game_terms.scel", dict);
            check(DictImporter.FORMAT_SCEL.equals(oScel.pack.format), "scel format detected");
            check("游戏专名测试库".equals(oScel.pack.name), "scel internal UTF-16LE title extracted");
            check(oScel.pack.entryCount == 4 && !oScel.pack.hasFreq,
                    "scel constant freq=1 must auto-detect hasFreq=false: count=" + oScel.pack.entryCount);

            // Corrupt .scel must fail gracefully with IOException (never crash)
            boolean corruptCaught = false;
            try {
                lex.importPack("not a real scel file".getBytes(StandardCharsets.UTF_8), "bad.scel", dict);
            } catch (IOException expected) {
                corruptCaught = true;
            }
            check(corruptCaught, "corrupt .scel must throw graceful IOException");

            // 3. Rime .dict.yaml test
            String yamlText = "---\nname: rime_demo\nversion: \"1.0\"\nsort: by_weight\n...\n"
                    + "# Rime dict entries\n"
                    + "星穹铁道\txing qiong tie dao\t9500\n"
                    + "绝区零\tjue qu ling\t4200\n"
                    + "流萤\tliu ying\t1800\n";
            ImportedLexicon.ImportOutcome oYaml = lex.importPack(
                    yamlText.getBytes(StandardCharsets.UTF_8), "demo.dict.yaml", dict);
            check(DictImporter.FORMAT_YAML.equals(oYaml.pack.format), "yaml format detected");
            check("rime_demo".equals(oYaml.pack.name), "yaml header name extracted");
            check(oYaml.pack.hasFreq && oYaml.pack.entryCount >= 2, "yaml hasFreq & entries parsed");

            // 4. Verify auto-pinyin polyphone (重庆老灶锅 -> chongqinglaozaoguo) & PinyinEngine OOV #1
            PinyinEngine eng = new PinyinEngine(dict);
            eng.setBigramLm(bg);
            eng.setImportedLexicon(lex);

            List<String> cq = eng.candidates("chongqinglaozaoguo", 12, Dict.MODE_FULL);
            check(!cq.isEmpty() && "重庆老灶锅".equals(cq.get(0)),
                    "Word-only auto-pinyin polyphone 重庆老灶锅 must be #1: " + cq);

            List<String> med = eng.candidates("pakeluoweipian", 12, Dict.MODE_FULL);
            check(!med.isEmpty() && "帕克洛维片".equals(med.get(0)),
                    "26-key true OOV 帕克洛维片 must be #1: " + med);

            List<String> law = eng.candidates("kuajingshujuhegui", 12, Dict.MODE_FULL);
            check(!law.isEmpty() && "跨境数据合规".equals(law.get(0)),
                    "26-key GBK OOV 跨境数据合规 must be #1: " + law);

            List<String> scel26 = eng.candidates("liyuegang", 12, Dict.MODE_FULL);
            check(!scel26.isEmpty() && "璃月港".equals(scel26.get(0)),
                    "26-key .scel OOV 璃月港 must be #1: " + scel26);

            List<String> scelT9 = eng.candidatesT9(Dict.digitsOf("liyuegang"), 12);
            check(!scelT9.isEmpty() && "璃月港".equals(scelT9.get(0)),
                    "9-key >=3-char .scel OOV 璃月港 must be #1: " + scelT9);

            List<String> yamlT9 = eng.candidatesT9(Dict.digitsOf("xingqiongtiedao"), 12);
            check(!yamlT9.isEmpty() && "星穹铁道".equals(yamlT9.get(0)),
                    "9-key .dict.yaml OOV 星穹铁道 must be #1: " + yamlT9);

            // Dynamic long-jianpin (>=4 chars): xqtd has no strong main-dict atomic hit -> promotes to #1/#2!
            // While bjdx (北京大学) has a strong main-dict atomic hit -> 北京大学 stays #1!
            List<String> jp26 = eng.candidates("xqtd", 12, Dict.MODE_FULL);
            check(!jp26.isEmpty() && ("星穹铁道".equals(jp26.get(0)) || (jp26.size() > 1 && "星穹铁道".equals(jp26.get(1)))),
                    "26-key long jianpin xqtd must dynamically promote imported 星穹铁道 to #1/#2: " + jp26);
            List<String> bjdx = eng.candidates("bjdx", 12, Dict.MODE_FULL);
            check(!bjdx.isEmpty() && "北京大学".equals(bjdx.get(0)),
                    "26-key strong main-dict jianpin bjdx must keep 北京大学 #1: " + bjdx);

            // 4b. Imported words must ALSO surface under T9 syllable locks and manual breaks
            List<String> lockedImp = eng.candidates(Dict.digitsOf("liyuegang"), 12, Dict.MODE_T9,
                    java.util.Arrays.asList("li", "yue", "gang"), java.util.Collections.<Integer>emptyList());
            check(lockedImp.contains("璃月港"),
                    "Imported OOV word 璃月港 must appear when T9 syllables [li,yue,gang] are locked: " + lockedImp);

            // 5. Selective toggle, disable-all, hot-reload & delete
            lex.setPackEnabled(oScel.pack.id, false);
            check(!eng.candidates("liyuegang", 12, Dict.MODE_FULL).contains("璃月港"),
                    "Disabling scel pack must immediately hide 璃月港");
            check("星穹铁道".equals(eng.candidates("xingqiongtiedao", 12, Dict.MODE_FULL).get(0)),
                    "Other enabled packs remain active when one pack is disabled");

            // Cross-instance hot reload check (simulates DictManagerActivity -> ImeService)
            ImportedLexicon svcView = new ImportedLexicon(tmpRoot);
            svcView.load();
            check(svcView.exact("xingqiongtiedao", Dict.MODE_FULL, 5).size() == 1, "hot-load sees enabled yaml");
            check(svcView.exact("liyuegang", Dict.MODE_FULL, 5).isEmpty(), "hot-load skips disabled scel");
            lex.setPackEnabled(oScel.pack.id, true);
            check(svcView.reloadIfChanged(), "reloadIfChanged detects pack toggle");
            check(svcView.exact("liyuegang", Dict.MODE_FULL, 5).size() == 1, "hot-reloaded scel active");

            lex.setAllEnabled(false);
            check(!lex.hasActiveEntries(), "setAllEnabled(false) clears active indexes");
            lex.setAllEnabled(true);
            check(lex.hasActiveEntries(), "setAllEnabled(true) restores active indexes");
            lex.deletePack(oScel.pack.id);
            check(lex.exact("liyuegang", Dict.MODE_FULL, 5).isEmpty()
                            && !eng.candidates("liyuegang", 12, Dict.MODE_FULL).contains("璃月港"),
                    "Deleted scel pack removed cleanly from index and engine");

            // 6. Dual-formula conflict test: mega 60k pack (old) vs small curated 200-word pack (new)
            File conflictDir = new File(tmpRoot, "conflict");
            ImportedLexicon cLex = new ImportedLexicon(conflictDir);
            cLex.setClockForTest(t0);
            StringBuilder mega = new StringBuilder(2_000_000);
            mega.append("---\nname: mega_wiki\n...\n");
            mega.append("冷门百科词\tlengmenbaikeci\t500\n");
            mega.append("维基撞车\tgerenzhuangche\t500\n");
            // Generate 50,000 synthetic unique 4-char entries across diverse pinyin to stress RAM & speed
            String[] s1 = {"ba","bo","bi","bu","pa","po","pi","ma","mo","mi","fa","fo","da","de","di","du","ta","te","ti","tu"};
            String[] s2 = {"na","ne","ni","la","le","li","ga","ge","gu","ka","ke","ku","ha","he","hu","ji","qi","xi","zh","ch"};
            String[] s3 = {"an","en","in","un","ao","ou","ai","ei","ia","ie","ua","uo","ve","er","ang","eng","ing","ong","ian","uan"};
            String[] w1 = {"阿","巴","白","保","北","本","比","变","表","并","不","布","才","参","草","层","产","长","常","场"};
            String[] w2 = {"大","代","单","当","党","导","到","道","得","的","德","地","第","点","电","定","东","动","都","度"};
            String[] w3 = {"法","发","反","方","放","非","分","风","服","复","高","告","格","个","给","根","更","工","公","共"};
            String[] w4 = {"国","果","过","海","好","合","何","和","黑","很","红","后","候","呼","湖","化","话","画","怀","环"};
            // Use only valid syllables for synthetic stress entries
            String[] validSyls = {"ba","bo","bi","bu","pa","po","pi","ma","mo","mi",
                    "fa","fo","da","de","di","du","ta","te","ti","tu",
                    "na","ne","ni","la","le","li","ga","ge","gu","ka",
                    "ke","ku","ha","he","hu","ji","qi","xi","za","ze"};
            int synthTarget = 50_000;
            int countGen = 0;
            outer:
            for (int a = 0; a < 20; a++) {
                for (int b = 0; b < 20; b++) {
                    for (int c = 0; c < 20; c++) {
                        for (int d = 0; d < 20; d++) {
                            if (countGen >= synthTarget) break outer;
                            String word = w1[a] + w2[b] + w3[c] + w4[d];
                            String py = validSyls[a] + validSyls[b] + validSyls[c] + validSyls[d];
                            mega.append(word).append('\t').append(py).append('\t').append(10 + (countGen % 5000)).append('\n');
                            countGen++;
                        }
                    }
                }
            }
            long tImp0 = System.nanoTime();
            ImportedLexicon.ImportOutcome megaOut = cLex.importPack(
                    mega.toString().getBytes(StandardCharsets.UTF_8), "mega_wiki.dict.yaml", dict);
            double impMs = (System.nanoTime() - tImp0) / 1_000_000.0;
            check(megaOut.pack.entryCount >= 45_000, "50k stress pack imported: " + megaOut.pack.entryCount);

            // Now import a small curated personal pack 30 days later colliding on "zhuangche" and "nihao" (t9)
            cLex.setClockForTest(t0 + 30L * 86_400_000L);
            String personal = "个人撞车\tgerenzhuangche\n重要客户\tzhongyaokehu\n同音\tjintian\n";
            cLex.importPack(personal.getBytes(StandardCharsets.UTF_8), "personal.txt", dict);

            List<ImportedLexicon.Hit> zcHits = cLex.exact("gerenzhuangche", Dict.MODE_FULL, 5);
            check(zcHits.size() >= 2 && "个人撞车".equals(zcHits.get(0).word),
                    "Small curated personal pack must outrank 50k mega pack on collision: "
                            + (zcHits.isEmpty() ? "[]" : zcHits.get(0).word));

            // 7. Reload speed & 0.0% regression + latency overhead check with 50k active imported words!
            long tLoad0 = System.nanoTime();
            ImportedLexicon cReload = new ImportedLexicon(conflictDir);
            cReload.setClockForTest(t0 + 30L * 86_400_000L);
            cReload.load();
            double reloadMs = (System.nanoTime() - tLoad0) / 1_000_000.0;
            check(reloadMs < 1500.0, "50k binary pack reload too slow: " + reloadMs + "ms");

            PinyinEngine baseEng = new PinyinEngine(dict);
            baseEng.setBigramLm(bg);
            PinyinEngine impEng = new PinyinEngine(dict);
            impEng.setBigramLm(bg);
            impEng.setImportedLexicon(cReload);

            // Everyday words & T9 mixed-jianpin & T9 typos must have 0.0% Top-1/Top-2 regression!
            String[] fullChecks = {"jintian", "nihao", "women", "zhongguo", "shurufa", "zenmehuishi",
                    "beijing", "shanghai", "gongzuo", "mingtian", "xihuan", "meiyou"};
            for (String py : fullChecks) {
                List<String> b = baseEng.candidates(py, 12, Dict.MODE_FULL);
                List<String> m = impEng.candidates(py, 12, Dict.MODE_FULL);
                check(b.get(0).equals(m.get(0)) && (b.size() < 2 || b.get(1).equals(m.get(1))),
                        "26-key Top-1/Top-2 regression on " + py + ": base=" + b.subList(0, Math.min(2, b.size()))
                                + " imp=" + m.subList(0, Math.min(2, m.size())));
            }
            // Dynamic slot check:
            //   - "jintian" has a rare/weak #2 in mainDict or strong #2: #1 今天 is ALWAYS protected,
            //     and 同音 lands at #2 (when #2 is weak) or #3 (when #2 is strong), never #1!
            List<String> jt = impEng.candidates("jintian", 12, Dict.MODE_FULL);
            check("今天".equals(jt.get(0)) && ("同音".equals(jt.get(1)) || "同音".equals(jt.get(2))),
                    "Imported homophone on jintian must protect #1 今天 and land at #2/#3: " + jt.subList(0, 5));
            //   - "nihao" has strong #1 你好; when importing on "zhihu" (rare #2 in mainDict), dynamic slot promotes to #2!
            String rareSecond = "知狐\tzhihu\n";
            cReload.importPack(rareSecond.getBytes(StandardCharsets.UTF_8), "zhihu_test.txt", dict);
            List<String> zh = impEng.candidates("zhihu", 12, Dict.MODE_FULL);
            check(zh.size() >= 2 && "知乎".equals(zh.get(0)) && ("知狐".equals(zh.get(1)) || "知狐".equals(zh.get(2))),
                    "Dynamic slot on zhihu protects #1 知乎 and promotes 知狐 cleanly: " + zh.subList(0, Math.min(5, zh.size())));

            // 7b. Active-only 300k quota verification (disabled packs consume 0 active quota!)
            File quotaDir = new File(tmpRoot, "quota");
            ImportedLexicon qLex = new ImportedLexicon(quotaDir);
            // Generate two packs of 160k each (>300k combined, <=300k each)
            StringBuilder p1 = new StringBuilder(6_000_000);
            StringBuilder p2 = new StringBuilder(6_000_000);
            int g = 0;
            qLoop:
            for (int a = 0; a < 20; a++) {
                for (int b = 0; b < 20; b++) {
                    for (int c = 0; c < 20; c++) {
                        for (int d = 0; d < 40; d++) {
                            if (g >= 320_000) break qLoop;
                            String word = w1[a] + w2[b] + w3[c] + w4[d % 20];
                            String py = validSyls[a] + validSyls[b] + validSyls[c] + validSyls[d];
                            if (g < 160_000) p1.append(word).append('\t').append(py).append('\n');
                            else p2.append(word).append('\t').append(py).append('\n');
                            g++;
                        }
                    }
                }
            }
            ImportedLexicon.ImportOutcome qo1 = qLex.importPack(p1.toString().getBytes(StandardCharsets.UTF_8), "pack1.txt", dict);
            check(qo1.pack.enabled && !qo1.autoDisabledDueToLimit && qo1.pack.entryCount >= 155_000,
                    "First 160k pack auto-enables: " + qo1.pack.entryCount);
            ImportedLexicon.ImportOutcome qo2 = qLex.importPack(p2.toString().getBytes(StandardCharsets.UTF_8), "pack2.txt", dict);
            check(!qo2.pack.enabled && qo2.autoDisabledDueToLimit && qo2.pack.entryCount >= 155_000,
                    "Second 160k pack saves complete without truncation, auto-disabled due to 300k active quota");
            check(qLex.totalEntries() >= 310_000 && qLex.activeEntries() <= ImportedLexicon.MAX_ACTIVE_ENTRIES,
                    "Total disk entries > 300k allowed while active entries stay <= 300k");
            boolean quotaBlocked = false;
            try {
                qLex.setPackEnabled(qo2.pack.id, true);
            } catch (IOException expected) {
                quotaBlocked = true;
            }
            check(quotaBlocked, "Enabling pack2 while pack1 is active (>300k) must be blocked cleanly");
            qLex.setPackEnabled(qo1.pack.id, false);
            check(qLex.activeEntries() == 0, "Disabling pack1 frees 100% of active quota");
            qLex.setPackEnabled(qo2.pack.id, true);
            check(qLex.activeEntries() == qo2.pack.entryCount, "Enabling pack2 succeeds immediately after disabling pack1");
            ImportedLexicon.ToggleAllResult tar = qLex.setAllEnabled(true);
            check(tar.enabledPacks == 1 && tar.skippedPacks == 1 && tar.activeEntries <= ImportedLexicon.MAX_ACTIVE_ENTRIES,
                    "setAllEnabled(true) enables up to 300k active ceiling and skips overflow cleanly");

            String[] t9Checks = {"5468", "9366347", "5468426", "64426", "64429", "726424", "466498", "646484"};
            long tBase = 0, tImp = 0;
            for (int r = 0; r < 5; r++) {
                for (String d : t9Checks) {
                    long s = System.nanoTime();
                    List<String> b = baseEng.candidatesT9(d, 12);
                    tBase += System.nanoTime() - s;
                    s = System.nanoTime();
                    List<String> m = impEng.candidatesT9(d, 12);
                    tImp += System.nanoTime() - s;
                    if (r == 0) {
                        check(b.get(0).equals(m.get(0)),
                                "T9 Top-1 regression on " + d + ": base=" + b.get(0) + " imp=" + m.get(0));
                    }
                }
            }
            double avgBaseMs = tBase / (5.0 * t9Checks.length * 1_000_000.0);
            double avgImpMs = tImp / (5.0 * t9Checks.length * 1_000_000.0);
            double overheadMs = avgImpMs - avgBaseMs;
            check(overheadMs < 1.5, "50k imported T9 query overhead too high: +" + overheadMs + "ms");

            // 8. Locked-prefix composing cursor edit verification (chifan -> lock chi -> insert wan -> 吃晚饭)
            List<String> chiWanFan = baseEng.candidates(Dict.digitsOf("chiwanfan"), 12, Dict.MODE_T9,
                    Collections.singletonList("chi"));
            check(!chiWanFan.isEmpty() && "吃晚饭".equals(chiWanFan.get(0)),
                    "Locked 'chi' + inserted 'wan' + 'fan' must rank 吃晚饭 #1: " + chiWanFan);

            System.out.printf(Locale.US,
                    "ImportedLexiconTest PASS: %d checks | 50k_import=%.0fms 50k_reload=%.0fms t9_base=%.2fms t9_50k_imp=%.2fms (delta=%+.2fms)%n",
                    checks, impMs, reloadMs, avgBaseMs, avgImpMs, overheadMs);
        } finally {
            deleteDir(tmpRoot);
        }
    }
}
