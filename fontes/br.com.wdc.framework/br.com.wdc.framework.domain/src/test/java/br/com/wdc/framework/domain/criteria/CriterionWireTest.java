package br.com.wdc.framework.domain.criteria;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.domain.exception.InvalidRequestException;

/** A criterion as it arrives from the wire: what does not hold together is refused, never dropped. */
public class CriterionWireTest {

    private static ComparableCriterion<Object, Long> id() {
        return new ComparableCriterion<>(null, "id");
    }

    private static TextCriterion<Object> name() {
        return new TextCriterion<>(null, "name");
    }

    private static <T> void read(String json, Criterion<?, T> criterion, CriterionCodec.ValueReader<T> reader) {
        CriterionCodec.read(new JsonStreamReader(json), criterion, reader);
    }

    // :: restore

    @Test
    public void restore_refusesAnOperatorWithTheWrongNumberOfValues() {
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.EQ, List.of()));
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.EQ, null));
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.EQ, List.of(1L, 2L)));
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.BETWEEN, List.of(1L)));
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.IS_NULL, List.of(1L)));
    }

    @Test
    public void restore_refusesNullWhereNullNeverCompares() {
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.GT, Arrays.asList((Long) null)));
        assertThrows(InvalidRequestException.class, () -> id().restore(Operator.BETWEEN, Arrays.asList(1L, null)));
        assertThrows(InvalidRequestException.class, () -> name().restore(Operator.ILIKE, Arrays.asList((String) null)));
    }

    @Test
    public void restore_keepsEqualityWithNull_whichIsIsNull() {
        var criterion = id();
        criterion.restore(Operator.EQ, Arrays.asList((Long) null));
        criterion.restore(Operator.NE, Arrays.asList((Long) null));
        criterion.restore(Operator.IN, List.of());

        assertEquals(3, criterion.predicates().size());
    }

    @Test
    public void restore_refusesAPatternSearchOnAFieldThatIsNotText() {
        var e = assertThrows(InvalidRequestException.class, () -> id().restore(Operator.LIKE, List.of(1L)));
        assertTrue(e.getMessage(), e.getMessage().contains("'id'"));

        var text = name();
        text.restore(Operator.LIKE, List.of("a%"));
        assertTrue(text.isSet());
    }

    // :: read

    @Test
    public void read_refusesAValueThatDoesNotRead() {
        assertThrows(InvalidRequestException.class,
                () -> read("{\"p\":[{\"o\":\"NE\",\"v\":[\"\"]}]}", id(), CriterionCodec.LONG_IN));
        assertThrows(InvalidRequestException.class, () -> read("\"\"", id(), CriterionCodec.LONG_IN));
        assertThrows(InvalidRequestException.class,
                () -> read("{\"p\":[{\"o\":\"EQ\",\"v\":[\"one\"]}]}", id(), CriterionCodec.LONG_IN));
        assertThrows(InvalidRequestException.class,
                () -> read("{\"p\":[{\"o\":\"GE\",\"v\":[\"yesterday\"]}]}",
                        new ComparableCriterion<Object, java.time.OffsetDateTime>(null, "when"), CriterionCodec.ODT_IN));
    }

    @Test
    public void read_takesTheJsonNullAsANullOperand() {
        var criterion = id();
        read("{\"p\":[{\"o\":\"EQ\",\"v\":[null]}]}", criterion, CriterionCodec.LONG_IN);

        assertEquals(1, criterion.predicates().size());
        assertEquals(null, criterion.predicates().get(0).value());
    }

    @Test
    public void read_aBareNull_addsNoRequest() {
        var criterion = id();
        read("null", criterion, CriterionCodec.LONG_IN);

        assertFalse(criterion.isSet());
    }

    @Test
    public void read_refusesARequestThatDoesNotHoldTogether() {
        assertThrows(InvalidRequestException.class,
                () -> read("{\"p\":[{\"o\":\"EQ\"}]}", id(), CriterionCodec.LONG_IN));
        assertThrows(InvalidRequestException.class,
                () -> read("{\"p\":[{\"o\":\"LIKE\",\"v\":[1]}]}", id(), CriterionCodec.LONG_IN));
    }

    // :: slice numbers

    private static int slice(String json) {
        return CriterionCodec.readSliceNumber(new JsonStreamReader(json), "limit");
    }

    @Test
    public void readSliceNumber_takesANonNegativeJsonInteger() {
        assertEquals(0, slice("0"));
        assertEquals(25, slice("25"));
    }

    @Test
    public void readSliceNumber_refusesWhatIsNotOne() {
        for (var json : List.of("null", "\"10\"", "true", "2.5", "-1", "{}")) {
            assertThrows(json, InvalidRequestException.class, () -> slice(json));
        }
    }

    // :: literal text searches

    @Test
    public void containingAndStartingWith_takeTheTextLiterally() {
        var contains = name();
        contains.containing("50%_off\\");
        assertEquals("%50\\%\\_off\\\\%", contains.predicates().get(0).value());

        var starts = name();
        starts.startingWith("a_b");
        assertEquals("a\\_b%", starts.predicates().get(0).value());

        var pattern = name();
        pattern.like("a_b%");
        assertEquals("like keeps its wildcards", "a_b%", pattern.predicates().get(0).value());
    }
}
