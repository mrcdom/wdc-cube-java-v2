package br.com.wdc.framework.commons.serialization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/** The JSON reader on its own: what it reads, and what it refuses as no JSON. */
public class JsonStreamReaderTest {

	private static String stringOf(String json) {
		return new JsonStreamReader(json).nextString();
	}

	private static void refused(String json) {
		assertThrows(json, JsonSyntaxException.class, () -> {
			var reader = new JsonStreamReader(json);
			readAll(reader);
		});
	}

	/** Reads one whole value, whatever it is. */
	private static void readAll(JsonStreamReader reader) {
		switch (reader.peek()) {
			case BEGIN_OBJECT -> {
				reader.beginObject();
				while (reader.hasNext()) {
					reader.nextName();
					readAll(reader);
				}
				reader.endObject();
			}
			case BEGIN_ARRAY -> {
				reader.beginArray();
				while (reader.hasNext()) {
					readAll(reader);
				}
				reader.endArray();
			}
			default -> reader.skipValue();
		}
	}

	// :: The end of the document

	@Test
	public void somethingAfterTheDocument_isRefused() {
		refused("{\"a\":1} x");
		refused("{\"a\":1}{\"a\":2}");
		refused("[1][2]");
		refused("{\"a\":1},");
	}

	@Test
	public void whitespaceAfterTheDocument_isFine() {
		var reader = new JsonStreamReader("{\"a\":1} \n\t ");
		reader.beginObject();
		assertEquals("a", reader.nextName());
		assertEquals(1, reader.nextInt());
		reader.endObject();
		assertEquals(SerializationToken.END_DOCUMENT, reader.peek());
	}

	// :: Text

	@Test
	public void escapes_readAsTheTextTheyStandFor() {
		assertEquals("a\"b\\c\nd\te/f", stringOf("\"a\\\"b\\\\c\\nd\\te\\/f\""));
		assertEquals("Café", stringOf("\"Caf\\u00e9\""));
		assertEquals("Café", stringOf("\"Café\""));
		assertEquals("", stringOf("\"\""));
	}

	/** A unicode escape is four hex digits and nothing else; a raw control character is not text. Both are syntax errors. */
	@Test
	public void aMalformedUnicodeEscape_orARawControlCharacter_isRefused() {
		refused("\"\\u+041\"");
		refused("\"\\u-041\"");
		refused("\"\\uZZZZ\"");
		refused("\"\\u00g1\"");
		refused("\"a\u0001b\"");
		refused("\"a\\n\u0000\"");
		assertEquals("A", stringOf("\"\\u0041\""));
		assertEquals("\u00ff", stringOf("\"\\u00Ff\""));
	}

	@Test
	public void aSurrogatePair_isOneCharacter_andHalfOfOneIsRefused() {
		assertEquals("😀", stringOf("\"\\ud83d\\ude00\""));
		assertEquals("😀", stringOf("\"😀\""));
		refused("\"\\ud83d\"");
		refused("\"\\ude00\"");
		refused("\"\\ud83dx\"");
	}

	// :: Values

	@Test
	public void booleansAndNull_readAsTheyAre() {
		assertFalse(new JsonStreamReader("false").nextBoolean());
		assertTrue(new JsonStreamReader("true").nextBoolean());
		var reader = new JsonStreamReader("[null,false]");
		reader.beginArray();
		assertEquals(SerializationToken.NULL, reader.peek());
		reader.nextNull();
		assertFalse(reader.nextBoolean());
		reader.endArray();
	}

	@Test
	public void numbers_readWithTheirSignAndFraction() {
		var reader = new JsonStreamReader("[-12, 0, 3.25, -0.5e2, 9007199254740993]");
		reader.beginArray();
		assertEquals(-12L, reader.nextLong());
		assertEquals(0, reader.nextInt());
		assertEquals(3.25, reader.nextDouble(), 0);
		assertEquals(-50.0, reader.nextDouble(), 0);
		assertEquals(9007199254740993L, reader.nextLong());
		reader.endArray();
	}

	@Test
	public void badLiteralsAndNumbers_areRefused() {
		for (var json : List.of("trux", "nul1", "fals0", "tru", "012", "-", "1.", "+1", ".5", "1e", "NaN",
				"Infinity")) {
			refused(json);
		}
	}

	// :: Structure

	@Test
	public void unknownFields_ofAnyShape_areSkipped() {
		var reader = new JsonStreamReader("{\"extra\":{\"a\":[1,{\"b\":2},\"x\"]},\"x\":3,\"name\":\"Ball\"}");
		reader.beginObject();
		String name = null;
		while (reader.hasNext()) {
			if ("name".equals(reader.nextName())) {
				name = reader.nextString();
			} else {
				reader.skipValue();
			}
		}
		reader.endObject();
		assertEquals("Ball", name);
	}

	@Test
	public void spacedOutJson_readsTheSame() {
		var reader = new JsonStreamReader(" { \"a\" : [ 1 , 2 ] ,\n \"b\" : { } , \"c\" : [ ] } ");
		reader.beginObject();
		assertEquals("a", reader.nextName());
		reader.beginArray();
		var numbers = new ArrayList<Integer>();
		while (reader.hasNext()) {
			numbers.add(reader.nextInt());
		}
		reader.endArray();
		assertEquals(List.of(1, 2), numbers);
		assertEquals("b", reader.nextName());
		reader.beginObject();
		assertFalse(reader.hasNext());
		reader.endObject();
		assertEquals("c", reader.nextName());
		reader.beginArray();
		assertFalse(reader.hasNext());
		reader.endArray();
		reader.endObject();
	}

	@Test
	public void deepNesting_readsBack() {
		var json = "[".repeat(40) + "1" + "]".repeat(40);
		var reader = new JsonStreamReader(json);
		readAll(reader);
		assertEquals(SerializationToken.END_DOCUMENT, reader.peek());
	}

	@Test
	public void truncatedInput_isASyntaxError() {
		for (var json : List.of("[", "[1", "[1,", "{", "{\"a\"", "{\"a\":", "{\"a\":1", "{\"a\":1,", "\"abc",
				"\"a\\", "\"\\u12", "{\"a\" 1}", "[1 2]", "{1:2}")) {
			refused(json);
		}
	}
}
