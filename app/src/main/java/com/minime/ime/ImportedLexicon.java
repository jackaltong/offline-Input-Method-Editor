package com.minime.ime;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Isolated offline user-imported dictionary layer.
 *
 * Architecture guarantees:
 *   - Strictly read-only isolation from main {@link Dict} and {@link UserLexicon}
 *   - Compact primitive byte[]/int[]/short[] binary indexes per pack (~7-8 MB per 100k words;
 *     disabled packs occupy 0 bytes of RAM)
 *   - Fully automatic dual-formula internal ranking (frequency-bearing vs frequency-free packs)
 *     using pack-normalized frequency, automatic size/format source trust, and gentle freshness
 *   - Atomic hot-reload in ImeService via packs.tsv revision tracking
 */
public final class ImportedLexicon {

    private static final Charset UTF8 = StandardCharsets.UTF_8;
    private static final Charset ASCII = StandardCharsets.US_ASCII;
    private static final byte[] MAGIC = {'I', 'M', 'P', 'D', '1'};
    private static final double MS_PER_DAY = 86_400_000.0;
    private static final double FRESHNESS_HALF_LIFE_DAYS = 90.0;

    /** Hard ceiling for simultaneously active (RAM-resident) imported entries. */
    public static final int MAX_ACTIVE_ENTRIES = DictImporter.MAX_TOTAL_ENTRIES;
    /** Reasonable total disk ceiling across enabled + disabled packs combined. */
    public static final int MAX_DISK_ENTRIES = 1_000_000;

    // Tunable dual-formula weights (affect ONLY internal ranking within the imported layer)
    static final double W_FREQ = 0.60;
    static final double W_TRUST_FREQ = 0.25;
    static final double W_FRESH_FREQ = 0.15;

    static final double W_TRUST_NOFREQ = 0.45;
    static final double W_FRESH_NOFREQ = 0.35;
    static final double W_ORDER_NOFREQ = 0.20;

    public static final class PackInfo {
        public final String id;
        public final String name;
        public final String format;
        public final boolean enabled;
        public final int entryCount;
        public final boolean hasFreq;
        public final long importedAtMs;
        public final String fileName;

        public PackInfo(String id, String name, String format, boolean enabled,
                        int entryCount, boolean hasFreq, long importedAtMs, String fileName) {
            this.id = id;
            this.name = name;
            this.format = format;
            this.enabled = enabled;
            this.entryCount = entryCount;
            this.hasFreq = hasFreq;
            this.importedAtMs = importedAtMs;
            this.fileName = fileName;
        }

        PackInfo withEnabled(boolean nextEnabled) {
            return new PackInfo(id, name, format, nextEnabled, entryCount, hasFreq, importedAtMs, fileName);
        }
    }

    public static final class ImportOutcome {
        public final PackInfo pack;
        public final int skippedExisting;
        public final int skippedDuplicate;
        public final int skippedInvalid;
        public final int skippedTruncated;
        public final boolean autoDisabledDueToLimit;

        ImportOutcome(PackInfo pack, int skippedExisting, int skippedDuplicate,
                      int skippedInvalid, int skippedTruncated, boolean autoDisabledDueToLimit) {
            this.pack = pack;
            this.skippedExisting = skippedExisting;
            this.skippedDuplicate = skippedDuplicate;
            this.skippedInvalid = skippedInvalid;
            this.skippedTruncated = skippedTruncated;
            this.autoDisabledDueToLimit = autoDisabledDueToLimit;
        }
    }

    public static final class ToggleAllResult {
        public final int enabledPacks;
        public final int skippedPacks;
        public final int activeEntries;

        ToggleAllResult(int enabledPacks, int skippedPacks, int activeEntries) {
            this.enabledPacks = enabledPacks;
            this.skippedPacks = skippedPacks;
            this.activeEntries = activeEntries;
        }
    }

    public static final class Hit implements Comparable<Hit> {
        public final String word;
        public final String key;
        public final double rankScore;

        Hit(String word, String key, double rankScore) {
            this.word = word;
            this.key = key;
            this.rankScore = rankScore;
        }

        @Override public int compareTo(Hit o) {
            int d = Double.compare(o.rankScore, rankScore);
            return d != 0 ? d : word.compareTo(o.word);
        }
    }

    private final File dir;
    private final File metaFile;
    private final Object ioLock = new Object();
    private volatile List<PackInfo> allPacks = Collections.emptyList();
    private volatile List<PackIndex> activeIndexes = Collections.emptyList();
    private volatile long lastMetaStamp = -1L;
    private volatile long lastMetaLen = -1L;
    private long clockOverrideMs = -1L;

    public ImportedLexicon(File appFilesDir) {
        this.dir = new File(appFilesDir, "imported");
        this.metaFile = new File(this.dir, "packs.tsv");
    }

    /** Optional deterministic clock override for host tests. */
    public void setClockForTest(long epochMs) {
        this.clockOverrideMs = epochMs;
    }

    private long nowMs() {
        return clockOverrideMs >= 0L ? clockOverrideMs : System.currentTimeMillis();
    }

    public boolean hasActiveEntries() {
        List<PackIndex> list = activeIndexes;
        return list != null && !list.isEmpty();
    }

    public List<PackInfo> listPacks() {
        return new ArrayList<>(allPacks);
    }

    public int totalEntries() {
        int sum = 0;
        for (PackInfo p : allPacks) sum += p.entryCount;
        return sum;
    }

    public int activeEntries() {
        int sum = 0;
        for (PackIndex idx : activeIndexes) sum += idx.size;
        return sum;
    }

    public int remainingCapacity() {
        return Math.max(0, MAX_ACTIVE_ENTRIES - activeEntries());
    }

    public int remainingDiskCapacity() {
        return Math.max(0, MAX_DISK_ENTRIES - totalEntries());
    }

    /** Loads metadata and all currently enabled pack binary indexes into memory. */
    public void load() {
        synchronized (ioLock) {
            List<PackInfo> packs = readMeta();
            List<PackIndex> loaded = new ArrayList<>();
            for (PackInfo p : packs) {
                if (!p.enabled) continue;
                File bin = packFile(p.id);
                if (!bin.exists()) continue;
                try {
                    PackIndex idx = PackIndex.load(bin, p);
                    if (idx.size > 0) loaded.add(idx);
                } catch (Exception ignored) {
                }
            }
            allPacks = Collections.unmodifiableList(packs);
            activeIndexes = Collections.unmodifiableList(loaded);
            snapshotMetaStamp();
        }
    }

    /** Cheap stat check for hot-reload inside ImeService; reloads only when packs.tsv changed. */
    public boolean reloadIfChanged() {
        long m = metaFile.exists() ? metaFile.lastModified() : 0L;
        long l = metaFile.exists() ? metaFile.length() : 0L;
        if (m == lastMetaStamp && l == lastMetaLen) return false;
        load();
        return true;
    }

    /**
     * Parses, cleans, compiles compact binary, and registers a new pack.
     * Disabled packs never consume the 300k active-RAM quota: if enabling the new pack
     * would exceed {@link #MAX_ACTIVE_ENTRIES}, the complete pack is still saved cleanly
     * in disabled state ({@code autoDisabledDueToLimit = true}) with zero silent truncation.
     */
    public ImportOutcome importPack(byte[] raw, String fileName, Dict mainDict) throws IOException {
        synchronized (ioLock) {
            List<PackInfo> current = new ArrayList<>(readMeta());
            int totalDisk = 0;
            int currentActive = 0;
            for (PackInfo p : current) {
                totalDisk += p.entryCount;
                if (p.enabled) currentActive += p.entryCount;
            }
            int diskRemaining = Math.max(0, MAX_DISK_ENTRIES - totalDisk);
            if (diskRemaining <= 0) {
                throw new IOException("本地词库总存量已达 100 万条上限，请先删除不需要的词包");
            }
            int singlePackBudget = Math.min(MAX_ACTIVE_ENTRIES, diskRemaining);

            DictImporter.ParseResult parsed = DictImporter.parse(raw, fileName, mainDict, singlePackBudget);
            if (parsed.entries.isEmpty()) {
                String msg = parsed.skippedExisting > 0
                        ? "词库中的词条均已存在于主词库中，无需重复导入"
                        : "未解析出有效中文词条（仅支持 2–12 字中文词）";
                throw new IOException(msg);
            }

            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("无法创建词库存储目录");
            }
            boolean autoEnable = (currentActive + parsed.entries.size()) <= MAX_ACTIVE_ENTRIES;
            long now = nowMs();
            String id = "p" + now + "_" + (current.size() + 1);
            String safeName = sanitizeField(parsed.suggestedName);
            if (safeName.isEmpty()) safeName = "导入词包";
            String safeFile = sanitizeField(fileName == null ? "" : fileName);
            PackInfo info = new PackInfo(id, safeName, parsed.format, autoEnable,
                    parsed.entries.size(), parsed.hasFreq, now, safeFile);

            File bin = packFile(id);
            File tmp = new File(dir, id + ".tmp");
            writeBinary(tmp, parsed.entries);
            if (!tmp.renameTo(bin)) {
                tmp.delete();
                throw new IOException("写入词库索引文件失败");
            }

            current.add(0, info); // newest first in management list
            writeMeta(current);

            if (autoEnable) {
                PackIndex newIdx = PackIndex.load(bin, info);
                List<PackIndex> nextActive = new ArrayList<>(activeIndexes.size() + 1);
                nextActive.add(newIdx);
                for (PackIndex old : activeIndexes) {
                    if (!old.info.id.equals(id)) nextActive.add(old);
                }
                activeIndexes = Collections.unmodifiableList(nextActive);
            }
            allPacks = Collections.unmodifiableList(current);
            snapshotMetaStamp();

            return new ImportOutcome(info, parsed.skippedExisting, parsed.skippedDuplicate,
                    parsed.skippedInvalid, parsed.skippedTruncated, !autoEnable);
        }
    }

    /** Enables or disables a single pack (enforces 300k active-RAM ceiling; disabled packs use 0 RAM). */
    public void setPackEnabled(String id, boolean enabled) throws IOException {
        synchronized (ioLock) {
            List<PackInfo> current = new ArrayList<>(readMeta());
            boolean changed = false;
            PackInfo target = null;
            int currentActive = 0;
            for (PackInfo p : current) {
                if (p.enabled) currentActive += p.entryCount;
            }
            for (int i = 0; i < current.size(); i++) {
                PackInfo p = current.get(i);
                if (p.id.equals(id)) {
                    if (p.enabled != enabled) {
                        if (enabled && currentActive + p.entryCount > MAX_ACTIVE_ENTRIES) {
                            throw new IOException("同时启用词条上限为 30 万条（当前已生效 "
                                    + currentActive + " 条，「" + p.name + "」含 " + p.entryCount
                                    + " 条），请先停用部分词包再开启");
                        }
                        target = p.withEnabled(enabled);
                        current.set(i, target);
                        changed = true;
                    }
                    break;
                }
            }
            if (!changed) return;
            writeMeta(current);
            List<PackIndex> nextActive = new ArrayList<>(activeIndexes.size() + 1);
            for (PackIndex idx : activeIndexes) {
                if (!idx.info.id.equals(id)) nextActive.add(idx);
            }
            if (enabled && target != null) {
                File bin = packFile(id);
                if (bin.exists()) {
                    PackIndex loaded = PackIndex.load(bin, target);
                    if (loaded.size > 0) nextActive.add(loaded);
                }
            }
            allPacks = Collections.unmodifiableList(current);
            activeIndexes = Collections.unmodifiableList(nextActive);
            snapshotMetaStamp();
        }
    }

    /**
     * Enables or disables packs in one tap. When enabling all, activates packs in newest-first
     * order up to {@link #MAX_ACTIVE_ENTRIES} and leaves any overflow packs cleanly disabled.
     */
    public ToggleAllResult setAllEnabled(boolean enabled) throws IOException {
        synchronized (ioLock) {
            List<PackInfo> current = new ArrayList<>(readMeta());
            if (current.isEmpty()) return new ToggleAllResult(0, 0, 0);
            List<PackInfo> next = new ArrayList<>(current.size());
            int runningActive = 0;
            int enabledCount = 0;
            int skippedCount = 0;
            for (PackInfo p : current) {
                if (enabled) {
                    if (runningActive + p.entryCount <= MAX_ACTIVE_ENTRIES) {
                        next.add(p.withEnabled(true));
                        runningActive += p.entryCount;
                        enabledCount++;
                    } else {
                        next.add(p.withEnabled(false));
                        skippedCount++;
                    }
                } else {
                    next.add(p.withEnabled(false));
                }
            }
            writeMeta(next);
            List<PackIndex> nextActive = new ArrayList<>();
            if (enabled) {
                for (PackInfo p : next) {
                    if (!p.enabled) continue;
                    File bin = packFile(p.id);
                    if (bin.exists()) {
                        try {
                            PackIndex idx = PackIndex.load(bin, p);
                            if (idx.size > 0) nextActive.add(idx);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            allPacks = Collections.unmodifiableList(next);
            activeIndexes = Collections.unmodifiableList(nextActive);
            snapshotMetaStamp();
            return new ToggleAllResult(enabledCount, skippedCount, runningActive);
        }
    }

    /** Permanently deletes an imported pack and frees its disk & RAM space. */
    public void deletePack(String id) throws IOException {
        synchronized (ioLock) {
            List<PackInfo> current = new ArrayList<>(readMeta());
            boolean removed = false;
            for (int i = current.size() - 1; i >= 0; i--) {
                if (current.get(i).id.equals(id)) {
                    current.remove(i);
                    removed = true;
                }
            }
            File bin = packFile(id);
            if (bin.exists()) bin.delete();
            if (!removed) return;
            writeMeta(current);
            List<PackIndex> nextActive = new ArrayList<>(activeIndexes.size());
            for (PackIndex idx : activeIndexes) {
                if (!idx.info.id.equals(id)) nextActive.add(idx);
            }
            allPacks = Collections.unmodifiableList(current);
            activeIndexes = Collections.unmodifiableList(nextActive);
            snapshotMetaStamp();
        }
    }

    // --------------------------------------------------------- queries

    /** Exact full-pinyin or T9 digit match across all enabled imported packs, ranked by dual formula. */
    public List<Hit> exact(String target, int mode, int limit) {
        List<PackIndex> packs = activeIndexes;
        if (packs == null || packs.isEmpty() || target == null || target.isEmpty() || limit <= 0) {
            return Collections.emptyList();
        }
        long now = nowMs();
        Map<String, Hit> best = null;
        for (int p = 0; p < packs.size(); p++) {
            PackIndex idx = packs.get(p);
            double trust = sourceTrust(idx.info);
            double fresh = freshness(idx.info, now);
            best = idx.queryExact(target, mode, trust, fresh, limit * 2, best);
        }
        return finishHits(best, limit);
    }

    /** Exact 26-key or 9-key syllable-initials match across all enabled imported packs. */
    public List<Hit> matchInitials(String initials, int mode, int limit) {
        List<PackIndex> packs = activeIndexes;
        if (packs == null || packs.isEmpty() || initials == null || initials.length() < 2
                || initials.length() > 8 || limit <= 0) {
            return Collections.emptyList();
        }
        long now = nowMs();
        Map<String, Hit> best = null;
        for (int p = 0; p < packs.size(); p++) {
            PackIndex idx = packs.get(p);
            double trust = sourceTrust(idx.info);
            double fresh = freshness(idx.info, now);
            best = idx.queryInitials(initials, mode, trust, fresh, limit * 2, best);
        }
        return finishHits(best, limit);
    }

    private static List<Hit> finishHits(Map<String, Hit> best, int limit) {
        if (best == null || best.isEmpty()) return Collections.emptyList();
        List<Hit> out = new ArrayList<>(best.values());
        Collections.sort(out);
        if (out.size() > limit) return new ArrayList<>(out.subList(0, limit));
        return out;
    }

    /** Automatic pack-level source trust derived purely from entry count and format (zero user config). */
    public static double sourceTrust(PackInfo info) {
        int n = info.entryCount;
        double base;
        if (n <= 2000) base = 0.95;
        else if (n <= 10000) base = 0.85;
        else if (n <= 30000) base = 0.72;
        else if (n <= 80000) base = 0.55;
        else base = 0.40;
        if (DictImporter.FORMAT_TXT.equals(info.format)) base += 0.05;
        else if (DictImporter.FORMAT_YAML.equals(info.format)) base += 0.03;
        return Math.min(1.0, base);
    }

    /** Gentle pack-level freshness with 90-day half-life and 0.35 floor. */
    public static double freshness(PackInfo info, long nowMs) {
        double ageDays = Math.max(0.0, (nowMs - info.importedAtMs) / MS_PER_DAY);
        return 0.35 + 0.65 * Math.pow(0.5, ageDays / FRESHNESS_HALF_LIFE_DAYS);
    }

    static double computeRankScore(boolean hasFreq, double normOrOrder, double trust, double fresh) {
        if (hasFreq) {
            return W_FREQ * normOrOrder + W_TRUST_FREQ * trust + W_FRESH_FREQ * fresh;
        }
        return W_TRUST_NOFREQ * trust + W_FRESH_NOFREQ * fresh + W_ORDER_NOFREQ * normOrOrder;
    }

    // --------------------------------------------------------- persistence

    private File packFile(String id) {
        return new File(dir, id + ".imp");
    }

    private void snapshotMetaStamp() {
        lastMetaStamp = metaFile.exists() ? metaFile.lastModified() : 0L;
        lastMetaLen = metaFile.exists() ? metaFile.length() : 0L;
    }

    private List<PackInfo> readMeta() {
        List<PackInfo> out = new ArrayList<>();
        if (!metaFile.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(metaFile), UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                if (f.length < 7) continue;
                try {
                    String id = f[0];
                    String name = f[1];
                    String fmt = f[2];
                    boolean enabled = "1".equals(f[3]);
                    int cnt = Integer.parseInt(f[4]);
                    boolean hasFreq = "1".equals(f[5]);
                    long ts = Long.parseLong(f[6]);
                    String fn = f.length >= 8 ? f[7] : "";
                    if (!id.isEmpty() && cnt > 0 && packFile(id).exists()) {
                        out.add(new PackInfo(id, name, fmt, enabled, cnt, hasFreq, ts, fn));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void writeMeta(List<PackInfo> packs) throws IOException {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建词库目录");
        }
        File tmp = new File(dir, "packs.tsv.tmp");
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), UTF8)) {
            for (PackInfo p : packs) {
                w.write(p.id); w.write('\t');
                w.write(sanitizeField(p.name)); w.write('\t');
                w.write(p.format); w.write('\t');
                w.write(p.enabled ? '1' : '0'); w.write('\t');
                w.write(Integer.toString(p.entryCount)); w.write('\t');
                w.write(p.hasFreq ? '1' : '0'); w.write('\t');
                w.write(Long.toString(p.importedAtMs)); w.write('\t');
                w.write(sanitizeField(p.fileName)); w.write('\n');
            }
        }
        if (!tmp.renameTo(metaFile)) {
            if (metaFile.exists()) metaFile.delete();
            if (!tmp.renameTo(metaFile)) {
                tmp.delete();
                throw new IOException("保存词库清单失败");
            }
        }
    }

    private static void writeBinary(File file, List<DictImporter.ParsedEntry> entries) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file), 32768))) {
            out.write(MAGIC);
            out.writeInt(entries.size());
            for (DictImporter.ParsedEntry e : entries) {
                byte[] kb = e.key.getBytes(ASCII);
                byte[] wb = e.word.getBytes(UTF8);
                if (kb.length > 255 || wb.length > 255) continue;
                out.writeByte(kb.length);
                out.write(kb);
                out.writeByte(wb.length);
                out.write(wb);
                out.writeShort(e.normScoreQ);
            }
        }
    }

    private static String sanitizeField(String s) {
        if (s == null) return "";
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    // --------------------------------------------------------- compact binary PackIndex

    private static final class PackIndex {
        final PackInfo info;
        final int size;
        final byte[] keyData;
        final int[] keyOff;
        final byte[] wordData;
        final int[] wordOff;
        final byte[] t9Data;
        final byte[] initData;
        final byte[] t9InitData;
        final int[] initOff;
        final short[] normScoreQ;
        final int[] sortedFull;
        final int[] sortedT9;
        final int[] sortedInit;
        final int[] sortedT9Init;

        private PackIndex(PackInfo info, int size,
                          byte[] keyData, int[] keyOff,
                          byte[] wordData, int[] wordOff,
                          byte[] t9Data, byte[] initData, byte[] t9InitData, int[] initOff,
                          short[] normScoreQ) {
            this.info = info;
            this.size = size;
            this.keyData = keyData;
            this.keyOff = keyOff;
            this.wordData = wordData;
            this.wordOff = wordOff;
            this.t9Data = t9Data;
            this.initData = initData;
            this.t9InitData = t9InitData;
            this.initOff = initOff;
            this.normScoreQ = normScoreQ;
            this.sortedFull = sortByScore(keyData, keyOff, normScoreQ, size);
            this.sortedT9 = sortByScore(t9Data, keyOff, normScoreQ, size);
            this.sortedInit = sortByScore(initData, initOff, normScoreQ, size);
            this.sortedT9Init = sortByScore(t9InitData, initOff, normScoreQ, size);
        }

        static PackIndex load(File file, PackInfo info) throws IOException {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 32768))) {
                byte[] magic = new byte[5];
                in.readFully(magic);
                if (!Arrays.equals(magic, MAGIC)) {
                    throw new IOException("bad IMPD1 magic");
                }
                int count = in.readInt();
                if (count <= 0 || count > DictImporter.MAX_TOTAL_ENTRIES) {
                    throw new IOException("bad IMPD1 count: " + count);
                }
                byte[] kd = new byte[Math.max(1024, count * 10)];
                int[] ko = new int[count + 1];
                byte[] wd = new byte[Math.max(1024, count * 9)];
                int[] wo = new int[count + 1];
                byte[] id = new byte[Math.max(512, count * 3 + 32)];
                int[] io = new int[count + 1];
                short[] sq = new short[count];

                int kp = 0, wp = 0, ip = 0;
                for (int i = 0; i < count; i++) {
                    int kl = in.readUnsignedByte();
                    if (kp + kl > kd.length) kd = Arrays.copyOf(kd, Math.max(kd.length * 2, kp + kl + 256));
                    ko[i] = kp;
                    in.readFully(kd, kp, kl);
                    kp += kl;

                    int wl = in.readUnsignedByte();
                    if (wp + wl > wd.length) wd = Arrays.copyOf(wd, Math.max(wd.length * 2, wp + wl + 256));
                    wo[i] = wp;
                    in.readFully(wd, wp, wl);
                    int charCount = 0;
                    for (int k = wp; k < wp + wl; k++) {
                        if ((wd[k] & 0xC0) != 0x80) charCount++;
                    }
                    wp += wl;

                    sq[i] = (short) in.readUnsignedShort();

                    if (ip + 32 > id.length) id = Arrays.copyOf(id, Math.max(id.length * 2, ip + 64));
                    io[i] = ip;
                    int il = Syllables.extractInitials(kd, ko[i], kl, charCount, id, ip);
                    ip += il;
                }
                ko[count] = kp;
                wo[count] = wp;
                io[count] = ip;

                byte[] keyFinal = Arrays.copyOf(kd, kp);
                byte[] wordFinal = Arrays.copyOf(wd, wp);
                byte[] initFinal = Arrays.copyOf(id, ip);
                byte[] t9 = new byte[kp];
                for (int i = 0; i < kp; i++) {
                    t9[i] = (byte) ('0' + Dict.digitOf((char) (keyFinal[i] & 0xFF)));
                }
                byte[] t9Init = new byte[ip];
                for (int i = 0; i < ip; i++) {
                    t9Init[i] = (byte) ('0' + Dict.digitOf((char) (initFinal[i] & 0xFF)));
                }
                return new PackIndex(info, count, keyFinal, ko, wordFinal, wo, t9, initFinal, t9Init, io, sq);
            }
        }

        Map<String, Hit> queryExact(String target, int mode, double trust, double fresh,
                                    int perPackLimit, Map<String, Hit> acc) {
            byte[] data = (mode == Dict.MODE_T9) ? t9Data : keyData;
            int[] idx = (mode == Dict.MODE_T9) ? sortedT9 : sortedFull;
            return scanRange(data, keyOff, idx, target, trust, fresh, perPackLimit, acc);
        }

        Map<String, Hit> queryInitials(String initials, int mode, double trust, double fresh,
                                       int perPackLimit, Map<String, Hit> acc) {
            byte[] data = (mode == Dict.MODE_T9) ? t9InitData : initData;
            int[] idx = (mode == Dict.MODE_T9) ? sortedT9Init : sortedInit;
            return scanRange(data, initOff, idx, initials, trust, fresh, perPackLimit, acc);
        }

        private Map<String, Hit> scanRange(byte[] data, int[] off, int[] idx, String target,
                                           double trust, double fresh, int limit, Map<String, Hit> acc) {
            int lo = lowerBound(data, off, idx, size, target);
            if (lo >= size || compareWith(data, off, idx[lo], target) != 0) return acc;
            int taken = 0;
            for (int i = lo; i < size && taken < limit; i++) {
                int e = idx[i];
                if (compareWith(data, off, e, target) != 0) break;
                double norm = (normScoreQ[e] & 0xFFFF) / 10000.0;
                double rank = computeRankScore(info.hasFreq, norm, trust, fresh);
                String w = new String(wordData, wordOff[e], wordOff[e + 1] - wordOff[e], UTF8);
                String k = new String(keyData, keyOff[e], keyOff[e + 1] - keyOff[e], ASCII);
                if (acc == null) acc = new HashMap<>(8);
                Hit old = acc.get(w);
                if (old == null || rank > old.rankScore) {
                    acc.put(w, new Hit(w, k, rank));
                }
                taken++;
            }
            return acc;
        }

        private static int lowerBound(byte[] data, int[] off, int[] idx, int n, String target) {
            int lo = 0, hi = n;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (compareWith(data, off, idx[mid], target) < 0) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        private static int compareWith(byte[] data, int[] off, int entry, String target) {
            int o = off[entry];
            int len = off[entry + 1] - o;
            int m = Math.min(len, target.length());
            for (int i = 0; i < m; i++) {
                int c = (data[o + i] & 0xFF) - target.charAt(i);
                if (c != 0) return c;
            }
            return len - target.length();
        }

        private static int[] sortByScore(byte[] data, int[] off, short[] sq, int n) {
            int[] idx = new int[n];
            for (int i = 0; i < n; i++) idx[i] = i;
            quickSort(idx, 0, n - 1, data, off, sq);
            return idx;
        }

        private static void quickSort(int[] a, int lo, int hi, byte[] data, int[] off, short[] sq) {
            while (lo < hi) {
                if (hi - lo < 12) {
                    for (int i = lo + 1; i <= hi; i++) {
                        int v = a[i];
                        int j = i - 1;
                        while (j >= lo && cmp(data, off, sq, a[j], v) > 0) {
                            a[j + 1] = a[j];
                            j--;
                        }
                        a[j + 1] = v;
                    }
                    return;
                }
                int mid = lo + ((hi - lo) >>> 1);
                if (cmp(data, off, sq, a[mid], a[lo]) < 0) swap(a, mid, lo);
                if (cmp(data, off, sq, a[hi], a[lo]) < 0) swap(a, hi, lo);
                if (cmp(data, off, sq, a[hi], a[mid]) < 0) swap(a, hi, mid);
                int pivot = a[mid];
                int i = lo, j = hi;
                while (i <= j) {
                    while (cmp(data, off, sq, a[i], pivot) < 0) i++;
                    while (cmp(data, off, sq, a[j], pivot) > 0) j--;
                    if (i <= j) { swap(a, i, j); i++; j--; }
                }
                if (j - lo < hi - i) { quickSort(a, lo, j, data, off, sq); lo = i; }
                else { quickSort(a, i, hi, data, off, sq); hi = j; }
            }
        }

        private static int cmp(byte[] data, int[] off, short[] sq, int a, int b) {
            int ao = off[a], bo = off[b];
            int al = off[a + 1] - ao, bl = off[b + 1] - bo;
            int m = Math.min(al, bl);
            for (int i = 0; i < m; i++) {
                int d = (data[ao + i] & 0xFF) - (data[bo + i] & 0xFF);
                if (d != 0) return d;
            }
            if (al != bl) return al - bl;
            int sd = (sq[b] & 0xFFFF) - (sq[a] & 0xFFFF);
            return sd != 0 ? sd : Integer.compare(a, b);
        }

        private static void swap(int[] a, int i, int j) {
            int t = a[i]; a[i] = a[j]; a[j] = t;
        }
    }
}
