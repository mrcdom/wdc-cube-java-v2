package br.com.wdc.store.test.hostile;

import java.util.List;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Tuple;
import net.jqwik.api.Tuple.Tuple2;

/**
 * Generators of request bodies no client of this project sends: JSON whose shape is close to a real request (the field
 * names are the API's) with values of any type, criteria with operators and values out of place, deep nesting, and
 * text that is not JSON at all.
 */
final class HostileJson {

    private HostileJson() {
    }

    static <T> Tuple2<Integer, Arbitrary<? extends T>> weighted(int weight, Arbitrary<? extends T> arbitrary) {
        return Tuple.of(weight, arbitrary);
    }

    /** Field names the API reads somewhere, so the body reaches the code past the first unknown key. */
    static final List<String> NAMES = List.of("id", "name", "price", "description", "image", "userName", "password",
            "roles", "buyDate", "user", "items", "amount", "product", "purchase", "productId", "purchaseId",
            "purchaseItemId", "userId", "projection", "offset", "limit", "page", "pageSize", "orderBy", "or", "p", "o",
            "v", "where", "shape", "nonce", "proof", "refreshToken", "anyOf", "__proto__", "");

    static final List<String> OPERATORS = List.of("EQ", "NE", "IN", "IS_NULL", "IS_NOT_NULL", "GT", "GE", "LT", "LE",
            "BETWEEN", "LIKE", "ILIKE", "CONTAINING", "STARTING_WITH", "eq", "XX", "");

    static Arbitrary<String> strings() {
        return Arbitraries.oneOf(
                Arbitraries.strings()
                        .ofMaxLength(12),
                Arbitraries.of("", " ", "%", "_", "\\", "'", "\"", "\u0000", "\ud800", "\udc00x", "\ud83d\ude00",
                        "NaN", "Infinity", "-0", "1e400", "9223372036854775808", "2026-13-45T25:61:61Z",
                        "2026-03-10T12:00:00Z", "2026-03-10T12:00:00+99:00", "ADMIN", "CUSTOMER", "OLDEST_FIRST",
                        "AAAA", "not base64!", "' OR 1=1 --", "<script>", "../../etc/passwd"),
                Arbitraries.strings()
                        .ofLength(10_000)
                        .map(s -> s));
    }

    /** A JSON number as text: the edges of every numeric type the API reads. */
    static Arbitrary<String> numbers() {
        return Arbitraries.oneOf(
                Arbitraries.integers()
                        .between(-5, 5)
                        .map(String::valueOf),
                Arbitraries.of("0", "-0", "1.5", "-1", "2147483647", "2147483648", "-2147483649",
                        "9223372036854775807", "9223372036854775808", "-9223372036854775809", "1e308", "1e309",
                        "-1e309", "4.9e-324", "1e-400", "123456789012345678901234567890", "0.000001", "1E2", "1e+2"));
    }

    static Arbitrary<String> values(int depth) {
        var scalars = Arbitraries.oneOf(
                Arbitraries.just("null"),
                Arbitraries.of("true", "false"),
                numbers(),
                strings().map(HostileJson::quote));
        if (depth <= 0) {
            return scalars;
        }
        return Arbitraries.frequencyOf(
                weighted(5, scalars),
                weighted(2, objects(depth - 1)),
                weighted(1, values(depth - 1).list()
                        .ofMaxSize(4)
                        .map(items -> "[" + String.join(",", items) + "]")),
                weighted(2, criterion(depth - 1)));
    }

    static Arbitrary<String> objects(int depth) {
        var entry = net.jqwik.api.Combinators.combine(Arbitraries.of(NAMES), Arbitraries.lazy(() -> values(depth)))
                .as((k, v) -> quote(k) + ":" + v);
        return entry.list()
                .ofMaxSize(6)
                .map(items -> "{" + String.join(",", items) + "}");
    }

    /** A criterion as the codecs read it, with its operator and values out of place. */
    static Arbitrary<String> criterion(int depth) {
        var predicate = net.jqwik.api.Combinators.combine(
                Arbitraries.of(OPERATORS)
                        .map(HostileJson::quote)
                        .injectNull(0.1),
                Arbitraries.lazy(() -> values(Math.max(0, depth - 1)))
                        .list()
                        .ofMaxSize(3)
                        .injectNull(0.3))
                .as((o, v) -> "{" + (o == null ? "" : "\"o\":" + o) + (v == null ? ""
                        : (o == null ? "" : ",") + "\"v\":[" + String.join(",", v) + "]") + "}");
        return net.jqwik.api.Combinators.combine(predicate.list()
                .ofMaxSize(3), Arbitraries.of("", ",\"or\":true", ",\"or\":\"yes\""))
                .as((p, or) -> "{\"p\":[" + String.join(",", p) + "]" + or + "}");
    }

    /** Text that is not one JSON value. */
    static Arbitrary<String> notJson() {
        return Arbitraries.oneOf(
                Arbitraries.of("", " ", "{", "}", "[", "{\"id\":", "{\"id\":1,}", "{'id':1}", "{\"id\":01}",
                        "{\"id\":1}{\"id\":2}", "nul", "tru", "\"\\u12\"", "\"\\ud800\"", "\"\\x41\"", "{\"a\":\"\n\"}",
                        "\u0000", "\ufeff{}", "[1,2", "{\"id\" 1}"),
                Arbitraries.integers()
                        .between(1, 20)
                        .map(n -> "{\"p\":".repeat(n)),
                Arbitraries.integers()
                        .between(100, 50_000)
                        .map(depth -> "[".repeat(depth) + "]".repeat(depth)),
                Arbitraries.integers()
                        .between(100, 50_000)
                        .map(depth -> "{\"projection\":".repeat(depth) + "{}" + "}".repeat(depth)));
    }

    static Arbitrary<String> bodies() {
        return Arbitraries.frequencyOf(
                weighted(6, objects(3)),
                weighted(2, notJson()),
                weighted(1, values(2)));
    }

    static String quote(String s) {
        var b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20 || Character.isSurrogate(c)) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
