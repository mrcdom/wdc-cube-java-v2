package br.com.wdc.framework.commons.serialization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

/** The JSON writer on its own: what it writes reads back the same, and what no JSON can hold it refuses. */
public class JsonStreamWriterTest {

	@Test
	public void text_withEscapesAndEmoji_readsBackTheSame() {
		var text = "Ball ⚽😀 \"quoted\" back\\slash\nline\ttab\u0001";
		var writer = new JsonStreamWriter();
		writer.beginObject();
		writer.name("name").value(text);
		writer.endObject();
		var reader = new JsonStreamReader(writer.result());
		reader.beginObject();
		assertEquals("name", reader.nextName());
		assertEquals(text, reader.nextString());
		reader.endObject();
	}

	@Test
	public void halfOfASurrogatePair_isRefused() {
		assertThrows(IllegalArgumentException.class, () -> new JsonStreamWriter().value("a\ud83d"));
		assertThrows(IllegalArgumentException.class, () -> new JsonStreamWriter().value("\ude00b"));
	}

	@Test
	public void numbersNoJsonCanHold_areRefused() {
		assertThrows(IllegalArgumentException.class, () -> new JsonStreamWriter().value(Double.NaN));
		assertThrows(IllegalArgumentException.class, () -> new JsonStreamWriter().value(Double.NEGATIVE_INFINITY));
		assertThrows(IllegalArgumentException.class,
				() -> new JsonStreamWriter().value((Number) Double.POSITIVE_INFINITY));
		assertThrows(IllegalArgumentException.class, () -> new JsonStreamWriter().value((Number) Float.NaN));
	}

	@Test
	public void deepNesting_writesAndReadsBack() {
		var writer = new JsonStreamWriter();
		for (int i = 0; i < 40; i++) {
			writer.beginArray();
		}
		writer.value(1L);
		for (int i = 0; i < 40; i++) {
			writer.endArray();
		}
		assertEquals("[".repeat(40) + "1" + "]".repeat(40), writer.result());
	}
}
