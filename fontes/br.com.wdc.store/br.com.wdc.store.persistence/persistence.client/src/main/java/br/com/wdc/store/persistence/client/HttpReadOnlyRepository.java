package br.com.wdc.store.persistence.client;

import java.util.List;
import java.util.function.Consumer;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.commons.serialization.InputCoerceUtils;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.commons.serialization.JsonStreamWriter;
import br.com.wdc.framework.domain.codec.ModelCodec;
import br.com.wdc.framework.domain.exception.BusinessException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.pagination.Page;
import br.com.wdc.framework.domain.repository.ReadOnlyRepository;
import br.com.wdc.framework.domain.repository.RowCap;

/**
 * Generic HTTP implementation of the reads of a repository ({@code count}, {@code fetch}, {@code fetch-page}), which
 * delegates serialization to the {@link ModelCodec}. {@link HttpRepository} adds the writes.
 * <p>
 * Uses {@link JsonStreamWriter}/{@link JsonStreamReader} for streaming serialization
 * with no Gson dependency, compatible with the JVM and TeaVM.
 *
 * @param <E> entity type
 * @param <C> search criteria type
 * @param <K> primary key type
 */
public abstract class HttpReadOnlyRepository<E, C, K> implements ReadOnlyRepository<E, C, K> {

    private final HttpTransport transport;
    private final ModelCodec<E, C> codec;
    private final String basePath;

    protected HttpReadOnlyRepository(HttpTransport transport, ModelCodec<E, C> codec, String basePath) {
        this.transport = transport;
        this.codec = codec;
        this.basePath = basePath;
    }

    protected HttpTransport transport() {
        return transport;
    }

    protected ModelCodec<E, C> codec() {
        return codec;
    }

    protected String basePath() {
        return basePath;
    }

    @Override
    public int count(C criteria) {
        var body = encoded(writer -> {
            writer.beginObject();
            codec.writeCriteriaFields(writer, criteria);
            writer.endObject();
        });

        var responseJson = transport.postJson(basePath + "/count", body);
        return readCount(responseJson);
    }

    @Override
    public List<E> fetch(C criteria, int offset, int limit) {
        RowCap.checkSlice(offset, limit);
        var body = encoded(writer -> {
            writer.beginObject();
            codec.writeCriteriaFields(writer, criteria);
            writeProjection(writer, codec.getProjection(criteria));
            if (offset > 0) writer.name("offset").value(offset);
            if (limit > 0) writer.name("limit").value(limit);
            writer.endObject();
        });

        var responseJson = transport.postJson(basePath + "/fetch", body);

        var reader = new JsonStreamReader(responseJson);
        reader.beginObject();
        List<E> items = null;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "items" -> items = codec.readEntityList(reader);
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return answered(items, "items");
    }

    @Override
    public Page<E> fetchPage(C criteria, int page, int pageSize) {
        RowCap.checkPage(page, pageSize);
        var body = encoded(writer -> {
            writer.beginObject();
            codec.writeCriteriaFields(writer, criteria);
            writeProjection(writer, codec.getProjection(criteria));
            if (page > 0) writer.name("page").value(page);
            writer.name("pageSize").value(pageSize);
            writer.endObject();
        });

        var responseJson = transport.postJson(basePath + "/fetch-page", body);

        var reader = new JsonStreamReader(responseJson);
        reader.beginObject();
        List<E> items = null;
        Integer totalItems = null;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "items" -> items = codec.readEntityList(reader);
                case "totalItems" -> totalItems = InputCoerceUtils.asInteger(reader);
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return Page.of(answered(items, "items"), page, pageSize, answered(totalItems, "totalItems"));
    }


    // ── Helpers ──

    /**
     * The JSON body a write produces. A value JSON cannot hold (NaN, an infinity) is refused here, as the local
     * repository refuses it: the request is wrong, and nothing is sent.
     */
    protected static String encoded(Consumer<JsonStreamWriter> write) {
        var writer = new JsonStreamWriter();
        try {
            write.accept(writer);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException(e.getMessage());
        }
        return writer.result();
    }

    protected void writeProjection(JsonStreamWriter writer, E projection) {
        if (projection != null) {
            writer.name("projection");
            codec.writeEntity(writer, projection);
        }
    }

    protected int readCount(String responseJson) {
        var reader = new JsonStreamReader(responseJson);
        reader.beginObject();
        Integer count = null;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "count" -> count = InputCoerceUtils.asInteger(reader);
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return answered(count, "count");
    }

    /**
     * What the answer must bring under {@code name}. An answer without it is not this API's — a proxy's page, another
     * service at the address — and is not read as "nothing found", or "nothing changed": it fails.
     */
    protected static <V> V answered(V value, String name) {
        if (value == null) {
            throw new BusinessException("The server's answer has no '" + name + "': it is not this API's answer");
        }
        return value;
    }
}
