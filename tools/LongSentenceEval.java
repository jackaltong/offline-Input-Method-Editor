import com.minime.ime.BigramLm;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.PinyinEngine;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Permanent host-side long-sentence A/B evaluation harness for MiniIME.
 *
 * Drives the real pure-JDK {@link PinyinEngine} with production native NEON
 * {@link NeuralReranker} (when enabled) and optional compact {@code charlm.bin}.
 *
 * Usage:
 *   LongSentenceEval <gold.tsv> <dict.bin> <bigram.bgq> [reranker.safetensors|none] [charlm.bin|none] [max=20]
 */
public final class LongSentenceEval {

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("Usage: LongSentenceEval <gold.tsv> <dict.bin> <bigram.bgq> [reranker|none] [charlm|none] [max=20]");
            System.exit(2);
        }
        String goldPath = args[0];
        String dictPath = args[1];
        String bigramPath = args[2];
        String neuralPath = args.length > 3 ? args[3] : "none";
        String charLmPath = args.length > 4 ? args[4] : "none";
        int max = args.length > 5 ? Integer.parseInt(args[5]) : 20;

        Dict dict = new Dict();
        try (InputStream in = new FileInputStream(dictPath)) {
            dict.load(in);
        }
        BigramLm bigram = new BigramLm();
        if (!"none".equals(bigramPath) && new File(bigramPath).exists()) {
            try (InputStream in = new FileInputStream(bigramPath)) {
                bigram.load(in);
            }
        }
        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);

        boolean neuralLoaded = false;
        boolean neuralNative = false;
        if (!"none".equals(neuralPath) && new File(neuralPath).exists()) {
            NeuralReranker reranker = new NeuralReranker();
            try (InputStream in = new FileInputStream(neuralPath)) {
                reranker.load(in, true);
            }
            engine.setNeuralReranker(reranker);
            neuralLoaded = reranker.isLoaded();
            neuralNative = reranker.isNativeAccelerated();
        }

        long charLmLoadMs = -1;
        boolean charLmLoaded = false;
        if (!"none".equals(charLmPath) && new File(charLmPath).exists()) {
            Class<?> lmCls = Class.forName("com.minime.ime.CharTrigramLm");
            Object lm = lmCls.getDeclaredConstructor().newInstance();
            long t0 = System.nanoTime();
            try (InputStream in = new FileInputStream(charLmPath)) {
                lmCls.getMethod("load", InputStream.class).invoke(lm, in);
            }
            charLmLoadMs = (System.nanoTime() - t0) / 1_000_000L;
            charLmLoaded = (Boolean) lmCls.getMethod("isLoaded").invoke(lm);
            Method setter = PinyinEngine.class.getMethod("setCharTrigramLm", lmCls);
            setter.invoke(engine, lm);
            String weightProp = System.getProperty("charlm.weight");
            if (weightProp != null && !weightProp.isEmpty()) {
                PinyinEngine.class.getMethod("setCharTrigramWeight", double.class)
                        .invoke(engine, Double.parseDouble(weightProp));
            }
        }

        List<String[]> queries = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get(goldPath), StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 2) continue;
            String py = p[0].toLowerCase(Locale.ROOT).replace(" ", "");
            String exp = p[1].trim();
            String bucket = p.length > 2 && !p[2].isEmpty() ? p[2].trim() : "all";
            if (!py.isEmpty() && !exp.isEmpty()) queries.add(new String[]{py, exp, bucket});
        }

        // Warmup JVM JIT on first 20 queries
        for (int i = 0; i < Math.min(20, queries.size()); i++) {
            engine.candidates(queries.get(i)[0], max, Dict.MODE_FULL);
        }

        int n = queries.size();
        int t1 = 0, t3 = 0, t5 = 0, hit = 0;
        double rrSum = 0.0;
        long[] timesUs = new long[n];
        Map<String, int[]> buckets = new TreeMap<>();
        List<String> misses = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            String[] q = queries.get(i);
            long t0 = System.nanoTime();
            List<String> cands = engine.candidates(q[0], max, Dict.MODE_FULL);
            timesUs[i] = (System.nanoTime() - t0) / 1000L;

            int rank = cands.indexOf(q[1]);
            if (rank >= 0) {
                hit++;
                rrSum += 1.0 / (rank + 1);
                if (rank == 0) t1++;
                if (rank < 3) t3++;
                if (rank < 5) t5++;
            } else if (misses.size() < 40) {
                String top1 = cands.isEmpty() ? "<empty>" : cands.get(0);
                misses.add(q[0] + "\t" + q[1] + "\t" + top1 + "\t" + q[2]);
            }
            if (rank > 0 && misses.size() < 40) {
                misses.add(q[0] + "\t" + q[1] + "\t" + cands.get(0) + "(r=" + (rank + 1) + ")\t" + q[2]);
            }
            int[] b = buckets.computeIfAbsent(q[2], k -> new int[5]);
            b[0]++;
            if (rank >= 0) {
                b[4]++;
                if (rank == 0) b[1]++;
                if (rank < 3) b[2]++;
                if (rank < 5) b[3]++;
            }
        }

        long sumUs = 0;
        for (long u : timesUs) sumUs += u;
        long[] sortedUs = Arrays.copyOf(timesUs, n);
        Arrays.sort(sortedUs);
        double avgMs = (sumUs / (double) Math.max(1, n)) / 1000.0;
        double p50Ms = sortedUs[n / 2] / 1000.0;
        double p95Ms = sortedUs[Math.min(n - 1, (int) (n * 0.95))] / 1000.0;

        System.out.printf(Locale.ROOT,
                "{\"gold\":\"%s\",\"n\":%d,\"neural\":%b,\"native\":%b,\"charlm\":%b,\"charlm_load_ms\":%d,"
                        + "\"top1\":%.4f,\"top3\":%.4f,\"top5\":%.4f,\"recall\":%.4f,\"mrr\":%.4f,"
                        + "\"avg_ms\":%.2f,\"p50_ms\":%.2f,\"p95_ms\":%.2f,\"buckets\":{",
                new File(goldPath).getName(), n, neuralLoaded, neuralNative, charLmLoaded, charLmLoadMs,
                t1 / (double) n, t3 / (double) n, t5 / (double) n, hit / (double) n, rrSum / n,
                avgMs, p50Ms, p95Ms);
        boolean first = true;
        for (Map.Entry<String, int[]> e : buckets.entrySet()) {
            int[] v = e.getValue();
            if (!first) System.out.print(',');
            first = false;
            System.out.printf(Locale.ROOT, "\"%s\":{\"n\":%d,\"top1\":%.4f,\"top3\":%.4f,\"recall\":%.4f}",
                    e.getKey(), v[0], v[1] / (double) v[0], v[2] / (double) v[0], v[4] / (double) v[0]);
        }
        System.out.println("}}");

        if ("1".equals(System.getProperty("eval.showMisses"))) {
            for (String m : misses) System.err.println("  MISS: " + m);
        }
    }
}
