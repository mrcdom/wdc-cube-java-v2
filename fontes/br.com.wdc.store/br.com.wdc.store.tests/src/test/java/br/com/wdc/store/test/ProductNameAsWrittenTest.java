package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Locale;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.scripts.sgbd.DBCreate;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A product's name is compared as written, on H2 as on PostgreSQL: equality and patterns see the case; a search that
 * ignores it says so. An H2 database from before, whose name ignored case, comes up comparing it as written.
 */
public class ProductNameAsWrittenTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static int count(ProductCriteria criteria) {
        return ProductRepository.BEAN.get()
                .count(criteria);
    }

    @Test
    public void equalityAndPatterns_seeTheCase_andASearchThatIgnoresItSaysSo() {
        assertEquals(1, count(new ProductCriteria().name()
                .eq("Wilson Ball")));
        assertEquals(0, count(new ProductCriteria().name()
                .eq("wilson ball")));
        assertEquals(0, count(new ProductCriteria().name()
                .like("WIL%")));
        assertEquals(1, count(new ProductCriteria().name()
                .ilike("WIL%")));
        assertEquals(1, count(new ProductCriteria().name()
                .containing("wilson")));
    }

    @Test
    public void anH2DatabaseFromBefore_comparesTheNameAsWritten() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:product-name;DB_CLOSE_DELAY=-1", "sa", "sa")) {
            try (var st = connection.createStatement()) {
                st.execute("""
                        CREATE TABLE EN_PRODUCT (
                            ID BIGINT NOT NULL,
                            NAME VARCHAR_IGNORECASE(1000000) NOT NULL,
                            PRICE NUMERIC(20,2) NOT NULL,
                            DESCRIPTION VARCHAR(1000000) NOT NULL,
                            IMAGE VARBINARY(1000000),
                            CONSTRAINT PK_PRODUCT PRIMARY KEY (ID)
                        )""");
                st.execute("CREATE SEQUENCE SQ_PRODUCT START WITH 1 INCREMENT BY 1");
            }

            new DBCreate()
                    .withConnection(connection)
                    .withSkipReset()
                    .run();

            try (var rs = connection.getMetaData()
                    .getColumns(null, null, "EN_PRODUCT", "NAME")) {
                rs.next();
                assertEquals("CHARACTER VARYING", rs.getString("TYPE_NAME")
                        .toUpperCase(Locale.ROOT));
            }
        }
    }
}
