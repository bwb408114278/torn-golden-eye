package pn.torn.goldeneye.torn.service.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.base.torn.TornApi;
import pn.torn.goldeneye.configuration.DynamicTaskService;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.repository.dao.setting.SysSettingDAO;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.repository.model.torn.TornItemsDO;
import pn.torn.goldeneye.torn.manager.torn.TornItemsManager;
import pn.torn.goldeneye.torn.model.common.TornRepsLinkVO;
import pn.torn.goldeneye.torn.model.common.TornRespMetaDataVO;
import pn.torn.goldeneye.torn.model.torn.auction.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 当前在拍拍卖行增量同步与滚动短ID测试。
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@DisplayName("当前在拍拍卖行增量同步与滚动短ID测试")
class TornOngoingAuctionSyncServiceTest {

    @Test
    @DisplayName("增量同步应保持存量短ID不变、仅更新变更行、回绕分配新短ID并清理超宽限期截标行")
    @SuppressWarnings("unchecked")
    void applyIncrementalSync_updatesDiffAndRecyclesShortIds() {
        TornAuctionOngoingDAO ongoingDao = mock(TornAuctionOngoingDAO.class);
        SysSettingDAO settingDao = mock(SysSettingDAO.class);
        TornOngoingAuctionPersistenceService service = new TornOngoingAuctionPersistenceService(ongoingDao, settingDao);

        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 12, 0, 0);
        // 存量1：无变化（应跳过更新）
        TornAuctionOngoingDO unchanged = buildOngoing(101L, 1, TornAuctionOngoingDO.STATUS_ONGOING,
                1000L, 2, now.plusHours(5), now.minusHours(1), 1);
        // 存量2：出价升高（应保持短ID=9999并更新）
        TornAuctionOngoingDO changedOld = buildOngoing(102L, 9999, TornAuctionOngoingDO.STATUS_ONGOING,
                2000L, 3, now.plusHours(6), now.minusHours(1), 1);
        // 存量3：已截标但仍在2小时宽限期内（应标记为ENDED，暂不物理删除）
        TornAuctionOngoingDO endingWithinGrace = buildOngoing(103L, 2, TornAuctionOngoingDO.STATUS_ONGOING,
                3000L, 4, now.minusMinutes(30), now.minusHours(1), 1);
        // 存量4：已截标且超过2小时宽限期（应物理删除并释放短ID=3）
        TornAuctionOngoingDO expiredPastGrace = buildOngoing(104L, 3, TornAuctionOngoingDO.STATUS_ENDED,
                4000L, 5, now.minusHours(3), now.minusHours(3), null);

        when(ongoingDao.list()).thenReturn(List.of(unchanged, changedOld, endingWithinGrace, expiredPastGrace));
        when(ongoingDao.physicalDeleteByIds(List.of(104L))).thenReturn(1);
        // 游标在9998，9999已被存量2占用、1已被存量1占用、2已被宽限期占用，因此新挂单应回绕跳到3（刚释放）
        when(settingDao.querySettingValue(SettingConstants.KEY_AUCTION_ONGOING_SHORT_ID)).thenReturn("9998");

        TornAuctionOngoingDO incomingUnchanged = buildOngoing(101L, null, TornAuctionOngoingDO.STATUS_ONGOING,
                1000L, 2, now.plusHours(5), now, 1);
        TornAuctionOngoingDO incomingChanged = buildOngoing(102L, null, TornAuctionOngoingDO.STATUS_ONGOING,
                2500L, 4, now.plusHours(6), now, 1);
        TornAuctionOngoingDO incomingNew = buildOngoing(105L, null, TornAuctionOngoingDO.STATUS_ONGOING,
                500L, 1, now.plusHours(8), now, 1);

        TornOngoingAuctionSyncSummary summary = service.applyIncrementalSync(
                List.of(incomingUnchanged, incomingChanged, incomingNew), now);

        assertEquals(3, summary.fetchedCount());
        assertEquals(1, summary.insertedCount());
        assertEquals(1, summary.updatedCount());
        assertEquals(1, summary.endedCount());
        assertEquals(1, summary.purgedCount());

        ArgumentCaptor<List<TornAuctionOngoingDO>> insertCaptor = ArgumentCaptor.forClass(List.class);
        verify(ongoingDao).saveBatch(insertCaptor.capture());
        assertEquals(1, insertCaptor.getValue().size());
        assertEquals(105L, insertCaptor.getValue().getFirst().getId());
        assertEquals(3, insertCaptor.getValue().getFirst().getShortId());

        ArgumentCaptor<List<TornAuctionOngoingDO>> updateCaptor = ArgumentCaptor.forClass(List.class);
        verify(ongoingDao).updateBatchById(updateCaptor.capture());
        assertEquals(2, updateCaptor.getValue().size());
        TornAuctionOngoingDO updated102 = updateCaptor.getValue().getFirst();
        assertEquals(102L, updated102.getId());
        assertEquals(9999, updated102.getShortId());
        assertEquals(2500L, updated102.getPrice());

        TornAuctionOngoingDO ended103 = updateCaptor.getValue().get(1);
        assertEquals(103L, ended103.getId());
        assertEquals(TornAuctionOngoingDO.STATUS_ENDED, ended103.getStatus());
        assertNull(ended103.getPageNo());

        verify(settingDao).updateSetting(SettingConstants.KEY_AUCTION_ONGOING_SHORT_ID, "3");
    }

    @Test
    @DisplayName("滚动短ID分配在9999后正确回绕并跳过已占用编号")
    void nextAvailableShortId_wrapsAndSkipsOccupied() {
        int next = TornOngoingAuctionPersistenceService.nextAvailableShortId(9998, Set.of(9999, 1, 2));
        assertEquals(3, next);
    }

    @Test
    @DisplayName("游戏内页码按武器与护甲分别以截标时间升序每10条一页分配")
    void assignGamePageNumbers_partitionsByKindAndTenPerPage() {
        LocalDateTime base = LocalDateTime.of(2026, 12, 8, 12, 0, 0);
        List<TornAuctionOngoingDO> items = new ArrayList<>();
        for (int i = 1; i <= 11; i++) {
            TornAuctionOngoingDO weapon = buildOngoing((long) i, null, TornAuctionOngoingDO.STATUS_ONGOING,
                    100L, 1, base.plusMinutes(20 - i), base, null);
            weapon.setItemType("Weapon");
            items.add(weapon);
        }
        TornAuctionOngoingDO armor = buildOngoing(99L, null, TornAuctionOngoingDO.STATUS_ONGOING,
                100L, 1, base.plusMinutes(1), base, null);
        armor.setItemType("Armor");
        items.add(armor);

        TornOngoingAuctionSyncService.assignGamePageNumbers(items);

        // 截标最早的10把武器在第1页，第11把（id=1，截标最晚）在第2页
        TornAuctionOngoingDO latestWeapon = items.stream().filter(x -> x.getId() == 1L).findFirst().orElseThrow();
        TornAuctionOngoingDO earliestWeapon = items.stream().filter(x -> x.getId() == 11L).findFirst().orElseThrow();
        assertEquals(1, earliestWeapon.getPageNo());
        assertEquals(2, latestWeapon.getPageNo());
        assertEquals(1, armor.getPageNo());
    }

    @Test
    @DisplayName("Torn API翻页拉取应去重并传递至持久化层，接口异常时不覆盖存量")
    void syncOngoingAuctions_fetchesPagesAndPreservesDataOnFailure() {
        DynamicTaskService taskService = mock(DynamicTaskService.class);
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        TornApi tornApi = mock(TornApi.class);
        TornItemsManager itemsManager = mock(TornItemsManager.class);
        TornAuctionOngoingDAO ongoingDao = mock(TornAuctionOngoingDAO.class);
        TornOngoingAuctionPersistenceService persistenceService = mock(TornOngoingAuctionPersistenceService.class);
        ProjectProperty projectProperty = new ProjectProperty();

        TornItemsDO weaponMeta = new TornItemsDO();
        weaponMeta.setId(27);
        weaponMeta.setWeaponCategory("Primary");
        when(itemsManager.getMap()).thenReturn(Map.of(27, weaponMeta));

        TornAuctionListVO page1 = new TornAuctionListVO();
        page1.setAuctionhouseTimestamp(1796700000L);
        page1.setAuctionList(List.of(buildAuctionVo(501L, 1796703600L)));
        TornRespMetaDataVO meta1 = new TornRespMetaDataVO();
        TornRepsLinkVO links1 = new TornRepsLinkVO();
        links1.setNext("https://api.torn.com/v2/market/auctionhouse?cat=ongoing&limit=100&sort=ASC&offset=100");
        meta1.setLinks(links1);
        page1.setMetadata(meta1);

        TornAuctionListVO page2 = new TornAuctionListVO();
        page2.setAuctionList(List.of(buildAuctionVo(501L, 1796703600L), buildAuctionVo(502L, 1796707200L)));

        when(tornApi.sendRequest(any(TornOngoingAuctionDTO.class), eq(TornAuctionListVO.class)))
                .thenReturn(page1, page2);
        TornOngoingAuctionSyncSummary expected = new TornOngoingAuctionSyncSummary(
                2, 2, 0, 0, 0, LocalDateTime.of(2026, 12, 8, 12, 0));
        when(persistenceService.applyIncrementalSync(any(), any())).thenReturn(expected);

        TornOngoingAuctionSyncService syncService = new TornOngoingAuctionSyncService(
                taskService, executor, tornApi, itemsManager, ongoingDao, persistenceService, projectProperty);
        TornOngoingAuctionSyncSummary actual = syncService.syncOngoingAuctions(false);
        assertEquals(2, actual.fetchedCount());

        // 模拟接口返回空时的失败保护：不触发持久化落库
        TornOngoingAuctionPersistenceService untouchedPersistence = mock(TornOngoingAuctionPersistenceService.class);
        when(tornApi.sendRequest(any(TornOngoingAuctionDTO.class), eq(TornAuctionListVO.class)))
                .thenReturn(null);
        TornOngoingAuctionSyncService failingSync = new TornOngoingAuctionSyncService(
                taskService, executor, tornApi, itemsManager, ongoingDao, untouchedPersistence, projectProperty);
        assertThrows(BizException.class, () -> failingSync.syncOngoingAuctions(false));
        verify(untouchedPersistence, never()).applyIncrementalSync(any(), any());
    }

    private static TornAuctionOngoingDO buildOngoing(Long id, Integer shortId, String status, Long price,
                                                     Integer bids, LocalDateTime endTime,
                                                     LocalDateTime snapshotTime, Integer pageNo) {
        TornAuctionOngoingDO item = new TornAuctionOngoingDO();
        item.setId(id);
        item.setShortId(shortId);
        item.setStatus(status);
        item.setPrice(price);
        item.setBids(bids);
        item.setEndTime(endTime);
        item.setSnapshotTime(snapshotTime);
        item.setPageNo(pageNo);
        item.setItemType("Weapon");
        item.setItemName("ArmaLite M-15A4");
        item.setItemRarity("Orange");
        return item;
    }

    private static TornAuctionVO buildAuctionVo(long id, long endTimestamp) {
        TornAuctionVO vo = new TornAuctionVO();
        vo.setId(id);
        vo.setTimestamp(endTimestamp);
        vo.setPrice(0L);
        vo.setBids(0);
        TornAuctionUserVO seller = new TornAuctionUserVO();
        seller.setId(1001L);
        seller.setName("SellerA");
        vo.setSeller(seller);
        vo.setBuyer(null);
        TornAuctionItemVO item = new TornAuctionItemVO();
        item.setId(27);
        item.setUid(22103749453L);
        item.setName("M4A1 Colt Carbine");
        item.setType("Weapon");
        item.setSubType("Rifle");
        item.setRarity("yellow");
        TornAuctionItemStatsVO stats = new TornAuctionItemStatsVO();
        stats.setDamage(new BigDecimal("62.15"));
        stats.setAccuracy(new BigDecimal("50.40"));
        stats.setQuality(new BigDecimal("105.56"));
        item.setStats(stats);
        vo.setItem(item);
        return vo;
    }
}
