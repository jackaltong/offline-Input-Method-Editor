import com.minime.ime.CompletionLexicon;
import com.minime.ime.Dict;
import java.nio.file.*;
import java.util.*;

/** Every official counter, through the actual full/T9 supplement lookup. */
public final class StockLexiconTest {
    public static void main(String[] args) throws Exception {
        CompletionLexicon stocks = new CompletionLexicon();
        stocks.load(Files.newInputStream(Paths.get(args[0])));
        int count = 0, maxCollisions = 0;
        for (String line : Files.readAllLines(Paths.get(args[1]))) {
            if (line.startsWith("market\t")) continue;
            String[] r = line.split("\t");
            for (boolean t9 : new boolean[]{false, true}) {
                String key = t9 ? Dict.digitsOf(r[3]) : r[3];
                List<CompletionLexicon.Entry> hits = stocks.exact(key, t9);
                boolean found = false;
                for (CompletionLexicon.Entry e : hits) if (e.word.equals(r[2])) found = true;
                if (!found) throw new AssertionError(line + " t9=" + t9);
                maxCollisions = Math.max(maxCollisions, hits.size());
            }
            count++;
        }
        for (String line : Files.readAllLines(Paths.get(args[0]))) {
            if (line.startsWith("#")) continue;
            String[] r = line.split("\t");
            if (r[1].length() > 40 || r[1].length() < 2) throw new AssertionError(line);
        }
        if (!stocks.exact("li", false).isEmpty() || !stocks.exact("54", true).isEmpty())
            throw new AssertionError("Daily li candidates must remain undisturbed");
        System.out.println("PASS stocks: " + count + " official counters x 2 layouts; "
                + stocks.size() + " entries; largest exact collision group " + maxCollisions);
    }
}
