package br.com.wdc.framework.cube.util;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;

import br.com.wdc.framework.commons.lang.CoerceUtils;

/**
 * Helps to build a query string
 */
public class QueryStringBuilder {

    StringBuilder query = new StringBuilder();

    public void appendValue(final String name, final Object value) {
        if (value != null) {
            var svalue = CoerceUtils.asString(value);
            if (StringUtils.isNotBlank(svalue)) {
                if (!this.query.isEmpty()) {
                    this.query.append('&');
                }
                encode(this.query, name);
                this.query.append('=');
                encode(this.query, svalue);
            }

        }
    }

    public QueryStringBuilder append(final Map<String, Object> parameters) {
        for (var entry : parameters.entrySet()) {
            var value = entry.getValue();
            if (value == null) {
                continue;
            }

            String name = entry.getKey();

            if (value.getClass().isArray()) {
                for (int i = 0, iSize = ReflectArrayCompat.getLength(value); i < iSize; i++) {
                    this.appendValue(name, ReflectArrayCompat.get(value, i));
                }
            } else {
                this.appendValue(name, value);
            }
        }
        return this;
    }

    private static final String HEX = "0123456789ABCDEF";

    /**
     * Percent-encodes in UTF-8 all but the unreserved characters (RFC 3986): a value with {@code &}, {@code =},
     * {@code %}, {@code +} or a space reads back the same through {@link QueryStringParser}.
     */
    static void encode(StringBuilder out, String text) {
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '.'
                    || c == '_' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(HEX.charAt(c >> 4)).append(HEX.charAt(c & 0xF));
            }
        }
    }

    @Override
    public String toString() {
        return this.query.toString();
    }

}