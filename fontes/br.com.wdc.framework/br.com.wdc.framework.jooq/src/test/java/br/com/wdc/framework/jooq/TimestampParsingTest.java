package br.com.wdc.framework.jooq;

import static org.junit.Assert.assertEquals;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.Test;

/** The timestamps the database's JSON brings, with and without a zone. */
public class TimestampParsingTest {

    private static final OffsetDateTime NOON_UTC = OffsetDateTime.of(2024, 1, 15, 12, 30, 0, 0, ZoneOffset.UTC);

    @Test
    public void withoutAZone_isUtc() {
        assertEquals(NOON_UTC, JsonQueryBuilder.parseTimestamp("2024-01-15 12:30:00"));
        assertEquals(NOON_UTC, JsonQueryBuilder.parseTimestamp("2024-01-15T12:30:00"));
        assertEquals(NOON_UTC.withNano(123_456_000), JsonQueryBuilder.parseTimestamp("2024-01-15 12:30:00.123456"));
    }

    @Test
    public void withAZone_keepsIt() {
        assertEquals(NOON_UTC, JsonQueryBuilder.parseTimestamp("2024-01-15T12:30:00Z"));
        assertEquals(OffsetDateTime.of(2024, 1, 15, 14, 30, 0, 0, ZoneOffset.ofHours(2)),
                JsonQueryBuilder.parseTimestamp("2024-01-15T14:30:00+02:00"));
        assertEquals(OffsetDateTime.of(2024, 1, 15, 9, 30, 0, 0, ZoneOffset.ofHours(-3)),
                JsonQueryBuilder.parseTimestamp("2024-01-15T09:30:00-03:00"));
    }

    /**
     * What a TIMESTAMP keeps is written: microseconds, cut — not rounded into the next year — and years 1 to 9999 only:
     * a date the table could not read back is refused.
     */
    @Test
    public void aDateWritten_isCutToMicros_andWithinTheYearsATimestampHolds() {
        var last = OffsetDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_999, ZoneOffset.UTC);
        assertEquals(java.time.LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000), JsonQueryBuilder.toUtcLdt(last));
        org.junit.Assert.assertThrows(br.com.wdc.framework.domain.exception.InvalidRequestException.class,
                () -> JsonQueryBuilder.toUtcLdt(OffsetDateTime.of(10000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)));
        org.junit.Assert.assertThrows(br.com.wdc.framework.domain.exception.InvalidRequestException.class,
                () -> JsonQueryBuilder.toUtcLdt(OffsetDateTime.of(0, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)));
    }
}
