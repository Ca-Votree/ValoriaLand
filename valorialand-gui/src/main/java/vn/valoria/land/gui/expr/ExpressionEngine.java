package vn.valoria.land.gui.expr;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Sandboxed expression tokenizer, AST parser, and evaluator per Appendix B (no eval, no reflection).
 */
public final class ExpressionEngine {
    public static final int MAX_LENGTH = 256;
    public static final int MAX_DEPTH = 16;

    private static final Set<String> WHITELISTED_VARS = Set.of(
            "status", "land_type", "rent_price", "sale_price", "rent_enabled", "sale_enabled",
            "balance", "is_mine", "is_admin", "player.lands_rented", "player.lands_owned",
            "limit.rent", "limit.own", "page", "max_page", "y", "tool", "role", "world",
            "AVAILABLE", "RENTED", "OWNED", "EXPIRED_LOCKED", "MAINTENANCE", "DISABLED",
            "true", "false"
    );

    public interface EvalContext {
        Object variable(String name);
        boolean hasPermission(String node);
        boolean hasItem(String name);
        boolean isMine();
        boolean isAdmin();
        default String resolvePlaceholder(String placeholder) { return ""; }
    }

    @FunctionalInterface
    public interface CompiledExpression {
        boolean evaluate(EvalContext ctx);
    }

    private enum TokType {
        IDENT, NUMBER, STRING, OP, LPAREN, RPAREN, NOT, AND, OR, EOF
    }

    private record Token(TokType type, String text) {}

    private ExpressionEngine() {}

    public static CompiledExpression compile(String input) {
        if (input == null || input.isBlank()) return ctx -> true;
        if (input.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Expression exceeds max length (" + MAX_LENGTH + ")");
        }
        List<Token> tokens = tokenize(input);
        Parser parser = new Parser(tokens);
        Node root = parser.parseOr(0);
        if (parser.peek().type() != TokType.EOF) {
            throw new IllegalArgumentException("Unexpected trailing token: " + parser.peek().text());
        }
        return ctx -> asBool(root.eval(ctx));
    }

    public static boolean isAllowedVariable(String name) {
        return WHITELISTED_VARS.contains(name) || name.startsWith("filter.");
    }

    private static List<Token> tokenize(String s) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '(') { tokens.add(new Token(TokType.LPAREN, "(")); i++; continue; }
            if (c == ')') { tokens.add(new Token(TokType.RPAREN, ")")); i++; continue; }
            if (c == '&' && i + 1 < s.length() && s.charAt(i + 1) == '&') {
                tokens.add(new Token(TokType.AND, "&&")); i += 2; continue;
            }
            if (c == '|' && i + 1 < s.length() && s.charAt(i + 1) == '|') {
                tokens.add(new Token(TokType.OR, "||")); i += 2; continue;
            }
            if ((c == '=' || c == '!' || c == '>' || c == '<') && i + 1 < s.length() && s.charAt(i + 1) == '=') {
                tokens.add(new Token(TokType.OP, s.substring(i, i + 2))); i += 2; continue;
            }
            if (c == '>' || c == '<') {
                tokens.add(new Token(TokType.OP, String.valueOf(c))); i++; continue;
            }
            if (c == '!') {
                tokens.add(new Token(TokType.NOT, "!")); i++; continue;
            }
            if (c == '\'' || c == '"') {
                char quote = c;
                int start = ++i;
                while (i < s.length() && s.charAt(i) != quote) i++;
                if (i >= s.length()) throw new IllegalArgumentException("Unterminated string literal");
                tokens.add(new Token(TokType.STRING, s.substring(start, i)));
                i++;
                continue;
            }
            if (c == '%') {
                int start = i++;
                while (i < s.length() && s.charAt(i) != '%') i++;
                if (i >= s.length()) throw new IllegalArgumentException("Unterminated placeholder");
                tokens.add(new Token(TokType.STRING, s.substring(start, i + 1)));
                i++;
                continue;
            }
            if (Character.isDigit(c) || (c == '-' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                int start = i++;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                tokens.add(new Token(TokType.NUMBER, s.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == '.') {
                int start = i++;
                while (i < s.length()) {
                    char ch = s.charAt(i);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.' || ch == '-') i++;
                    else break;
                }
                tokens.add(new Token(TokType.IDENT, s.substring(start, i)));
                continue;
            }
            throw new IllegalArgumentException("Unexpected character in expression: '" + c + "'");
        }
        tokens.add(new Token(TokType.EOF, ""));
        return tokens;
    }

    private interface Node {
        Object eval(EvalContext ctx);
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int pos = 0;

        Parser(List<Token> tokens) { this.tokens = tokens; }
        Token peek() { return tokens.get(pos); }
        Token next() { return tokens.get(pos++); }

        Node parseOr(int depth) {
            checkDepth(depth);
            Node left = parseAnd(depth);
            while (peek().type() == TokType.OR) {
                next();
                Node right = parseAnd(depth);
                Node l = left;
                left = ctx -> asBool(l.eval(ctx)) || asBool(right.eval(ctx));
            }
            return left;
        }

        Node parseAnd(int depth) {
            checkDepth(depth);
            Node left = parseNot(depth);
            while (peek().type() == TokType.AND) {
                next();
                Node right = parseNot(depth);
                Node l = left;
                left = ctx -> asBool(l.eval(ctx)) && asBool(right.eval(ctx));
            }
            return left;
        }

        Node parseNot(int depth) {
            checkDepth(depth);
            if (peek().type() == TokType.NOT) {
                next();
                Node inner = parseNot(depth + 1);
                return ctx -> !asBool(inner.eval(ctx));
            }
            if (peek().type() == TokType.LPAREN) {
                next();
                Node inner = parseOr(depth + 1);
                if (peek().type() != TokType.RPAREN) {
                    throw new IllegalArgumentException("Expected closing ')'");
                }
                next();
                return inner;
            }
            return parseCmp(depth);
        }

        Node parseCmp(int depth) {
            checkDepth(depth);
            Token first = peek();
            if (first.type() == TokType.IDENT) {
                String name = first.text();
                if ("permission".equals(name)) {
                    next();
                    Token arg = next();
                    if (arg.type() != TokType.IDENT && arg.type() != TokType.STRING) {
                        throw new IllegalArgumentException("Expected permission node");
                    }
                    String node = arg.text();
                    return ctx -> ctx.hasPermission(node);
                }
                if ("has-item".equals(name)) {
                    next();
                    Token arg = next();
                    String item = arg.text();
                    return ctx -> ctx.hasItem(item);
                }
                if ("placeholder".equals(name)) {
                    next();
                    Token ph = next();
                    String phKey = ph.text();
                    if (peek().type() == TokType.OP) {
                        String op = next().text();
                        Node rhs = parseValue();
                        return ctx -> compareValues(ctx.resolvePlaceholder(phKey), op, rhs.eval(ctx));
                    }
                    return ctx -> {
                        String val = ctx.resolvePlaceholder(phKey);
                        return val != null && !val.isEmpty() && !"false".equalsIgnoreCase(val) && !"0".equals(val);
                    };
                }
            }
            Node left = parseValue();
            if (peek().type() == TokType.OP) {
                String op = next().text();
                Node right = parseValue();
                return ctx -> compareValues(left.eval(ctx), op, right.eval(ctx));
            }
            return left;
        }

        Node parseValue() {
            Token tok = next();
            return switch (tok.type()) {
                case NUMBER -> {
                    double num = Double.parseDouble(tok.text());
                    yield ctx -> num;
                }
                case STRING -> {
                    String str = tok.text();
                    yield ctx -> str;
                }
                case IDENT -> {
                    String var = tok.text();
                    if (!isAllowedVariable(var)) {
                        throw new IllegalArgumentException("Unknown or disallowed expression variable: " + var);
                    }
                    yield switch (var) {
                        case "true" -> ctx -> Boolean.TRUE;
                        case "false" -> ctx -> Boolean.FALSE;
                        case "AVAILABLE", "RENTED", "OWNED", "EXPIRED_LOCKED", "MAINTENANCE", "DISABLED" -> ctx -> var;
                        case "is_mine" -> EvalContext::isMine;
                        case "is_admin" -> EvalContext::isAdmin;
                        default -> ctx -> ctx.variable(var);
                    };
                }
                default -> throw new IllegalArgumentException("Expected value, got: " + tok.text());
            };
        }

        private void checkDepth(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("Expression exceeds max nesting depth (" + MAX_DEPTH + ")");
            }
        }
    }

    private static boolean asBool(Object val) {
        if (val == null) return false;
        if (val instanceof Boolean b) return b;
        if (val instanceof Number n) return n.doubleValue() != 0.0;
        String s = val.toString();
        return !s.isEmpty() && !"false".equalsIgnoreCase(s) && !"0".equals(s);
    }

    private static boolean compareValues(Object left, String op, Object right) {
        if (left == null || right == null) {
            return switch (op) {
                case "==" -> left == right;
                case "!=" -> left != right;
                default -> false;
            };
        }
        Double ln = toDouble(left);
        Double rn = toDouble(right);
        if (ln != null && rn != null) {
            int cmp = Double.compare(ln, rn);
            return switch (op) {
                case "==" -> cmp == 0;
                case "!=" -> cmp != 0;
                case ">" -> cmp > 0;
                case ">=" -> cmp >= 0;
                case "<" -> cmp < 0;
                case "<=" -> cmp <= 0;
                default -> false;
            };
        }
        String ls = left.toString();
        String rs = right.toString();
        return switch (op) {
            case "==" -> ls.equalsIgnoreCase(rs);
            case "!=" -> !ls.equalsIgnoreCase(rs);
            default -> false;
        };
    }

    private static Double toDouble(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(o.toString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
