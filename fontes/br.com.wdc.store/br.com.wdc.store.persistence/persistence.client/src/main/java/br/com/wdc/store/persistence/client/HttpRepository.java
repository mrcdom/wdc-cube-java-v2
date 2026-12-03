package br.com.wdc.store.persistence.client;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.commons.serialization.InputCoerceUtils;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.commons.serialization.SerializationToken;
import br.com.wdc.framework.domain.codec.ModelCodec;
import br.com.wdc.framework.domain.repository.Repository;

/**
 * Generic HTTP implementation of a repository that reads and writes: the reads of {@link HttpReadOnlyRepository},
 * plus {@code insert}, {@code update} and {@code delete}.
 *
 * @param <E> entity type
 * @param <C> search criteria type
 * @param <K> primary key type
 */
public abstract class HttpRepository<E, C, K> extends HttpReadOnlyRepository<E, C, K> implements Repository<E, C, K> {

    protected HttpRepository(HttpTransport transport, ModelCodec<E, C> codec, String basePath) {
        super(transport, codec, basePath);
    }

    @Override
    public boolean insert(E entity) {
        var body = encoded(writer -> codec().writeEntity(writer, entity));
        var responseJson = transport().postJson(basePath() + "/insert", body);

        var reader = new JsonStreamReader(responseJson);
        reader.beginObject();
        Boolean answered = null;
        long id = -1;
        E recorded = null;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "success" -> answered = InputCoerceUtils.asBoolean(reader);
                case "id" -> {
                    var v = InputCoerceUtils.asLong(reader);
                    if (v != null) id = v;
                }
                case "entity" -> {
                    if (reader.peek() == SerializationToken.NULL) {
                        reader.skipValue();
                    } else {
                        recorded = codec().readEntity(reader);
                    }
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        boolean success = answered(answered, "success");

        if (success && id >= 0) {
            codec().setGeneratedId(entity, id);
        }
        if (success && recorded != null) {
            adoptRecorded(entity, recorded);
        }
        return success;
    }

    /**
     * Puts on the entity just inserted what the server decided when recording it ({@code recorded}, as the requester may
     * read it): as an insert in process leaves it. Nothing by default: the id is already set.
     */
    protected void adoptRecorded(E entity, E recorded) {
        // nothing the server decides but the id
    }

    @Override
    public boolean update(E newEntity, E oldEntity, E projection) {
        // without a projection: the fields that differ from the old state or, without it, the fields with a value
        var effectiveProjection = projection != null ? projection : codec().computeProjection(newEntity, oldEntity);

        var body = encoded(writer -> codec().writeEntityProjected(writer, newEntity, effectiveProjection));

        var responseJson = transport().postJson(basePath() + "/update", body);
        return readSuccess(responseJson);
    }

    @Override
    public int delete(C criteria) {
        var body = encoded(writer -> {
            writer.beginObject();
            codec().writeCriteriaFields(writer, criteria);
            writer.endObject();
        });

        var responseJson = transport().postJson(basePath() + "/delete", body);
        return readCount(responseJson);
    }

    // ── Helpers ──

    private boolean readSuccess(String responseJson) {
        var reader = new JsonStreamReader(responseJson);
        reader.beginObject();
        Boolean success = null;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "success" -> success = InputCoerceUtils.asBoolean(reader);
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return answered(success, "success");
    }
}
