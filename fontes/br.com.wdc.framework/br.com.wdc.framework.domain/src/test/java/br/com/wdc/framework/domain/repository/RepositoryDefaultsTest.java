package br.com.wdc.framework.domain.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/** What every repository gets from its interfaces: paging, and the fields an update writes. */
public class RepositoryDefaultsTest {

    /** A repository of 10 rows that records the offsets it is asked for. */
    private static final class TenRows implements ReadOnlyRepository<String, Object, Long> {

        final List<Integer> offsets = new ArrayList<>();

        @Override
        public int count(Object criteria) {
            return 10;
        }

        @Override
        public List<String> fetch(Object criteria, int offset, int limit) {
            offsets.add(offset);
            return offset < 10 ? List.of("row") : List.of();
        }

        @Override
        public String fetchById(Long id, String projection) {
            return null;
        }

        @Override
        public String newProjection() {
            return "";
        }
    }

    /** A page whose first row lies past what an offset can say is empty, with the real total — not another page. */
    @Test
    public void aPageBeyondAnyOffset_isEmpty_withTheRealTotal() {
        var repo = new TenRows();

        var page = repo.fetchPage(null, 4_294_968, RowCap.MAX_ROWS); // 4,294,968 × 1000 wraps to 704 in an int

        assertEquals(List.of(), page.items());
        assertEquals(10, page.totalItems());
        assertEquals("never asked with a wrapped offset", List.of(), repo.offsets);
    }

    /** A binary field is compared by content: the same image read again is no change. */
    @Test
    public void aBinaryFieldWithTheSameBytes_isNoChange() {
        record Row(byte[] image) {
        }
        var projection = new Row(new byte[0]);

        assertFalse(Repository.changed(new Row(new byte[] { 1, 2 }), new Row(new byte[] { 1, 2 }), projection,
                Row::image));
        assertTrue(Repository.changed(new Row(new byte[] { 1, 2 }), new Row(new byte[] { 1, 3 }), projection,
                Row::image));
    }
}
