package eu.vnagy.hubstitute.core.actions;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * The part of GitHub Actions' expression language that {@code run-name} needs (DESIGN.md §8):
 * {@code ${{ }}} interpolation, literals, property access, {@code ! == != < <= > >= && ||}, and
 * {@code format}, {@code contains}, {@code startsWith}, {@code endsWith} and {@code toJSON}.
 *
 * <p>Values are {@code null}, {@link Boolean}, {@link Double}, {@link String} or a JSON object or
 * array. Arrays can't be indexed. As on GitHub (the docs' "Expressions" page): a missing property
 * is {@code null}; property names and string comparisons ignore case; {@code ==} between different
 * types compares numbers; {@code &&} and {@code ||} give an operand; and {@code null} interpolates
 * as nothing.
 */
final class Expressions {

  /** An expression that doesn't parse, or calls what doesn't exist. */
  static final class InvalidExpression extends RuntimeException {
    InvalidExpression(String message) {
      super(message);
    }
  }

  private Expressions() {}

  /** {@code template}, with each {@code ${{ … }}} replaced by its value. */
  static String interpolate(String template, Map<String, JsonNode> contexts) {
    StringBuilder out = new StringBuilder();
    int at = 0;
    while (true) {
      int open = template.indexOf("${{", at);
      if (open < 0) {
        out.append(template, at, template.length());
        return out.toString();
      }
      out.append(template, at, open);
      Parser parser = new Parser(template, open + 3, contexts);
      Object value = parser.expression();
      parser.skipSpace();
      if (!template.startsWith("}}", parser.at)) {
        throw new InvalidExpression("Expected }} at " + parser.at);
      }
      out.append(text(value));
      at = parser.at + 2;
    }
  }

  /** How a value is interpolated. */
  private static String text(Object value) {
    return switch (value) {
      case null -> "";
      case Double number -> number(number);
      case String string -> string;
      case Boolean bool -> bool.toString();
      default -> json(value, "");
    };
  }

  private static String number(double number) {
    return BigDecimal.valueOf(number).stripTrailingZeros().toPlainString();
  }

  /** {@code toJSON}'s: indented by two spaces. */
  private static String json(Object value, String indent) {
    return switch (value) {
      case null -> "null";
      case Double number -> number(number);
      case Boolean bool -> bool.toString();
      case String string -> quote(string);
      case JsonNode node when node.isObject() -> {
        if (node.isEmpty()) {
          yield "{}";
        }
        String inner = indent + "  ";
        List<String> members = new ArrayList<>();
        for (Map.Entry<String, JsonNode> member : node.properties()) {
          members.add(
              inner + quote(member.getKey()) + ": " + json(scalar(member.getValue()), inner));
        }
        yield "{\n" + String.join(",\n", members) + "\n" + indent + "}";
      }
      default -> {
        JsonNode node = (JsonNode) value;
        if (node.isEmpty()) {
          yield "[]";
        }
        String inner = indent + "  ";
        List<String> items = new ArrayList<>();
        node.forEach(item -> items.add(inner + json(scalar(item), inner)));
        yield "[\n" + String.join(",\n", items) + "\n" + indent + "]";
      }
    };
  }

  private static String quote(String string) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : string.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }

  /** A JSON value as an expression value: scalars become Java values. */
  private static Object scalar(JsonNode node) {
    if (node.isNull()) {
      return null;
    }
    if (node.isBoolean()) {
      return node.booleanValue();
    }
    if (node.isNumber()) {
      return node.doubleValue();
    }
    if (node.isString()) {
      return node.stringValue();
    }
    return node;
  }

  private static boolean truthy(Object value) {
    return switch (value) {
      case null -> false;
      case Boolean bool -> bool;
      case Double number -> number != 0 && !number.isNaN();
      case String string -> !string.isEmpty();
      default -> true;
    };
  }

  /** As GitHub converts for comparisons. */
  private static double toNumber(Object value) {
    return switch (value) {
      case null -> 0;
      case Boolean bool -> bool ? 1 : 0;
      case Double number -> number;
      case String string -> parseNumber(string.strip());
      default -> Double.NaN;
    };
  }

  private static double parseNumber(String string) {
    if (string.isEmpty()) {
      return 0;
    }
    try {
      if (string.startsWith("0x")) {
        return Long.parseLong(string.substring(2), 16);
      }
      return Double.parseDouble(string);
    } catch (NumberFormatException e) {
      return Double.NaN;
    }
  }

  private static boolean equal(Object a, Object b) {
    if (a instanceof String x && b instanceof String y) {
      return x.equalsIgnoreCase(y);
    }
    if (a instanceof JsonNode || b instanceof JsonNode) {
      return a == b;
    }
    if (a == null && b == null) {
      return true;
    }
    return toNumber(a) == toNumber(b);
  }

  /** {@code <} and friends: strings by text, ignoring case; anything else as numbers. */
  private static int compare(Object a, Object b) {
    if (a instanceof String x && b instanceof String y) {
      return Integer.signum(x.compareToIgnoreCase(y));
    }
    double x = toNumber(a);
    double y = toNumber(b);
    if (Double.isNaN(x) || Double.isNaN(y)) {
      return 2; // Unordered: no comparison holds.
    }
    return Double.compare(x, y);
  }

  private static String lower(Object value) {
    return text(value).toLowerCase(Locale.ROOT);
  }

  /** Recursive descent over one expression, from {@code at}. */
  private static final class Parser {

    private final String source;
    private final Map<String, JsonNode> contexts;
    private int at;

    Parser(String source, int at, Map<String, JsonNode> contexts) {
      this.source = source;
      this.at = at;
      this.contexts = contexts;
    }

    Object expression() {
      Object left = and();
      while (take("||")) {
        Object right = and();
        left = truthy(left) ? left : right;
      }
      return left;
    }

    private Object and() {
      Object left = comparison();
      while (take("&&")) {
        Object right = comparison();
        left = truthy(left) ? right : left;
      }
      return left;
    }

    private Object comparison() {
      Object left = unary();
      while (true) {
        if (take("==")) {
          left = equal(left, unary());
        } else if (take("!=")) {
          left = !equal(left, unary());
        } else if (take("<=")) {
          int c = compare(left, unary());
          left = c == -1 || c == 0;
        } else if (take(">=")) {
          int c = compare(left, unary());
          left = c == 1 || c == 0;
        } else if (take("<")) {
          left = compare(left, unary()) == -1;
        } else if (take(">")) {
          left = compare(left, unary()) == 1;
        } else {
          return left;
        }
      }
    }

    private Object unary() {
      if (take("!")) {
        return !truthy(unary());
      }
      return access(primary());
    }

    private Object access(Object value) {
      while (true) {
        skipSpace();
        if (peek() == '.') {
          at++;
          value = property(value, identifier());
        } else if (peek() == '[') {
          at++;
          Object key = expression();
          expect("]");
          value = property(value, text(key));
        } else {
          return value;
        }
      }
    }

    private static Object property(Object value, String name) {
      if (!(value instanceof JsonNode node)) {
        return null;
      }
      JsonNode exact = node.get(name);
      if (exact != null) {
        return scalar(exact);
      }
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        if (member.getKey().equalsIgnoreCase(name)) {
          return scalar(member.getValue());
        }
      }
      return null;
    }

    private Object primary() {
      skipSpace();
      char c = peek();
      if (c == '(') {
        at++;
        Object value = expression();
        expect(")");
        return value;
      }
      if (c == '\'') {
        return string();
      }
      if (Character.isDigit(c) || c == '-' || c == '+' || c == '.') {
        return numberLiteral();
      }
      if (Character.isLetter(c) || c == '_') {
        String name = identifier();
        skipSpace();
        if (peek() == '(') {
          at++;
          return call(name, arguments());
        }
        return switch (name.toLowerCase(Locale.ROOT)) {
          case "true" -> true;
          case "false" -> false;
          case "null" -> null;
          default -> {
            JsonNode context = contexts.get(name.toLowerCase(Locale.ROOT));
            if (context == null) {
              throw new InvalidExpression("Unrecognized named-value: '" + name + "'");
            }
            yield scalar(context);
          }
        };
      }
      throw new InvalidExpression("Unexpected symbol at " + at);
    }

    private List<Object> arguments() {
      List<Object> arguments = new ArrayList<>();
      skipSpace();
      if (take(")")) {
        return arguments;
      }
      do {
        arguments.add(expression());
      } while (take(","));
      expect(")");
      return arguments;
    }

    private static Object call(String name, List<Object> args) {
      switch (name.toLowerCase(Locale.ROOT)) {
        case "contains" -> {
          arity(name, args, 2);
          return lower(args.get(0)).contains(lower(args.get(1)));
        }
        case "startswith" -> {
          arity(name, args, 2);
          return lower(args.get(0)).startsWith(lower(args.get(1)));
        }
        case "endswith" -> {
          arity(name, args, 2);
          return lower(args.get(0)).endsWith(lower(args.get(1)));
        }
        case "tojson" -> {
          arity(name, args, 1);
          return json(args.get(0), "");
        }
        case "format" -> {
          if (args.isEmpty()) {
            throw new InvalidExpression("format needs a format string");
          }
          return format(text(args.get(0)), args.subList(1, args.size()));
        }
        default -> throw new InvalidExpression("Unrecognized function: '" + name + "'");
      }
    }

    private static void arity(String name, List<Object> args, int count) {
      if (args.size() != count) {
        throw new InvalidExpression(name + " takes " + count + " arguments");
      }
    }

    /** {@code {0}} is the first argument; {@code {{} and {@code }}} are braces. */
    private static String format(String format, List<Object> args) {
      StringBuilder out = new StringBuilder();
      for (int i = 0; i < format.length(); i++) {
        char c = format.charAt(i);
        if (format.startsWith("{{", i) || format.startsWith("}}", i)) {
          out.append(c);
          i++;
        } else if (c == '{') {
          int close = format.indexOf('}', i);
          if (close < 0) {
            throw new InvalidExpression("Invalid format string");
          }
          int index;
          try {
            index = Integer.parseInt(format.substring(i + 1, close));
          } catch (NumberFormatException e) {
            throw new InvalidExpression("Invalid format string");
          }
          if (index < 0 || index >= args.size()) {
            throw new InvalidExpression("Invalid format string");
          }
          out.append(text(args.get(index)));
          i = close;
        } else {
          out.append(c);
        }
      }
      return out.toString();
    }

    private String string() {
      at++;
      StringBuilder out = new StringBuilder();
      while (at < source.length()) {
        char c = source.charAt(at++);
        if (c == '\'') {
          if (peek() == '\'') {
            out.append('\'');
            at++;
          } else {
            return out.toString();
          }
        } else {
          out.append(c);
        }
      }
      throw new InvalidExpression("Unterminated string");
    }

    private Double numberLiteral() {
      int start = at;
      while (at < source.length()
          && (Character.isLetterOrDigit(source.charAt(at))
              || "+-.".indexOf(source.charAt(at)) >= 0)) {
        at++;
      }
      String literal = source.substring(start, at);
      boolean negative = literal.startsWith("-");
      String digits = negative || literal.startsWith("+") ? literal.substring(1) : literal;
      double value = parseNumber(digits);
      if (Double.isNaN(value) || digits.isEmpty()) {
        throw new InvalidExpression("Invalid number: " + literal);
      }
      return negative ? -value : value;
    }

    private String identifier() {
      skipSpace();
      int start = at;
      while (at < source.length()
          && (Character.isLetterOrDigit(source.charAt(at))
              || source.charAt(at) == '_'
              || source.charAt(at) == '-')) {
        at++;
      }
      if (start == at) {
        throw new InvalidExpression("Expected a name at " + at);
      }
      return source.substring(start, at);
    }

    private boolean take(String token) {
      skipSpace();
      if (source.startsWith(token, at)) {
        at += token.length();
        return true;
      }
      return false;
    }

    private void expect(String token) {
      if (!take(token)) {
        throw new InvalidExpression("Expected " + token + " at " + at);
      }
    }

    void skipSpace() {
      while (at < source.length() && Character.isWhitespace(source.charAt(at))) {
        at++;
      }
    }

    private char peek() {
      return at < source.length() ? source.charAt(at) : '\0';
    }
  }
}
