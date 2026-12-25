package pn.torn.goldeneye.torn.service.stocks.alert.notice.mention;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 冻结投递快照值对象测试: atQqIds非空归一化(null转空表、过滤非正数与null、去重保序、不可变副本)。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@DisplayName("冻结投递快照值对象测试")
class StockNoticeDeliverySnapshotTest {

    @Test
    @DisplayName("atQqIds为null_归一为空不可变列表")
    void constructor_nullAtQqIds_normalizesToEmptyImmutableList() {
        StockNoticeDeliverySnapshot snapshot = new StockNoticeDeliverySnapshot("正文", null);

        assertEquals("正文", snapshot.messageText());
        List<Long> atQqIds = snapshot.atQqIds();
        assertNotNull(atQqIds);
        assertTrue(atQqIds.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> atQqIds.add(1L));
    }

    @Test
    @DisplayName("atQqIds含非正数与重复_过滤null与非正数且去重保序保存不可变副本")
    void constructor_filtersNonPositiveAndDuplicatesKeepingOrder() {
        List<Long> source = new ArrayList<>(Arrays.asList(300L, -1L, null, 100L, 300L, 0L, 200L, 100L));

        StockNoticeDeliverySnapshot snapshot = new StockNoticeDeliverySnapshot("正文", source);
        source.add(999L);

        List<Long> atQqIds = snapshot.atQqIds();
        assertEquals(List.of(300L, 100L, 200L), atQqIds, "必须去重保序、过滤null与非正数,且与源列表隔离");
        assertThrows(UnsupportedOperationException.class, () -> atQqIds.add(1L));
    }

    @Test
    @DisplayName("atQqIds为List.of_空表保持为空不可变")
    void constructor_emptyList_staysEmpty() {
        StockNoticeDeliverySnapshot snapshot = new StockNoticeDeliverySnapshot("正文", List.of());

        assertTrue(snapshot.atQqIds().isEmpty());
        assertEquals(List.of(), snapshot.atQqIds());
    }
}
