import com.minime.ime.*;
import java.io.*;
import java.util.*;

/**
 * Self-contained reproducible A/B benchmark for MiniIME neural reranking:
 * compares the same PinyinEngine + BigramLm with and without NeuralReranker
 * on built-in clean/error sentences, multi-turn chat contexts, and exact words.
 *
 * Usage:
 *   java [-Djava.library.path=...] -cp ... RerankerBench dict.bin bigram.bgq reranker-4m.safetensors
 */
public final class RerankerBench {
    private static final String[][] ERR_SENTENCES = {
            {"今天天气很好", "5468426842674436429"},  // single typo
            {"今天天气很好", "5468426842674436529"},  // two typos
            {"我们明天去北京", "9663664648426782345467"},
            {"你现在在哪里", "6494269249246257"},
            {"麻烦帮我看看", "62326226496526527"},
            {"不好意思迟到了", "28426947424432652"},
            {"晚上一起吃饭吧", "92674264947424432625"},
            {"周末有什么安排", "94686696874366326727"},
            {"明天早上九点见", "646484269267426454834265429"},
            {"这个方案没问题", "9434332642663493685"},
    };
    private static final String[][] CTX_CASES = {
            {"我明天要去北京", "chuchai", "出差"},
            {"这台电脑坏了需要", "xiuli", "修理"},
            {"你把那份文件发到我", "youxiang", "邮箱"},
            {"这家医院的专家号很难", "guahao", "挂号"},
            {"今天晚上我们一起去吃", "huoguo", "火锅"},
            {"明天早上八点准时", "kaihui", "开会"},
            {"请帮我把这个文件", "dayin", "打印"},
            {"周末打算去公园", "sanbu", "散步"},
            {"最近工作太累了想", "xiuxi", "休息"},
            {"我刚买了一台新的", "shouji", "手机"},
    };

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        BigramLm bigram = new BigramLm();
        bigram.load(new FileInputStream(args[1]));
        NeuralReranker nn = new NeuralReranker();
        nn.load(new FileInputStream(args[2]));

        PinyinEngine base = new PinyinEngine(dict);
        base.setBigramLm(bigram);
        PinyinEngine withNn = new PinyinEngine(dict);
        withNn.setBigramLm(bigram);
        withNn.setNeuralReranker(nn);

        int bErr1 = 0, nErr1 = 0, bCtx1 = 0, nCtx1 = 0;
        for (String[] row : ERR_SENTENCES) {
            List<String> rb = base.candidatesT9(row[1], 8);
            List<String> rn = withNn.candidatesT9(row[1], 8);
            boolean ob = !rb.isEmpty() && row[0].equals(rb.get(0));
            boolean on = !rn.isEmpty() && row[0].equals(rn.get(0));
            if (ob) bErr1++;
            if (on) nErr1++;
            System.out.printf(Locale.ROOT, "ERR %-10s | base=%-10s(%s) | +4M=%-10s(%s)%n",
                    row[0], rb.isEmpty() ? "-" : rb.get(0), ob ? "OK" : "MISS",
                    rn.isEmpty() ? "-" : rn.get(0), on ? "OK" : "MISS");
        }
        for (String[] row : CTX_CASES) {
            String ctx = row[0], dg = Dict.digitsOf(row[1]), tgt = row[2];
            String w2 = ctx.substring(Math.max(0, ctx.length() - 2));
            base.setContextWord(w2);
            withNn.setContextWord(w2);
            withNn.setContextText(ctx);
            List<String> rb = base.candidatesT9(dg, 8);
            List<String> rn = withNn.candidatesT9(dg, 8);
            boolean ob = !rb.isEmpty() && tgt.equals(rb.get(0));
            boolean on = !rn.isEmpty() && tgt.equals(rn.get(0));
            if (ob) bCtx1++;
            if (on) nCtx1++;
            System.out.printf(Locale.ROOT, "CTX %-12s + %-8s -> %-4s | base=%-6s(%s) | +4M=%-6s(%s)%n",
                    ctx, row[1], tgt, rb.isEmpty() ? "-" : rb.get(0), ob ? "OK" : "MISS",
                    rn.isEmpty() ? "-" : rn.get(0), on ? "OK" : "MISS");
        }
        System.out.printf(Locale.ROOT,
                "SUMMARY native=%s neon=%s | errT1: %d/%d -> %d/%d | ctxT1: %d/%d -> %d/%d%n",
                nn.isNativeAccelerated(), nn.hasNeon(),
                bErr1, ERR_SENTENCES.length, nErr1, ERR_SENTENCES.length,
                bCtx1, CTX_CASES.length, nCtx1, CTX_CASES.length);
        nn.close();
    }
}
