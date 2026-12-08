package pn.torn.goldeneye.napcat.strategy.auction;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.ImageQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.TornOngoingAuctionSyncSummary;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationEngine;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationModelLoader;
import pn.torn.goldeneye.torn.service.data.TornOngoingAuctionSyncService;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 当前拍卖查询与手动刷新策略测试。
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@DisplayName("当前拍卖查询与手动刷新策略测试")
class AuctionOngoingStrategyImplTest {

    @Test
    @DisplayName("当前拍卖按筛选条件查询在拍武器并输出统一Chromium表格图片")
    void handle_ongoingWeaponQuery_rendersAuctionImage() {
        TornAuctionOngoingDAO ongoingDao = mock(TornAuctionOngoingDAO.class);

        TornAuctionOngoingDO item = new TornAuctionOngoingDO();
        item.setId(596725L);
        item.setShortId(105);
        item.setStatus(TornAuctionOngoingDO.STATUS_ONGOING);
        item.setItemType("Weapon");
        item.setItemName("ArmaLite M-15A4");
        item.setWeaponCategory("Primary");
        item.setItemRarity("Orange");
        item.setItemDamage(new BigDecimal("74.00"));
        item.setItemAccuracy(new BigDecimal("58.00"));
        item.setItemQuality(new BigDecimal("175.00"));
        item.setBonus1Title("Revitalize");
        item.setBonus1Value(16);
        item.setPrice(200000000L);
        item.setBids(8);
        item.setPageNo(1);
        item.setEndTime(LocalDateTime.now().plusHours(4));
        item.setSnapshotTime(LocalDateTime.now());
        when(ongoingDao.queryOngoingList(any(), any(), eq(30))).thenReturn(List.of(item));

        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper());
        WeaponValuationEngine engine = new WeaponValuationEngine(loader);
        WeaponValuationFormatter formatter = new WeaponValuationFormatter();
        TableImageRenderer renderer = mock(TableImageRenderer.class);
        when(renderer.render(any(TableDocument.class))).thenReturn("ONGOING_BASE64");

        AuctionOngoingStrategyImpl strategy = new AuctionOngoingStrategyImpl(
                ongoingDao, new AuctionQueryParamResolver(), loader, engine,
                new AuctionTableDocumentAssembler(formatter), renderer);

        List<? extends QqMsgParam<?>> reply = strategy.handle(100L, new QqRecMsgSender(), "回E");
        assertEquals(1, reply.size());
        assertInstanceOf(ImageQqMsg.class, reply.getFirst());

        List<? extends QqMsgParam<?>> guide = strategy.handle(100L, new QqRecMsgSender(), "");
        TextQqMsg guideText = assertInstanceOf(TextQqMsg.class, guide.getFirst());
        assertTrue(guideText.getData().text().contains("g#当前拍卖#全部"));
    }

    @Test
    @DisplayName("超管手动同步当前拍卖策略调用同步服务并返回摘要")
    void manualSync_invokesSyncService() {
        TornOngoingAuctionSyncService syncService = mock(TornOngoingAuctionSyncService.class);
        when(syncService.syncOngoingAuctions(true)).thenReturn(new TornOngoingAuctionSyncSummary(
                620, 15, 42, 8, 5, LocalDateTime.of(2026, 12, 8, 12, 0)));
        AuctionOngoingSyncStrategyImpl strategy = new AuctionOngoingSyncStrategyImpl(syncService);

        assertTrue(strategy.isNeedSa());
        List<? extends QqMsgParam<?>> reply = strategy.handle(100L, new QqRecMsgSender(), "");
        verify(syncService).syncOngoingAuctions(true);
        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertTrue(textMsg.getData().text().contains("拉取: 620"));
        assertTrue(textMsg.getData().text().contains("新增: 15"));
    }
}
