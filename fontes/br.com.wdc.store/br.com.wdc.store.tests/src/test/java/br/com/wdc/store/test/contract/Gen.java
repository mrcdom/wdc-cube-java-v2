package br.com.wdc.store.test.contract;

import java.util.List;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Tuple;
import net.jqwik.api.Tuple.Tuple2;

/** Generators and labels every entity's contract properties share. */
final class Gen {

    private Gen() {
    }

    static <T> Tuple2<Integer, Arbitrary<? extends T>> weighted(int weight, Arbitrary<? extends T> arbitrary) {
        return Tuple.of(weight, arbitrary);
    }

    /** A reference to a row: a known one by position, or one that does not exist. */
    record Ref(int index) {
        Long resolve(List<Long> ids) {
            if (index < 0) {
                return switch (-index) {
                    case 1 -> Long.MAX_VALUE;
                    case 2 -> 0L;
                    case 3 -> -1L;
                    default -> null;
                };
            }
            return ids.isEmpty() ? Long.MAX_VALUE : ids.get(index % ids.size());
        }

        @Override
        public String toString() {
            return index < 0 ? "missing" + (-index) : "#" + index;
        }
    }

    static Arbitrary<Ref> refs() {
        return Arbitraries.frequencyOf(
                weighted(8, Arbitraries.integers()
                        .between(0, 20)
                        .map(Ref::new)),
                weighted(2, Arbitraries.integers()
                        .between(-4, -1)
                        .map(Ref::new)));
    }

    /**
     * An id by the order it appeared in (a sequence may skip numbers, as a failed insert spends one on one side and not
     * on the other); one that never appeared shows as it is.
     */
    static String label(Long id, List<Long> ids) {
        int i = id == null ? -1 : ids.indexOf(id);
        return i >= 0 ? "#" + i : String.valueOf(id);
    }

    static Arbitrary<String> texts() {
        var plain = Arbitraries.strings()
                .withCharRange('a', 'z')
                .withCharRange('A', 'Z')
                .withChars(" %_\\'\"")
                .ofMaxLength(12);
        var unicode = Arbitraries.strings()
                .withCharRange('À', 'ÿ')
                .withChars("中文çã")
                .ofMaxLength(8);
        var emoji = Arbitraries.of("😀", "café ☕", "a🍕b");
        var control = Arbitraries.of("\n", "\t", "line1\r\nline2", "\u0000", "a\u0000b");
        var lone = Arbitraries.of("\ud800", "x\udc00");
        return Arbitraries.frequencyOf(
                weighted(6, plain),
                weighted(2, unicode),
                weighted(1, emoji),
                weighted(1, control),
                weighted(1, lone),
                weighted(1, Arbitraries.just(null)));
    }

    static Arbitrary<Double> prices() {
        var cents = Arbitraries.longs()
                .between(0, 10_000_000)
                .map(c -> c / 100.0);
        var odd = Arbitraries.of(0.0, -0.0, -1.0, 0.005, 0.015, 1.005, 2.675, 1e-9, 123456789012345.67,
                99999999999999999.99, 1e20, Double.MAX_VALUE, Double.MIN_VALUE, Double.NaN, Double.POSITIVE_INFINITY);
        return Arbitraries.frequencyOf(
                weighted(6, cents),
                weighted(3, odd),
                weighted(1, Arbitraries.just(null)));
    }

    static Arbitrary<Integer> offsets() {
        return Arbitraries.frequencyOf(
                weighted(8, Arbitraries.integers()
                        .between(0, 5)),
                weighted(1, Arbitraries.of(-1, Integer.MAX_VALUE)));
    }

    static Arbitrary<Integer> limits() {
        return Arbitraries.frequencyOf(
                weighted(8, Arbitraries.integers()
                        .between(0, 5)),
                weighted(1, Arbitraries.of(-1, 1000, 1001, Integer.MAX_VALUE)));
    }

    static <E extends Enum<E>> Arbitrary<E> orderOrNone(Class<E> type) {
        return Arbitraries.frequencyOf(
                weighted(4, Arbitraries.of(type)),
                weighted(1, Arbitraries.just(null)));
    }
}
