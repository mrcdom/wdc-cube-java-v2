package br.com.wdc.store.persistence.rest;

import br.com.wdc.framework.commons.serialization.InputCoerceUtils;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.commons.serialization.JsonStreamWriter;
import br.com.wdc.framework.domain.criteria.CriterionCodec;
import br.com.wdc.framework.domain.security.policy.DataAccess;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCodec;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.persistence.rest.doc.Doc;
import br.com.wdc.store.persistence.rest.security.PurchaseItemDataPolicy;
import br.com.wdc.store.persistence.rest.security.SecurityEnforcer;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.responses.ApiResponses;

public class PurchaseItemApiController {

    public static void configure(JavalinConfig config, String prefix) {
        var ctrl = new PurchaseItemApiController();
        config.routes.post(insertPath(prefix), RepositoryApiRoutes.transactional(ctrl::insert));
        config.routes.post(updatePath(prefix), RepositoryApiRoutes.transactional(ctrl::update));
        config.routes.post(deletePath(prefix), RepositoryApiRoutes.transactional(ctrl::delete));
        config.routes.post(countPath(prefix), RepositoryApiRoutes.reading(ctrl::count));
        config.routes.post(fetchPath(prefix), RepositoryApiRoutes.reading(ctrl::fetch));
        config.routes.post(fetchPagePath(prefix), RepositoryApiRoutes.reading(ctrl::fetchPage));
        config.routes.post(fetchByIdPostPath(prefix), RepositoryApiRoutes.reading(ctrl::fetchByIdPost));
        config.routes.get(fetchByIdPath(prefix), RepositoryApiRoutes.reading(ctrl::fetchById));
    }

    public static void openApi(OpenAPI api, String prefix) {
        var ctrl = new PurchaseItemApiController();
        ctrl.insertDoc(api, prefix);
        ctrl.updateDoc(api, prefix);
        ctrl.deleteDoc(api, prefix);
        ctrl.countDoc(api, prefix);
        ctrl.fetchDoc(api, prefix);
        ctrl.fetchPageDoc(api, prefix);
        ctrl.fetchByIdDoc(api, prefix);
        ctrl.fetchByIdPostDoc(api, prefix);
    }

    private static PurchaseItemRepository repo() {
        return PurchaseItemRepository.BEAN.get();
    }

    private final PurchaseItemCodec codec = new PurchaseItemCodec();


    // :: Insert

    private static String insertPath(String prefix) {
        return prefix + "/api/repo/purchase-item/insert";
    }

    private void insertDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Insert a purchase item")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItem"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/InsertResult"))
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden()));
        api.path(insertPath(prefix), new PathItem().post(operation));
    }

    private void insert(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var item = codec.readEntity(reader);
        access.checkCreate(item);
        boolean success = repo().insert(item);
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("success").value(success);
        if (success) { // the id of the row inserted, and the row as the requester may read it; none when nothing was
            writer.name("id").value(item.id());
            var recorded = recorded(access, item);
            if (recorded != null) {
                writer.name("entity");
                codec.writeEntity(writer, recorded);
            }
        }
        writer.endObject();
        json(ctx, writer);
    }

    // :: Update

    private static String updatePath(String prefix) {
        return prefix + "/api/repo/purchase-item/update";
    }

    private void updateDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Update a purchase item")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItem"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/MutationResult"))
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden()));
        api.path(updatePath(prefix), new PathItem().post(operation));
    }

    private void update(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var data = codec.readEntityForUpdate(reader);
        // a row out of reach is answered as one that does not exist: nothing changes
        boolean reachable = access.checkUpdate(data.entity(), data.projection(),
                (row, projection) -> repo().fetchById(row.id(), projection));
        boolean success = reachable && repo().update(data.entity(), null, data.projection());
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("success").value(success);
        writer.endObject();
        json(ctx, writer);
    }

    // :: Delete

    private static String deletePath(String prefix) {
        return prefix + "/api/repo/purchase-item/delete";
    }

    private void deleteDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Delete purchase items matching criteria")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItemFetchRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/CountResult"))
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden()));
        api.path(deletePath(prefix), new PathItem().post(operation));
    }

    private void delete(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var criteria = readCriteria(reader);
        access.restrictDelete(criteria);
        int count = repo().delete(criteria);
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("count").value(count);
        writer.endObject();
        json(ctx, writer);
    }

    // :: Count

    private static String countPath(String prefix) {
        return prefix + "/api/repo/purchase-item/count";
    }

    private void countDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Count purchase items matching criteria")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItemFetchRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/CountResult"))
                        .addApiResponse("401", Doc.unauthorized()));
        api.path(countPath(prefix), new PathItem().post(operation));
    }

    private void count(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var criteria = readCriteria(reader);
        access.restrictCount(criteria);
        int count = repo().count(criteria);
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("count").value(count);
        writer.endObject();
        json(ctx, writer);
    }

    // :: Fetch

    private static String fetchPath(String prefix) {
        return prefix + "/api/repo/purchase-item/fetch";
    }

    private void fetchDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Fetch purchase items matching criteria (offset/limit)")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItemFetchRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/PurchaseItemFetchResponse"))
                        .addApiResponse("401", Doc.unauthorized()));
        api.path(fetchPath(prefix), new PathItem().post(operation));
    }

    private void fetch(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var criteria = new PurchaseItemCriteria();
        int offset = 0;
        int limit = 0;
        reader.beginObject();
        while (reader.hasNext()) {
            var name = reader.nextName();
            switch (name) {
            case "projection" -> criteria.withProjection(codec.readEntity(reader));
            case "offset" -> offset = CriterionCodec.readSliceNumber(reader, "offset");
            case "limit" -> limit = CriterionCodec.readSliceNumber(reader, "limit");
            default -> {
                if (!codec.readCriteriaField(reader, name, criteria))
                    reader.skipValue();
            }
            }
        }
        reader.endObject();
        var plan = access.prepareRead(criteria);
        var rows = repo().fetch(criteria, offset, limit);
        var items = plan.apply(rows);
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("items").beginArray();
        for (var item : items) {
            codec.writeEntity(writer, item);
        }
        writer.endArray();
        writer.endObject();
        json(ctx, writer);
    }

    // :: Fetch Page

    private static String fetchPagePath(String prefix) {
        return prefix + "/api/repo/purchase-item/fetch-page";
    }

    private void fetchPageDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Fetch purchase items matching criteria (page/pageSize)")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/PurchaseItemPageRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/PurchaseItemPageResponse"))
                        .addApiResponse("401", Doc.unauthorized()));
        api.path(fetchPagePath(prefix), new PathItem().post(operation));
    }

    private void fetchPage(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        var criteria = new PurchaseItemCriteria();
        int pageIx = 0;
        int pageSz = 0;
        reader.beginObject();
        while (reader.hasNext()) {
            var name = reader.nextName();
            switch (name) {
            case "projection" -> criteria.withProjection(codec.readEntity(reader));
            case "page" -> pageIx = CriterionCodec.readSliceNumber(reader, "page");
            case "pageSize" -> pageSz = CriterionCodec.readSliceNumber(reader, "pageSize");
            default -> {
                if (!codec.readCriteriaField(reader, name, criteria))
                    reader.skipValue();
            }
            }
        }
        reader.endObject();
        var plan = access.prepareRead(criteria);
        var page = repo().fetchPage(criteria, pageIx, pageSz);
        var writer = new JsonStreamWriter();
        writer.beginObject();
        writer.name("items").beginArray();
        for (var item : plan.apply(page.items())) {
            codec.writeEntity(writer, item);
        }
        writer.endArray();
        writer.name("totalItems").value(page.totalItems());
        writer.endObject();
        json(ctx, writer);
    }

    // :: Fetch by ID

    private static String fetchByIdPath(String prefix) {
        return prefix + "/api/repo/purchase-item/{id}";
    }

    private void fetchByIdDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Fetch a purchase item by ID (GET)")
                .security(Doc.BEARER)
                .addParametersItem(Doc.pathId())
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/PurchaseItem"))
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("404", Doc.notFound()));
        api.path(fetchByIdPath(prefix), new PathItem().get(operation));
    }

    private void fetchById(Context ctx) {
        var access = access();
        Long id = RepositoryApiRoutes.pathId(ctx);
        var result = fetchOne(access, id, null);
        if (result == null) {
            ctx.status(404).contentType("application/json").result("{\"error\":\"Not found\"}");
            return;
        }
        var writer = new JsonStreamWriter();
        codec.writeEntity(writer, result);
        json(ctx, writer);
    }

    // :: Fetch by ID (POST)

    private static String fetchByIdPostPath(String prefix) {
        return prefix + "/api/repo/purchase-item/fetch-by-id";
    }

    private void fetchByIdPostDoc(OpenAPI api, String prefix) {
        var operation = new Operation()
                .addTagsItem("purchase-item").summary("Fetch a purchase item by ID (POST, supports projection)")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/FetchByIdRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/PurchaseItem"))
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("404", Doc.notFound()));
        api.path(fetchByIdPostPath(prefix), new PathItem().post(operation));
    }

    private void fetchByIdPost(Context ctx) {
        var access = access();
        var reader = new JsonStreamReader(ctx.body());
        Long id = null;
        PurchaseItem projection = null;
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
            case "id" -> id = InputCoerceUtils.asLong(reader);
            case "projection" -> projection = codec.readEntity(reader);
            default -> reader.skipValue();
            }
        }
        reader.endObject();
        var result = fetchOne(access, id, projection);
        if (result == null) {
            ctx.status(404).contentType("application/json").result("{\"error\":\"Not found\"}");
            return;
        }
        var writer = new JsonStreamWriter();
        codec.writeEntity(writer, result);
        json(ctx, writer);
    }

    // :: Security helpers

    /** What the requester may do with this entity, by {@link PurchaseItemDataPolicy}; without security, everything. */
    private static DataAccess<PurchaseItem, PurchaseItemCriteria> access() {
        return SecurityEnforcer.accessTo(PurchaseItemDataPolicy.POLICY);
    }

    /**
     * The row just inserted, read back as a fetch by id would read it, in the insert's transaction: what the server
     * decided included. {@code null} when it is out of the requester's reach.
     */
    private static PurchaseItem recorded(DataAccess<PurchaseItem, PurchaseItemCriteria> access, PurchaseItem inserted) {
        var criteria = new PurchaseItemCriteria()
                .withPurchaseItemId(inserted.id());
        var plan = access.prepareReadBack(criteria, inserted);
        var found = repo().fetch(criteria, 0, 1);
        return found.isEmpty() ? null : plan.apply(found.get(0));
    }

    /** The row by id, through the same rules as a fetch; {@code null} when absent or out of reach. */
    private static PurchaseItem fetchOne(DataAccess<PurchaseItem, PurchaseItemCriteria> access, Long id, PurchaseItem projection) {
        if (id == null) {
            return null;
        }
        var criteria = new PurchaseItemCriteria()
                .withPurchaseItemId(id)
                .withProjection(projection);
        var plan = access.prepareRead(criteria);
        var found = repo().fetch(criteria, 0, 1);
        return found.isEmpty() ? null : plan.apply(found.get(0));
    }


    // :: Helpers

    private PurchaseItemCriteria readCriteria(JsonStreamReader reader) {
        var criteria = new PurchaseItemCriteria();
        reader.beginObject();
        while (reader.hasNext()) {
            var name = reader.nextName();
            if (!codec.readCriteriaField(reader, name, criteria)) {
                reader.skipValue();
            }
        }
        reader.endObject();
        return criteria;
    }

    private static void json(Context ctx, JsonStreamWriter writer) {
        ctx.contentType("application/json");
        ctx.result(writer.result());
    }

}
