package br.com.wdc.store.persistence.impl.repository;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;

/**
 * A product's description is HTML — lists, paragraphs, emphasis, links — that every client draws as markup. It is
 * stored only as that: whatever else comes (a script, an event handler, an image whose error runs code) is dropped
 * when it is written, so no client draws something a writer of the catalog put there to run in a buyer's browser.
 */
final class ProductDescriptions {

    private static final Safelist ALLOWED = Safelist.basic();
    private static final Document.OutputSettings AS_GIVEN = new Document.OutputSettings()
            .prettyPrint(false);

    private ProductDescriptions() {
        // NOOP
    }

    /**
     * The description with only the allowed markup; {@code null} as it is. Text that is no well-formed UTF-16 (half of
     * a surrogate pair) goes on as it came, for the data guard to refuse: cleaning it would make it look valid.
     */
    static String sanitized(String description) {
        if (description == null || !wellFormed(description)) {
            return description;
        }
        return Jsoup.clean(description, "", ALLOWED, AS_GIVEN);
    }

    private static boolean wellFormed(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return false;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }
}
