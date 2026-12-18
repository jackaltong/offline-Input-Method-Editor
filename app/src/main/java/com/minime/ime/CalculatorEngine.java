package com.minime.ime;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Pure-Java expression engine and interactive state machine for MiniIME's
 * built-in Simple & Scientific calculator. Zero Android dependencies so every
 * edge case is directly unit-testable on the JVM.
 */
public final class CalculatorEngine {

    private static final int MAX_EXPR_LEN = 72;
    private static final MathContext DISPLAY_MC = new MathContext(12, RoundingMode.HALF_UP);

    private final StringBuilder expr = new StringBuilder();
    private boolean scientific = false;
    private boolean degreeMode = true;
    private boolean justEvaluated = false;
    private String lastResult = "0";
    private String errorMessage = null;

    public boolean isScientific() { return scientific; }
    public void setScientific(boolean sci) { this.scientific = sci; }
    public void toggleScientific() { this.scientific = !this.scientific; }

    public boolean isDegreeMode() { return degreeMode; }
    public void setDegreeMode(boolean deg) { this.degreeMode = deg; }
    public void toggleDegreeMode() { this.degreeMode = !this.degreeMode; }

    public String expression() { return expr.toString(); }
    public String error() { return errorMessage; }

    /** Text shown on the main bold readout line (live preview while typing, exact result after '='). */
    public String displayValue() {
        if (errorMessage != null) return errorMessage;
        if (expr.length() == 0) return "0";
        if (justEvaluated) return lastResult;
        String live = tryEvaluateLive();
        return live != null ? live : lastResult;
    }

    /** True when the readout is showing a live preview (user has not yet pressed '='). */
    public boolean isLivePreview() {
        return errorMessage == null && !justEvaluated && expr.length() > 0 && tryEvaluateLive() != null;
    }

    /** Value inserted into the host app when the user taps "上屏". */
    public String commitValue() {
        if (errorMessage != null) return "";
        if (expr.length() == 0) return "0";
        String live = tryEvaluateLive();
        if (live != null) return live;
        return expr.toString();
    }

    public void clear() {
        expr.setLength(0);
        justEvaluated = false;
        lastResult = "0";
        errorMessage = null;
    }

    public void backspace() {
        if (errorMessage != null) {
            clear();
            return;
        }
        if (justEvaluated) {
            justEvaluated = false;
        }
        int len = expr.length();
        if (len == 0) return;
        // Delete whole trailing function token such as "sin(", "cos(", "tan(", "log(", "ln(", "√("
        String[] funcTokens = {"sin(", "cos(", "tan(", "log(", "ln(", "√("};
        for (String tok : funcTokens) {
            if (endsWith(tok)) {
                expr.setLength(len - tok.length());
                refreshLastLive();
                return;
            }
        }
        expr.setLength(len - 1);
        refreshLastLive();
    }

    public void appendDigit(char d) {
        if (d < '0' || d > '9') return;
        clearErrorIfNeeded();
        if (justEvaluated) {
            expr.setLength(0);
            justEvaluated = false;
        }
        if (expr.length() >= MAX_EXPR_LEN) return;
        // Prevent redundant leading zero like "00" (allow "0." or replacing standalone "0")
        int numStart = currentNumberStart();
        if (numStart < expr.length() && expr.length() - numStart == 1 && expr.charAt(numStart) == '0') {
            if (d == '0') return;
            expr.setCharAt(numStart, d);
            refreshLastLive();
            return;
        }
        expr.append(d);
        refreshLastLive();
    }

    public void appendDot() {
        clearErrorIfNeeded();
        if (justEvaluated) {
            expr.setLength(0);
            expr.append("0.");
            justEvaluated = false;
            refreshLastLive();
            return;
        }
        if (expr.length() >= MAX_EXPR_LEN) return;
        int numStart = currentNumberStart();
        for (int i = numStart; i < expr.length(); i++) {
            if (expr.charAt(i) == '.') return; // already has decimal point in this number
        }
        if (expr.length() == 0 || !isDigit(lastChar())) {
            if (expr.length() > 0 && (lastChar() == ')' || lastChar() == 'π' || lastChar() == 'e' || lastChar() == '%' || lastChar() == '!')) {
                expr.append('×');
            }
            expr.append("0.");
        } else {
            expr.append('.');
        }
        refreshLastLive();
    }

    public void appendOperator(char op) {
        if (op != '+' && op != '-' && op != '×' && op != '÷' && op != '^') return;
        clearErrorIfNeeded();
        if (justEvaluated) {
            justEvaluated = false;
        }
        if (expr.length() == 0) {
            if (op == '-') {
                expr.append('-');
            }
            return;
        }
        if (expr.length() >= MAX_EXPR_LEN) return;
        char last = lastChar();
        if (last == '(') {
            if (op == '-') expr.append('-');
            return;
        }
        if (isBinaryOp(last)) {
            if (op == '-' && (last == '×' || last == '÷' || last == '^')) {
                expr.append('-');
            } else {
                // Replace previous operator (unless it's a lone leading '-')
                if (expr.length() == 1 && last == '-') return;
                expr.setCharAt(expr.length() - 1, op);
            }
            refreshLastLive();
            return;
        }
        expr.append(op);
        refreshLastLive();
    }

    public void appendPercent() {
        clearErrorIfNeeded();
        if (justEvaluated) justEvaluated = false;
        if (expr.length() == 0 || expr.length() >= MAX_EXPR_LEN) return;
        char last = lastChar();
        if (isDigit(last) || last == ')' || last == 'π' || last == 'e') {
            expr.append('%');
            refreshLastLive();
        }
    }

    public void toggleSign() {
        clearErrorIfNeeded();
        if (expr.length() == 0) {
            expr.append('-');
            return;
        }
        if (justEvaluated) {
            justEvaluated = false;
            if (expr.charAt(0) == '-') expr.deleteCharAt(0);
            else if (!"0".equals(expr.toString())) expr.insert(0, '-');
            refreshLastLive();
            return;
        }
        int numStart = currentNumberStart();
        if (numStart < expr.length()) {
            if (numStart > 0 && expr.charAt(numStart - 1) == '-') {
                boolean isUnary = (numStart == 1) || isBinaryOp(expr.charAt(numStart - 2)) || expr.charAt(numStart - 2) == '(';
                if (isUnary) {
                    expr.deleteCharAt(numStart - 1);
                } else {
                    expr.setCharAt(numStart - 1, '+');
                }
            } else if (numStart > 0 && expr.charAt(numStart - 1) == '+') {
                expr.setCharAt(numStart - 1, '-');
            } else {
                expr.insert(numStart, '-');
            }
            refreshLastLive();
        }
    }

    public void appendFunction(String fn) {
        // fn is one of "sin", "cos", "tan", "ln", "log", "√"
        clearErrorIfNeeded();
        if (justEvaluated) {
            String prev = expr.toString();
            expr.setLength(0);
            expr.append(fn).append('(').append(prev).append(')');
            justEvaluated = false;
            refreshLastLive();
            return;
        }
        if (expr.length() + fn.length() + 1 > MAX_EXPR_LEN) return;
        expr.append(fn).append('(');
        refreshLastLive();
    }

    public void appendConstant(char c) {
        if (c != 'π' && c != 'e') return;
        clearErrorIfNeeded();
        if (justEvaluated) {
            expr.setLength(0);
            justEvaluated = false;
        }
        if (expr.length() >= MAX_EXPR_LEN) return;
        expr.append(c);
        refreshLastLive();
    }

    public void appendParen(char p) {
        if (p != '(' && p != ')') return;
        clearErrorIfNeeded();
        if (justEvaluated) {
            if (p == '(') {
                expr.setLength(0);
                justEvaluated = false;
            } else {
                return;
            }
        }
        if (expr.length() >= MAX_EXPR_LEN) return;
        if (p == '(') {
            expr.append('(');
        } else {
            if (openParenCount() > 0 && expr.length() > 0 && lastChar() != '(' && !isBinaryOp(lastChar())) {
                expr.append(')');
            }
        }
        refreshLastLive();
    }

    public void appendSquare() {
        clearErrorIfNeeded();
        if (justEvaluated) justEvaluated = false;
        if (expr.length() == 0 || expr.length() + 2 > MAX_EXPR_LEN) return;
        char last = lastChar();
        if (isDigit(last) || last == ')' || last == 'π' || last == 'e') {
            expr.append("^2");
            refreshLastLive();
        }
    }

    public void appendFactorial() {
        clearErrorIfNeeded();
        if (justEvaluated) justEvaluated = false;
        if (expr.length() == 0 || expr.length() >= MAX_EXPR_LEN) return;
        char last = lastChar();
        if (isDigit(last) || last == ')') {
            expr.append('!');
            refreshLastLive();
        }
    }

    public void evaluate() {
        if (errorMessage != null) return;
        if (expr.length() == 0) {
            lastResult = "0";
            justEvaluated = true;
            return;
        }
        try {
            double val = evalExpression(expr.toString(), degreeMode);
            String formatted = formatNumber(val);
            expr.setLength(0);
            expr.append(formatted);
            lastResult = formatted;
            justEvaluated = true;
            errorMessage = null;
        } catch (CalcException ex) {
            errorMessage = ex.getMessage();
            justEvaluated = false;
        }
    }

    /** Direct pure-function evaluation API for unit testing and preview. */
    public static double evalExpression(String raw, boolean deg) throws CalcException {
        String prepared = prepareForEval(raw);
        if (prepared.isEmpty()) return 0.0;
        Parser p = new Parser(prepared, deg);
        double res = p.parseExpr();
        if (p.pos < p.s.length()) {
            throw new CalcException("算式格式错误");
        }
        if (Double.isNaN(res) || Double.isInfinite(res)) {
            throw new CalcException("结果超出范围");
        }
        return res;
    }

    public static String formatNumber(double value) throws CalcException {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new CalcException("结果超出范围");
        }
        // Clean near-zero trig/floating-point dust (e.g. sin(180°) = 1.22e-16)
        if (Math.abs(value) < 1e-12) value = 0.0;
        BigDecimal bd = new BigDecimal(value, DISPLAY_MC).stripTrailingZeros();
        if (bd.compareTo(BigDecimal.ZERO) == 0) return "0";
        double abs = Math.abs(bd.doubleValue());
        if (abs >= 1e12 || (abs > 0 && abs < 1e-7)) {
            return bd.toString();
        }
        return bd.toPlainString();
    }

    private String tryEvaluateLive() {
        if (expr.length() == 0) return null;
        String s = expr.toString();
        // Trim dangling trailing operators for live preview
        int end = s.length();
        while (end > 0 && (isBinaryOp(s.charAt(end - 1)) || s.charAt(end - 1) == '.')) {
            end--;
        }
        if (end == 0) return null;
        String trimmed = s.substring(0, end);
        try {
            double val = evalExpression(trimmed, degreeMode);
            return formatNumber(val);
        } catch (CalcException ignored) {
            return null;
        }
    }

    private void refreshLastLive() {
        String live = tryEvaluateLive();
        if (live != null) lastResult = live;
        else if (expr.length() == 0) lastResult = "0";
    }

    private void clearErrorIfNeeded() {
        if (errorMessage != null) {
            expr.setLength(0);
            errorMessage = null;
            lastResult = "0";
            justEvaluated = false;
        }
    }

    private char lastChar() {
        return expr.charAt(expr.length() - 1);
    }

    private boolean endsWith(String suffix) {
        int len = expr.length();
        int slen = suffix.length();
        if (len < slen) return false;
        for (int i = 0; i < slen; i++) {
            if (expr.charAt(len - slen + i) != suffix.charAt(i)) return false;
        }
        return true;
    }

    private int openParenCount() {
        int c = 0;
        for (int i = 0; i < expr.length(); i++) {
            char ch = expr.charAt(i);
            if (ch == '(') c++;
            else if (ch == ')') c--;
        }
        return c;
    }

    private int currentNumberStart() {
        int i = expr.length();
        while (i > 0) {
            char c = expr.charAt(i - 1);
            if (isDigit(c) || c == '.') i--;
            else break;
        }
        return i;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isBinaryOp(char c) {
        return c == '+' || c == '-' || c == '×' || c == '÷' || c == '^' || c == '*' || c == '/';
    }

    private static String prepareForEval(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ') continue;
            if (c == '*') c = '×';
            else if (c == '/') c = '÷';
            sb.append(c);
        }
        // Auto-close unmatched '(' so typing "sin(30" evaluates cleanly
        int open = 0;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '(') open++;
            else if (c == ')') open--;
        }
        while (open > 0) {
            sb.append(')');
            open--;
        }
        return sb.toString();
    }

    public static final class CalcException extends Exception {
        CalcException(String msg) { super(msg); }
    }

    /**
     * Recursive-descent expression parser supporting:
     *   expr   := term (('+' | '-') term)*       [smart calculator percentage: A + B% = A + A*(B/100)]
     *   term   := power (('×' | '÷' | implicit-mul) power)*
     *   power  := unary ('^' power)?
     *   unary  := ('+' | '-') unary | postfix
     *   postfix:= primary ('%' | '!')*
     *   primary:= number | 'π' | 'e' | '(' expr ')' | func '(' expr ')'
     */
    private static final class Parser {
        final String s;
        final boolean deg;
        int pos;

        Parser(String s, boolean deg) {
            this.s = s;
            this.deg = deg;
        }

        double parseExpr() throws CalcException {
            double left = parseTerm();
            while (pos < s.length()) {
                char op = s.charAt(pos);
                if (op != '+' && op != '-') break;
                pos++;
                int termStart = pos;
                boolean rhsIsPercentOnly = isSimplePercentTerm(termStart);
                double right = parseTerm();
                if (rhsIsPercentOnly) {
                    // Calculator standard: 200 + 10% -> 200 + 200 * 0.10 = 220
                    right = left * right;
                }
                left = (op == '+') ? (left + right) : (left - right);
            }
            return left;
        }

        /** Checks whether the next term is a standalone percentage literal like "10%" (not "10%×2"). */
        private boolean isSimplePercentTerm(int start) {
            int i = start;
            if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
            int digits = 0;
            while (i < s.length() && (isDigit(s.charAt(i)) || s.charAt(i) == '.')) {
                i++;
                digits++;
            }
            if (digits == 0 || i >= s.length() || s.charAt(i) != '%') return false;
            i++;
            if (i >= s.length()) return true;
            char next = s.charAt(i);
            return next == '+' || next == '-' || next == ')';
        }

        double parseTerm() throws CalcException {
            double left = parsePower();
            while (pos < s.length()) {
                char ch = s.charAt(pos);
                if (ch == '×') {
                    pos++;
                    left *= parsePower();
                } else if (ch == '÷') {
                    pos++;
                    double right = parsePower();
                    if (Math.abs(right) == 0.0) throw new CalcException("除数不能为0");
                    left /= right;
                } else if (startsImplicitMul(ch)) {
                    left *= parsePower();
                } else {
                    break;
                }
            }
            return left;
        }

        private boolean startsImplicitMul(char ch) {
            return ch == '(' || ch == 'π' || ch == 'e' || ch == '√'
                    || (ch >= 'a' && ch <= 'z');
        }

        double parsePower() throws CalcException {
            double base = parseUnary();
            if (pos < s.length() && s.charAt(pos) == '^') {
                pos++;
                double exp = parsePower(); // right-associative: 2^3^2 = 512
                double r = Math.pow(base, exp);
                if (Double.isNaN(r) || Double.isInfinite(r)) throw new CalcException("无效乘方运算");
                return r;
            }
            return base;
        }

        double parseUnary() throws CalcException {
            if (pos < s.length()) {
                char ch = s.charAt(pos);
                if (ch == '+') { pos++; return parseUnary(); }
                if (ch == '-') { pos++; return -parseUnary(); }
            }
            return parsePostfix();
        }

        double parsePostfix() throws CalcException {
            double val = parsePrimary();
            while (pos < s.length()) {
                char ch = s.charAt(pos);
                if (ch == '%') {
                    pos++;
                    val /= 100.0;
                } else if (ch == '!') {
                    pos++;
                    val = factorial(val);
                } else {
                    break;
                }
            }
            return val;
        }

        double parsePrimary() throws CalcException {
            if (pos >= s.length()) throw new CalcException("算式不完整");
            char ch = s.charAt(pos);
            if (ch == '(') {
                pos++;
                double val = parseExpr();
                if (pos >= s.length() || s.charAt(pos) != ')') {
                    throw new CalcException("括号不匹配");
                }
                pos++;
                return val;
            }
            if (ch == 'π') {
                pos++;
                return Math.PI;
            }
            if (ch == 'e' && (pos + 1 >= s.length() || !isLetter(s.charAt(pos + 1)))) {
                pos++;
                return Math.E;
            }
            if (ch == '√') {
                pos++;
                double arg = (pos < s.length() && s.charAt(pos) == '(') ? parsePrimary() : parseUnary();
                if (arg < 0) throw new CalcException("负数不能开平方");
                return Math.sqrt(arg);
            }
            if (isLetter(ch)) {
                int start = pos;
                while (pos < s.length() && isLetter(s.charAt(pos))) pos++;
                String name = s.substring(start, pos);
                double arg = parsePrimary();
                return evalFunction(name, arg);
            }
            if (isDigit(ch) || ch == '.') {
                int start = pos;
                boolean seenDot = false;
                while (pos < s.length()) {
                    char c = s.charAt(pos);
                    if (isDigit(c)) pos++;
                    else if (c == '.' && !seenDot) { seenDot = true; pos++; }
                    else break;
                }
                // Optional scientific notation in evaluated result reuse (e.g. 1.2E+15)
                if (pos < s.length() && (s.charAt(pos) == 'E' || s.charAt(pos) == 'e')
                        && pos + 1 < s.length()
                        && (isDigit(s.charAt(pos + 1)) || s.charAt(pos + 1) == '+' || s.charAt(pos + 1) == '-')) {
                    pos++;
                    if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                    while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
                }
                try {
                    return Double.parseDouble(s.substring(start, pos));
                } catch (NumberFormatException ex) {
                    throw new CalcException("数字格式错误");
                }
            }
            throw new CalcException("无效字符");
        }

        private double evalFunction(String name, double x) throws CalcException {
            if ("sin".equals(name)) {
                double rad = deg ? Math.toRadians(x) : x;
                return Math.sin(rad);
            } else if ("cos".equals(name)) {
                double rad = deg ? Math.toRadians(x) : x;
                return Math.cos(rad);
            } else if ("tan".equals(name)) {
                if (deg && Math.abs(((x % 180.0) + 180.0) % 180.0 - 90.0) < 1e-9) {
                    throw new CalcException("正切无定义");
                }
                double rad = deg ? Math.toRadians(x) : x;
                return Math.tan(rad);
            } else if ("ln".equals(name)) {
                if (x <= 0) throw new CalcException("对数真数须大于0");
                return Math.log(x);
            } else if ("log".equals(name)) {
                if (x <= 0) throw new CalcException("对数真数须大于0");
                return Math.log10(x);
            }
            throw new CalcException("未知函数");
        }

        private static double factorial(double x) throws CalcException {
            if (x < 0 || Math.abs(x - Math.rint(x)) > 1e-9 || x > 170) {
                throw new CalcException("阶乘须为0~170整数");
            }
            int n = (int) Math.rint(x);
            double acc = 1.0;
            for (int i = 2; i <= n; i++) acc *= i;
            return acc;
        }

        private static boolean isLetter(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        }
    }
}
