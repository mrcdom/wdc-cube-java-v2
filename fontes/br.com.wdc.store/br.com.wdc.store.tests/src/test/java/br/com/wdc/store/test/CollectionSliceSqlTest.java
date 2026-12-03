package br.com.wdc.store.test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Locale;

import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.ClassRule;
import org.junit.Test;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.persistence.impl.repository.PurchaseRepositoryImpl;
import br.com.wdc.store.scripts.sgbd.DBCreate;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * The SQL the builder makes is the best each database takes. The slice of a collection is cut in a derived table where
 * one may refer to the parent row (PostgreSQL: the rows are read once), and by an {@code IN} over the primary key where
 * it may not (H2). And each foreign key has its index, which PostgreSQL does not make on its own.
 */
public class CollectionSliceSqlTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    /** The SQL of purchases with a slice of their items, as the dialect renders it. */
    private static String slicedItemsSql(SQLDialect dialect) {
        var pv = ProjectionValues.INSTANCE;
        var before = StoreDSLContext.BEAN.getAndSet(DSL.using(dialect));
        try {
            return PurchaseRepositoryImpl.QUERY.select(new Purchase()
                    .withId(pv.i64)
                    .withItems(pv.singletonList(new PurchaseItem()
                            .withId(pv.i64), new PurchaseItemCriteria()
                                    .withOrderBy(PurchaseItemCriteria.OrderBy.MOST_EXPENSIVE_FIRST))
                            .withLimit(5)
                            .withOffset(1)), (t, q) -> q.where(t.ID.eq(1L)))
                    .getSQL()
                    .toLowerCase(Locale.ROOT)
                    .replaceAll("\\s+", " ");
        } finally {
            StoreDSLContext.BEAN.set(before);
        }
    }

    @Test
    public void onPostgres_theSliceIsCutInADerivedTable_readOnce() {
        var sql = slicedItemsSql(SQLDialect.POSTGRES);

        assertTrue(sql, sql.contains("from (select"));
        assertFalse("no second read by key: " + sql, sql.contains(" in (select"));
        assertTrue("ordered and cut in the derived table: " + sql, sql.matches(".*from \\(select .* order by .* offset .*\\) as .*"));
    }

    @Test
    public void onH2_theSliceIsAnInOverTheKey() {
        var sql = slicedItemsSql(SQLDialect.H2);

        assertTrue(sql, sql.contains(" in (select"));
        assertFalse(sql, sql.contains("from (select"));
    }

    @Test
    public void eachForeignKey_hasItsIndex_alsoInADatabaseFromBefore() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:fk-indexes;DB_CLOSE_DELAY=-1", "sa", "sa")) {
            new DBCreate()
                    .withConnection(connection)
                    .withSkipReset()
                    .run();
            try (var st = connection.createStatement()) {
                // a database from before these indexes
                st.execute("DROP INDEX IX_PURCHASE_USER");
                st.execute("DROP INDEX IX_PURCHASEITEM_PURCHASE");
            }

            new DBCreate()
                    .withConnection(connection)
                    .withSkipReset()
                    .run();

            var indexes = new HashSet<String>();
            try (var st = connection.createStatement();
                    var rs = st.executeQuery("SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES")) {
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
            }
            for (var name : new String[] { "IX_PURCHASE_USER", "IX_PURCHASEITEM_PURCHASE", "IX_PURCHASEITEM_PRODUCT",
                    "IX_USER_SESSION_USER" }) {
                assertTrue(name + " in " + indexes, indexes.contains(name));
            }
        }
    }
}
