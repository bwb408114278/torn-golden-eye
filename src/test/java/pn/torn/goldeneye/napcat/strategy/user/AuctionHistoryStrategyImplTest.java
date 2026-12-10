package pn.torn.goldeneye.napcat.strategy.user;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionDAO;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 拍卖历史物品条件构建测试。
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.09.17
 */
@DisplayName("拍卖历史物品条件构建测试")
class AuctionHistoryStrategyImplTest {

    private AuctionHistoryStrategyImpl strategy;

    @BeforeEach
    void setUp() {
        // 物品条件构建为纯映射逻辑，不访问数据库与渲染器
        strategy = new AuctionHistoryStrategyImpl(
                new TornAuctionDAO(),
                new AuctionQueryParamResolver(),
                new AuctionTableDocumentAssembler(new WeaponValuationFormatter()),
                mock(TableImageRenderer.class));
    }

    @Test
    @DisplayName("套装别名展开为该套装全部部位")
    void buildItemCondition_setAlias_expandsAllParts() {
        assertEquals(List.of("Riot Body", "Riot Boots", "Riot Gloves", "Riot Helmet", "Riot Pants"),
                strategy.buildItemCondition("R套"));

        assertSetAlias("A套", "Assault");
        assertSetAlias("V套", "Vanguard");
        assertSetAlias("先锋套", "Vanguard");
        assertSetAlias("血牛套", "Marauder");
        assertSetAlias("哨兵套", "Sentinel");
    }

    @Test
    @DisplayName("单部位别名仍按物品全名精确匹配，且 M4 别名不与 M4A1 前缀匹配冲突")
    void buildItemCondition_partAlias_returnsSingleFullName() {
        assertEquals(List.of("Riot Body"), strategy.buildItemCondition("R甲"));
        assertEquals(List.of("EOD Helmet"), strategy.buildItemCondition("EOD头"));
        assertEquals(List.of("Enfield SA-80"), strategy.buildItemCondition("sa"));
        assertEquals(List.of("Enfield SA-80"), strategy.buildItemCondition("sa80"));
        assertEquals(List.of("Benelli M4 Super"), strategy.buildItemCondition("m4"));
        assertEquals(List.of("M4A1 Colt Carbine"), strategy.buildItemCondition("m4a1"));
    }

    @Test
    @DisplayName("未登记别名仍按左起字母模糊匹配多个部位")
    void buildItemCondition_unregisteredPrefix_matchesPartsFuzzily() {
        assertEquals(List.of("EOD Apron", "EOD Boots", "EOD Gloves", "EOD Helmet", "EOD Pants"),
                strategy.buildItemCondition("EOD"));
    }

    /**
     * 断言套装别名展开出的物品全部属于该套装。
     *
     * @param alias   套装别名
     * @param setName 套装基名
     */
    private void assertSetAlias(String alias, String setName) {
        List<String> item = strategy.buildItemCondition(alias);

        assertEquals(5, item.size(), alias + "应展开为该套装全部部位");
        assertTrue(item.stream().allMatch(name -> name.startsWith(setName + " ")),
                alias + "展开结果应全部属于" + setName);
    }
}
