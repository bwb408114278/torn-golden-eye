package pn.torn.goldeneye.torn.service.auction.image;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.utils.image.document.TableCellBadgeToneEnum;
import pn.torn.goldeneye.utils.image.document.TableCellContent;
import pn.torn.goldeneye.utils.image.document.TableCellStyleEnum;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.document.TableRow;
import pn.torn.goldeneye.utils.image.document.TableThemeEnum;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 拍卖行表格文档组装器测试。
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@DisplayName("拍卖行表格文档组装器测试")
class AuctionTableDocumentAssemblerTest {
    private final AuctionTableDocumentAssembler assembler =
            new AuctionTableDocumentAssembler(new WeaponValuationFormatter());

    @Test
    @DisplayName("历史成交表保持原武器8列与护甲7列定义并按稀有度上色")
    void buildHistoryDocument_preservesOriginalColumns() {
        TornAuctionDO weapon = new TornAuctionDO();
        weapon.setItemName("ArmaLite M-15A4");
        weapon.setItemType("Weapon");
        weapon.setPrice(151367581L);
        weapon.setFinishTime(LocalDateTime.of(2026, 12, 7, 20, 0));
        weapon.setItemQuality(new BigDecimal("180.50"));
        weapon.setItemRarity("Orange");
        weapon.setItemDamage(new BigDecimal("74.20"));
        weapon.setItemAccuracy(new BigDecimal("58.10"));
        weapon.setBonus1Title("Revitalize");
        weapon.setBonus1Value(16);

        TableDocument weaponDoc = assembler.buildHistoryDocument("历史测试", List.of(weapon), "共 1 条");
        assertEquals(TableThemeEnum.AUCTION.getDocumentType(), weaponDoc.documentType());
        assertEquals(8, weaponDoc.rows().get(1).cells().size());
        assertEquals(TableCellStyleEnum.AUCTION_ORANGE, weaponDoc.rows().get(2).cells().getFirst().style());
        TableCellContent.BadgeText weaponRarity = assertInstanceOf(
                TableCellContent.BadgeText.class, weaponDoc.rows().get(2).cells().get(4).content());
        assertEquals(TableCellStyleEnum.AUCTION_ORANGE, weaponDoc.rows().get(2).cells().get(4).style());
        assertEquals("", weaponRarity.primaryText());
        assertEquals("Orange", weaponRarity.badges().getFirst().text());
        assertEquals(TableCellBadgeToneEnum.WARNING, weaponRarity.badges().getFirst().badgeTone());

        TornAuctionDO armor = new TornAuctionDO();
        armor.setItemName("Riot Helmet");
        armor.setItemType("Armor");
        armor.setPrice(66000000L);
        armor.setFinishTime(LocalDateTime.of(2026, 12, 7, 20, 0));
        armor.setItemQuality(new BigDecimal("25.00"));
        armor.setItemRarity("Yellow");
        armor.setItemArmor(new BigDecimal("47.35"));
        armor.setBonus1Title("Impregnable");
        armor.setBonus1Value(22);

        TableDocument armorDoc = assembler.buildHistoryDocument("护甲历史", List.of(armor), "共 1 条");
        assertEquals(7, armorDoc.rows().get(1).cells().size());
        assertEquals(TableCellStyleEnum.AUCTION_YELLOW, armorDoc.rows().get(2).cells().getFirst().style());
    }

    @Test
    @DisplayName("当前拍卖表武器展示参考价与强度，护甲隐藏估价列，缺失估值显示短横线")
    void buildOngoingDocument_handlesWeaponValuationAndArmorHiding() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 8, 12, 0);
        TornAuctionOngoingDO valuedWeapon = buildOngoing(1L, 105, "Weapon", "ArmaLite M-15A4", "Red", now.plusHours(3));
        TornAuctionOngoingDO missingWeapon = buildOngoing(2L, 106, "Weapon", "Unknown Gun", "Yellow", now.plusHours(5));

        WeaponValuationResult val = new WeaponValuationResult(
                new BigDecimal("500000000"), new BigDecimal("300000000"), new BigDecimal("400000000"),
                new BigDecimal("600000000"), new BigDecimal("700000000"),
                0.973D, 38.13D, 56.0D, 31.9D, -0.45D,
                "Red", List.of("M-15A4 极深水区告警"), "2026-11-18");

        TableDocument weaponDoc = assembler.buildOngoingDocument(
                "当前拍卖", List.of(valuedWeapon, missingWeapon), Map.of(1L, val), now, now, "2026-11-18");
        TableRow headerRow = weaponDoc.rows().get(1);
        assertEquals(11, headerRow.cells().size());
        assertEquals("参考价", headerRow.cells().get(6).text());
        assertEquals("参考强度(TTK)", headerRow.cells().get(7).text());
        TableRow row1 = weaponDoc.rows().get(2);
        assertEquals("#105", row1.cells().get(0).text());
        TableCellContent.StackedText nameContent = assertInstanceOf(
                TableCellContent.StackedText.class, row1.cells().get(1).content());
        assertEquals(TableCellContent.LineEmphasis.NOTE, nameContent.lines().get(1).emphasis());
        TableCellContent.StackedText statsContent = assertInstanceOf(
                TableCellContent.StackedText.class, row1.cells().get(2).content());
        assertEquals("伤害 74", statsContent.lines().get(0).text());
        assertEquals("命中 58", statsContent.lines().get(1).text());
        assertEquals(TableCellContent.LineEmphasis.MAIN, statsContent.lines().get(0).emphasis());
        assertEquals(TableCellContent.LineEmphasis.MAIN, statsContent.lines().get(1).emphasis());
        assertTrue(row1.cells().get(6).text().contains("⚠ 500,000,000"));
        assertTrue(row1.cells().get(6).text().contains("400,000,000 – 600,000,000"));
        assertEquals("38.13 回合", row1.cells().get(7).text());
        TableCellContent.BadgeText rarityBadge = assertInstanceOf(
                TableCellContent.BadgeText.class, row1.cells().get(3).content());
        assertEquals("Red", rarityBadge.badges().getFirst().text());
        assertEquals(TableCellBadgeToneEnum.DANGER, rarityBadge.badges().getFirst().badgeTone());
        TableRow row2 = weaponDoc.rows().get(3);
        assertEquals("—", row2.cells().get(6).text());
        assertEquals("—", row2.cells().get(7).text());

        TornAuctionOngoingDO armor = buildOngoing(3L, 201, "Armor", "Riot Gloves", "Yellow", now.plusHours(2));
        TableDocument armorDoc = assembler.buildOngoingDocument(
                "当前护甲", List.of(armor), Map.of(), now, now, "2026-11-18");
        assertEquals(9, armorDoc.rows().get(1).cells().size());
        assertFalse(armorDoc.rows().get(1).cells().stream().anyMatch(c -> c.text().contains("参考价")));
    }

    private static TornAuctionOngoingDO buildOngoing(Long id, int shortId, String itemType,
                                                     String name, String rarity, LocalDateTime endTime) {
        TornAuctionOngoingDO item = new TornAuctionOngoingDO();
        item.setId(id);
        item.setShortId(shortId);
        item.setStatus(TornAuctionOngoingDO.STATUS_ONGOING);
        item.setItemType(itemType);
        item.setItemName(name);
        item.setItemRarity(rarity);
        item.setWeaponCategory("Weapon".equals(itemType) ? "Primary" : null);
        item.setItemDamage("Weapon".equals(itemType) ? new BigDecimal("74.0") : null);
        item.setItemAccuracy("Weapon".equals(itemType) ? new BigDecimal("58.0") : null);
        item.setItemArmor("Armor".equals(itemType) ? new BigDecimal("46.5") : null);
        item.setItemQuality(new BigDecimal("150.0"));
        item.setPrice(100000000L);
        item.setBids(8);
        item.setEndTime(endTime);
        item.setPageNo(2);
        item.setBonus1Title("Revitalize");
        item.setBonus1Value(16);
        return item;
    }
}
