package cc.thonly.wikikernel.plugin.aiagent.service;

import java.math.BigDecimal;
import java.math.MathContext;

/** Decimal arithmetic only. The length bound also bounds parser recursion. */
final class Calculator {
    private static final MathContext MC = MathContext.DECIMAL128;
    private final String input;
    private int pos;

    private Calculator(String input) { this.input = input; }

    static String calculate(String input) {
        if (input.length() > 200) throw new IllegalArgumentException();
        var parser = new Calculator(input);
        var value = parser.sum();
        if (parser.pos != input.length()) throw new IllegalArgumentException();
        return value.stripTrailingZeros().toPlainString();
    }

    private boolean take(char token) {
        while (pos < input.length() && input.charAt(pos) == ' ') pos++;
        if (pos == input.length() || input.charAt(pos) != token) return false;
        pos++;
        return true;
    }

    private BigDecimal sum() {
        BigDecimal n = product();
        while (true) {
            if (take('+')) n = n.add(product(), MC);
            else if (take('-')) n = n.subtract(product(), MC);
            else return n;
        }
    }

    private BigDecimal product() {
        BigDecimal n = factor();
        while (true) {
            if (take('*') || take('×')) n = n.multiply(factor(), MC);
            else if (take('/') || take('÷')) n = n.divide(factor(), MC);
            else return n;
        }
    }

    private BigDecimal factor() {
        if (take('-')) return factor().negate();
        if (take('+')) return factor();
        if (take('(')) {
            var n = sum();
            if (!take(')')) throw new IllegalArgumentException();
            return n;
        }
        int start = pos;
        while (pos < input.length() && "0123456789.".indexOf(input.charAt(pos)) >= 0) pos++;
        return new BigDecimal(input.substring(start, pos), MC);
    }
}
