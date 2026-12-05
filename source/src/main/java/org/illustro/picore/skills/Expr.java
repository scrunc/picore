package org.illustro.picore.skills;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Tiny numeric expression language used everywhere in a kit (damage, conditions, HUD bars).
 *
 * <p>Compiled once per kit into a tree of {@code Expr} nodes; names are bound to resolver lambdas at compile
 * time by a {@link Binder}, so evaluating costs no map lookups and no allocation. Booleans are 0 / 1.
 * Grammar: {@code a ? b : c}, {@code || && !}, {@code == != < <= > >=}, {@code + - * / %}, unary minus,
 * numbers, names ({@code var.heat}, {@code cd.hellflare}, {@code now} ...) and functions
 * {@code min max abs floor ceil round clamp rand}.
 */
@FunctionalInterface
public interface Expr {

    double eval(Ctx c);

    default boolean test(Ctx c) { return eval(c) != 0; }

    Expr ZERO = c -> 0;
    Expr ONE = c -> 1;

    /** Resolves a name to a value source; returns null for an unknown name. */
    @FunctionalInterface
    interface Binder {
        Expr bind(String name);

        /** A kit-specific function such as {@code scale(dist)}; null = unknown. */
        default Expr bindFn(String name, List<Expr> args) { return null; }
    }

    static Expr constant(double v) { return c -> v; }

    /** Parses a YAML value (number, boolean or expression string). Null / blank = {@code fallback}. */
    static Expr of(Object raw, Binder b, Expr fallback) {
        if (raw == null) return fallback;
        if (raw instanceof Number n) return constant(n.doubleValue());
        if (raw instanceof Boolean bo) return bo ? ONE : ZERO;
        String s = raw.toString().trim();
        if (s.isEmpty()) return fallback;
        try { return constant(Double.parseDouble(s)); } catch (NumberFormatException ignored) { }
        return new Parser(s, b).parse();
    }

    final class ParseException extends IllegalArgumentException {
        ParseException(String msg) { super(msg); }
    }

    final class Parser {
        private final String s;
        private final Binder binder;
        private int i;

        Parser(String s, Binder binder) { this.s = s; this.binder = binder; }

        Expr parse() {
            Expr e = ternary();
            ws();
            if (i < s.length()) throw err("unexpected '" + s.charAt(i) + "'");
            return e;
        }

        private ParseException err(String m) { return new ParseException(m + " at " + i + " in: " + s); }

        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

        private boolean eat(String tok) {
            ws();
            if (s.startsWith(tok, i)) { i += tok.length(); return true; }
            return false;
        }

        private Expr ternary() {
            Expr cond = or();
            if (eat("?")) {
                Expr a = ternary();
                if (!eat(":")) throw err("expected ':'");
                Expr b = ternary();
                return c -> cond.eval(c) != 0 ? a.eval(c) : b.eval(c);
            }
            return cond;
        }

        private Expr or() {
            Expr l = and();
            while (eat("||")) { Expr a = l, r = and(); l = c -> (a.eval(c) != 0 || r.eval(c) != 0) ? 1 : 0; }
            return l;
        }

        private Expr and() {
            Expr l = cmp();
            while (eat("&&")) { Expr a = l, r = cmp(); l = c -> (a.eval(c) != 0 && r.eval(c) != 0) ? 1 : 0; }
            return l;
        }

        private Expr cmp() {
            Expr l = add();
            while (true) {
                Expr a = l;
                if (eat("==")) { Expr r = add(); l = c -> a.eval(c) == r.eval(c) ? 1 : 0; }
                else if (eat("!=")) { Expr r = add(); l = c -> a.eval(c) != r.eval(c) ? 1 : 0; }
                else if (eat("<=")) { Expr r = add(); l = c -> a.eval(c) <= r.eval(c) ? 1 : 0; }
                else if (eat(">=")) { Expr r = add(); l = c -> a.eval(c) >= r.eval(c) ? 1 : 0; }
                else if (eat("<")) { Expr r = add(); l = c -> a.eval(c) < r.eval(c) ? 1 : 0; }
                else if (eat(">")) { Expr r = add(); l = c -> a.eval(c) > r.eval(c) ? 1 : 0; }
                else return l;
            }
        }

        private Expr add() {
            Expr l = mul();
            while (true) {
                Expr a = l;
                if (eat("+")) { Expr r = mul(); l = c -> a.eval(c) + r.eval(c); }
                else if (eat("-")) { Expr r = mul(); l = c -> a.eval(c) - r.eval(c); }
                else return l;
            }
        }

        private Expr mul() {
            Expr l = unary();
            while (true) {
                Expr a = l;
                if (eat("*")) { Expr r = unary(); l = c -> a.eval(c) * r.eval(c); }
                else if (eat("/")) { Expr r = unary(); l = c -> { double d = r.eval(c); return d == 0 ? 0 : a.eval(c) / d; }; }
                else if (eat("%")) { Expr r = unary(); l = c -> { double d = r.eval(c); return d == 0 ? 0 : a.eval(c) % d; }; }
                else return l;
            }
        }

        private Expr unary() {
            if (eat("!")) { Expr e = unary(); return c -> e.eval(c) == 0 ? 1 : 0; }
            if (eat("-")) { Expr e = unary(); return c -> -e.eval(c); }
            return atom();
        }

        private Expr atom() {
            ws();
            if (eat("(")) {
                Expr e = ternary();
                if (!eat(")")) throw err("expected ')'");
                return e;
            }
            if (i >= s.length()) throw err("unexpected end");
            char ch = s.charAt(i);
            if (Character.isDigit(ch) || ch == '.') {
                int st = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                return constant(Double.parseDouble(s.substring(st, i)));
            }
            if (Character.isLetter(ch) || ch == '_') {
                int st = i;
                while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '.')) i++;
                String name = s.substring(st, i);
                if (eat("(")) return call(name.toLowerCase(Locale.ROOT));
                if (name.equals("true")) return ONE;
                if (name.equals("false")) return ZERO;
                Expr bound = binder == null ? null : binder.bind(name);
                if (bound == null) throw err("unknown name '" + name + "'");
                return bound;
            }
            throw err("unexpected '" + ch + "'");
        }

        private Expr call(String fn) {
            List<Expr> args = new ArrayList<>();
            if (!eat(")")) {
                do { args.add(ternary()); } while (eat(","));
                if (!eat(")")) throw err("expected ')'");
            }
            Expr a = args.isEmpty() ? ZERO : args.get(0);
            Expr b = args.size() > 1 ? args.get(1) : ZERO;
            Expr d = args.size() > 2 ? args.get(2) : ZERO;
            return switch (fn) {
                case "min" -> c -> Math.min(a.eval(c), b.eval(c));
                case "max" -> c -> Math.max(a.eval(c), b.eval(c));
                case "abs" -> c -> Math.abs(a.eval(c));
                case "floor" -> c -> Math.floor(a.eval(c));
                case "ceil" -> c -> Math.ceil(a.eval(c));
                case "round" -> c -> Math.round(a.eval(c));
                case "clamp" -> c -> Math.max(b.eval(c), Math.min(d.eval(c), a.eval(c)));
                case "rand" -> c -> {
                    double lo = a.eval(c), hi = b.eval(c);
                    return hi <= lo ? lo : ThreadLocalRandom.current().nextDouble(lo, hi);
                };
                case "randint" -> c -> {
                    int lo = (int) a.eval(c), hi = (int) b.eval(c);
                    return hi <= lo ? lo : ThreadLocalRandom.current().nextInt(lo, hi + 1);
                };
                default -> {
                    Expr bound = binder == null ? null : binder.bindFn(fn, args);
                    if (bound != null) yield bound;
                    throw err("unknown function '" + fn + "'");
                }
            };
        }
    }
}
