import com.minime.ime.CalculatorEngine;

/**
 * Unit tests for MiniIME's built-in Simple & Scientific CalculatorEngine.
 */
public final class CalculatorEngineTest {
    private static int checks = 0;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEval(String expr, boolean deg, String expected) throws Exception {
        double v = CalculatorEngine.evalExpression(expr, deg);
        String got = CalculatorEngine.formatNumber(v);
        check(expected.equals(got), expr + " (deg=" + deg + ") expected=" + expected + " got=" + got);
    }

    private static void checkError(String expr, boolean deg) {
        checks++;
        try {
            double v = CalculatorEngine.evalExpression(expr, deg);
            CalculatorEngine.formatNumber(v);
            throw new AssertionError("FAIL: expected error for " + expr + " but got " + v);
        } catch (CalculatorEngine.CalcException expected) {
            // pass
        }
    }

    public static void main(String[] args) throws Exception {
        // 1. Floating-point cleanliness & operator precedence
        checkEval("0.1+0.2", true, "0.3");
        checkEval("1.2×3", true, "3.6");
        checkEval("2+3×4", true, "14");
        checkEval("(2+3)×4", true, "20");
        checkEval("10÷4", true, "2.5");
        checkEval("100-37.5", true, "62.5");

        // 2. Smart calculator percentage semantics
        checkEval("200+10%", true, "220");
        checkEval("200-15%", true, "170");
        checkEval("200×10%", true, "20");
        checkEval("50%", true, "0.5");

        // 3. Implicit multiplication & auto-closed parens
        checkEval("2(3+4)", true, "14");
        checkEval("(2+3)(4+5)", true, "45");
        checkEval("sin(30", true, "0.5");

        // 4. Scientific functions (DEG & RAD)
        checkEval("sin(30)", true, "0.5");
        checkEval("cos(60)", true, "0.5");
        checkEval("tan(45)", true, "1");
        checkEval("sin(180)", true, "0");
        checkEval("sin(π÷2)", false, "1");
        checkEval("cos(π)", false, "-1");
        checkEval("log(100)", true, "2");
        checkEval("ln(e)", true, "1");
        checkEval("√(9)", true, "3");
        checkEval("√16+2^3", true, "12");
        checkEval("2^10", true, "1024");
        checkEval("5!", true, "120");
        checkEval("0!", true, "1");
        checkEval("2^3^2", true, "512");

        // 5. Error handling
        checkError("5÷0", true);
        checkError("√(-4)", true);
        checkError("ln(0)", true);
        checkError("log(-10)", true);
        checkError("tan(90)", true);

        // 6. Interactive state machine tests
        CalculatorEngine eng = new CalculatorEngine();
        check(!eng.isScientific(), "defaults to Simple mode");
        check(eng.isDegreeMode(), "defaults to DEG mode");
        check("0".equals(eng.displayValue()), "initial display is 0");

        // Type 12500 - 2380
        for (char c : "12500".toCharArray()) eng.appendDigit(c);
        eng.appendOperator('-');
        for (char c : "2380".toCharArray()) eng.appendDigit(c);
        check(eng.isLivePreview(), "live preview active while typing");
        check("10120".equals(eng.displayValue()), "live preview computes 10120");
        check("10120".equals(eng.commitValue()), "commitValue returns live result 10120");
        eng.evaluate();
        check("10120".equals(eng.displayValue()), "evaluated value is 10120");
        check(!eng.isLivePreview(), "not live preview right after '='");

        // Chaining operator after '=' continues from result
        eng.appendOperator('÷');
        eng.appendDigit('2');
        eng.evaluate();
        check("5060".equals(eng.displayValue()), "chained ÷2 -> 5060");

        // Typing digit after '=' starts fresh expression
        eng.appendDigit('9');
        check("9".equals(eng.expression()), "digit after '=' resets expression");

        // Toggle sign & scientific toggle
        eng.toggleSign();
        check("-9".equals(eng.expression()), "toggleSign negates 9 -> -9");
        eng.toggleSign();
        check("9".equals(eng.expression()), "toggleSign restores -9 -> 9");
        eng.toggleScientific();
        check(eng.isScientific(), "toggleScientific enables scientific mode");

        // Whole-token backspace on function name
        eng.clear();
        eng.appendFunction("sin");
        check("sin(".equals(eng.expression()), "appendFunction inserts sin(");
        eng.backspace();
        check("".equals(eng.expression()), "backspace removes whole sin( token");

        // Recover smoothly from divide-by-zero error
        eng.appendDigit('8');
        eng.appendOperator('÷');
        eng.appendDigit('0');
        eng.evaluate();
        check(eng.error() != null && eng.error().contains("0"), "divide by zero sets friendly error");
        check("".equals(eng.commitValue()), "error state commits empty string");
        eng.appendDigit('7');
        check(eng.error() == null && "7".equals(eng.expression()), "typing digit recovers from error");

        System.out.println("CalculatorEngineTest PASS: " + checks + " checks (0 failures)");
    }
}
