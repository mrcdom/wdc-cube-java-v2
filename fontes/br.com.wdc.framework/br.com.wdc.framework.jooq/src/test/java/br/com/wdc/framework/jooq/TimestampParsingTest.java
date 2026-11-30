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
}
