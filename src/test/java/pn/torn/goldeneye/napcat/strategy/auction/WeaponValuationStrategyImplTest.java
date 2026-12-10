package pn.torn.goldeneye.napcat.strategy.auction;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.ImageQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionDAO;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationEngine;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationModelLoader;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 武器估价策略纯参数契约与图文混发测试。
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
@DisplayName("武器估价策略测试")
class WeaponValuationStrategyImplTest {
    private TornAuctionOngoingDAO ongoingDao;
    private TornAuctionDAO auctionDao;
    private TableImageRenderer renderer;
    private WeaponValuationStrategyImpl strategy;

    @BeforeEach
    void setUp() {
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader();
        WeaponValuationEngine engine = new WeaponValuationEngine(loader);
        WeaponValuationFormatter formatter = new WeaponValuationFormatter();
        ongoingDao = mock(TornAuctionOngoingDAO.class);
        auctionDao = mock(TornAuctionDAO.class);
        renderer = mock(TableImageRenderer.class);
        when(renderer.render(any(TableDocument.class))).thenReturn("MOCK_BASE64");
        strategy = new WeaponValuationStrategyImpl(
                loader, engine, formatter, new AuctionQueryParamResolver(),
                ongoingDao, auctionDao, new AuctionTableDocumentAssembler(formatter), renderer);
    }

    @Test
    @DisplayName("手工双特效参数按纯参数契约估价并图文混发附带历史参考表")
    void handle_manualDualBonus_returnsTextAndHistoryImage() {
        when(auctionDao.queryRecentByWeaponAndDualBonus("ArmaLite M-15A4", "Specialist", "Assassinate", 10))
                .thenReturn(List.of(buildHistoryDeal("ArmaLite M-15A4", "Specialist", 15, "Assassinate", 70)));

        List<? extends QqMsgParam<?>> reply = strategy.handle(100L, new QqRecMsgSender(),
                "arma#70#65#spec:15#ass:70");

        assertEquals(2, reply.size());
        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.get(0));
        assertInstanceOf(ImageQqMsg.class, reply.get(1));
        String text = textMsg.getData().text();
        assertTrue(text.contains("【武器估值】ArmaLite M-15A4"));
        assertTrue(text.contains("伤害：70，命中：65，品质：橙色"));
        assertTrue(text.contains("特效 Specialist 15%，Assassinate 70%"));
        assertTrue(text.contains("参考价：644.66m (644,657,556)，价格范围（497.75m – 776.19m）"));
        assertTrue(text.contains("预计 13.13 回合战胜对手"));
        assertTrue(text.contains("参考价仅为模型估算，不是权威定价"));
        assertFalse(text.contains("2026-11-18"));
        verify(auctionDao).queryRecentByWeaponAndDualBonus("ArmaLite M-15A4", "Specialist", "Assassinate", 10);
    }

    @Test
    @DisplayName("白板武器输入（手工与短ID）在策略入口被拒绝估价")
    void handle_whiteboard_throwsBizException() {
        QqRecMsgSender sender = new QqRecMsgSender();
        BizException manualEx = assertThrows(BizException.class,
                () -> strategy.handle(100L, sender, "KDC#68.5#65.0"));
        assertTrue(manualEx.getMsg().contains("白板"));
        assertThrows(BizException.class, () -> strategy.handle(100L, sender, "KDC#68.5#65.0#"));

        TornAuctionOngoingDO whiteboardOngoing = new TornAuctionOngoingDO();
        whiteboardOngoing.setShortId(106);
        whiteboardOngoing.setItemType("Weapon");
        whiteboardOngoing.setItemName("Kodachi");
        whiteboardOngoing.setItemDamage(new BigDecimal("68.50"));
        whiteboardOngoing.setItemAccuracy(new BigDecimal("65.00"));
        when(ongoingDao.queryByShortId(106)).thenReturn(whiteboardOngoing);

        BizException ongoingEx = assertThrows(BizException.class, () -> strategy.handle(100L, sender, "106"));
        assertTrue(ongoingEx.getMsg().contains("无武器特效"));
        verify(renderer, never()).render(any());
    }

    @Test
    @DisplayName("通过内部滚动短ID直查在拍武器并返回附带在拍上下文的估价")
    void handle_shortId_queriesOngoingAndEvaluates() {
        TornAuctionOngoingDO ongoing = new TornAuctionOngoingDO();
        ongoing.setId(596725L);
        ongoing.setShortId(105);
        ongoing.setStatus(TornAuctionOngoingDO.STATUS_ONGOING);
        ongoing.setItemType("Weapon");
        ongoing.setItemName("ArmaLite M-15A4");
        ongoing.setItemDamage(new BigDecimal("74.00"));
        ongoing.setItemAccuracy(new BigDecimal("58.00"));
        ongoing.setBonus1Title("Revitalize");
        ongoing.setBonus1Value(16);
        ongoing.setPrice(200000000L);
        ongoing.setBids(9);
        ongoing.setPageNo(3);
        ongoing.setEndTime(LocalDateTime.of(2026, 12, 9, 12, 0));
        when(ongoingDao.queryByShortId(105)).thenReturn(ongoing);
        when(auctionDao.queryRecentByWeaponAndBonus("ArmaLite M-15A4", "Revitalize", 10)).thenReturn(List.of());

        List<? extends QqMsgParam<?>> reply = strategy.handle(100L, new QqRecMsgSender(), "105");

        assertEquals(1, reply.size());
        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        String text = textMsg.getData().text();
        assertTrue(text.contains("在拍编号 #105，状态：拍卖中，第3页"));
        assertTrue(text.contains("当前出价 200m（200,000,000）竞拍次数（9 次）"));
        assertTrue(text.contains("截止日期 2026-12-09 12:00:00"));
        assertTrue(text.endsWith("暂无可参考的成交历史"));
    }

    @Test
    @DisplayName("短ID对应护甲或参数非法时抛出明确业务提示")
    void handle_invalidInputs_throwBizException() {
        TornAuctionOngoingDO armor = new TornAuctionOngoingDO();
        armor.setShortId(200);
        armor.setItemType("Armor");
        armor.setItemName("Riot Gloves");
        when(ongoingDao.queryByShortId(200)).thenReturn(armor);
        QqRecMsgSender sender = new QqRecMsgSender();

        assertThrows(BizException.class, () -> strategy.handle(100L, sender, "200"));
        assertThrows(BizException.class, () -> strategy.handle(100L, sender, "999"));
        assertThrows(BizException.class, () -> strategy.handle(100L, sender, "arma#70"));
        assertThrows(BizException.class, () -> strategy.handle(100L, sender, "arma#70#65#spec:15#spec:20"));
    }

    @Test
    @DisplayName("无参数时返回格式引导文案并附带武器与特效别名（不含护甲别名）")
    void handle_blankParam_returnsGuide() {
        List<? extends QqMsgParam<?>> reply = strategy.handle(100L, new QqRecMsgSender(), "");

        assertEquals(1, reply.size());
        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        String text = textMsg.getData().text();
        assertTrue(text.contains("g#武器估价#arma#70#65#spec:15#ass:70"));
        assertTrue(text.contains("支持的武器别名如下"));
        assertTrue(text.contains("阿玛"));
        assertTrue(text.contains("SA80"));
        assertTrue(text.contains("M4"));
        assertTrue(text.contains("KDC"));
        assertTrue(text.contains("支持的特效别名如下"));
        assertTrue(text.contains("回E"));
        assertFalse(text.contains("R套"));
        assertFalse(text.contains("EOD头"));
    }

    private static TornAuctionDO buildHistoryDeal(String itemName, String b1, int v1, String b2, int v2) {
        TornAuctionDO deal = new TornAuctionDO();
        deal.setItemName(itemName);
        deal.setItemType("Weapon");
        deal.setPrice(500000000L);
        deal.setFinishTime(LocalDateTime.of(2026, 12, 7, 18, 0));
        deal.setItemQuality(new BigDecimal("180.00"));
        deal.setItemRarity("Orange");
        deal.setItemDamage(new BigDecimal("74.00"));
        deal.setItemAccuracy(new BigDecimal("58.00"));
        deal.setBonus1Title(b1);
        deal.setBonus1Value(v1);
        deal.setBonus2Title(b2);
        deal.setBonus2Value(v2);
        return deal;
    }
}
