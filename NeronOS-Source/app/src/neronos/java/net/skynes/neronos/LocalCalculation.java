package net.skynes.neronos;

import java.math.BigDecimal;
import java.util.regex.Pattern;

final class LocalCalculation {
    private static final Pattern REQUEST = Pattern.compile(
            "(?iu)^(?:(посчитай|вычисли|рассчитай|сколько будет|calculate|compute|what is)\\s*+(?::\\s*+)?)?"
                    + "([0-9.,+*/×÷−()\\s-]++)[=?]?(?:\\s*+(?:только число|only the number|number only)\\.?)?$");
    private final String expression;
    private int position;

    private LocalCalculation(String expression) {
        this.expression = expression;
    }

    static String evaluate(String text) {
        if (text.length() > 256) return null;
        var request = REQUEST.matcher(text);
        if (!request.matches()) return null;
        String source = request.group(2).strip().replace('×', '*').replace('÷', '/').replace('−', '-').replace(',', '.');
        if (source.endsWith(".")) source = source.substring(0, source.length() - 1).stripTrailing();
        if (source.chars().noneMatch(Character::isDigit) || source.chars().noneMatch(token -> "+*/-".indexOf(token) >= 0)) return null;
        if (request.group(1) == null && (source.matches("[+-]?[0-9.]+")
                || source.matches("[0-9]{1,4}[-/][0-9]{1,2}[-/][0-9]{1,4}"))) return null;
        var parser = new LocalCalculation(source);
        try {
            BigDecimal value = parser.sum(0);
            if (parser.position != source.length()) return "";
            return value.stripTrailingZeros().toPlainString();
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return "";
        }
    }

    private boolean take(char token) {
        while (position < expression.length() && Character.isWhitespace(expression.charAt(position))) position++;
        if (position == expression.length() || expression.charAt(position) != token) return false;
        position++;
        return true;
    }

    private BigDecimal sum(int depth) {
        BigDecimal value = product(depth);
        while (true) {
            if (take('+')) value = value.add(product(depth));
            else if (take('-')) value = value.subtract(product(depth));
            else return value;
        }
    }

    private BigDecimal product(int depth) {
        BigDecimal value = factor(depth);
        while (true) {
            if (take('*')) value = value.multiply(factor(depth));
            else if (take('/')) value = value.divide(factor(depth));
            else return value;
        }
    }

    private BigDecimal factor(int depth) {
        if (depth > 16) throw new IllegalArgumentException();
        if (take('-')) return factor(depth + 1).negate();
        if (take('(')) {
            BigDecimal value = sum(depth + 1);
            if (!take(')')) throw new IllegalArgumentException();
            return value;
        }
        int start = position;
        while (position < expression.length()) {
            char next = expression.charAt(position);
            if (!Character.isDigit(next) && next != '.') break;
            position++;
        }
        return new BigDecimal(expression.substring(start, position));
    }
}
