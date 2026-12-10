package pn.torn.goldeneye.torn.service.auction.valuation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationBonusInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 武器估值引擎金标准与边界测试
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
@DisplayName("武器估值引擎金标准与边界测试")
class WeaponValuationEngineTest {
    /**
     * 金标准夹具的 classpath 路径
     */
    private static final String GOLDEN_PATH = "/auction/weapon-valuation-golden.json";
    /**
     * 中位价与分位价的相对误差容差
     */
    private static final double MEDIAN_TOLERANCE = 1.0E-6D;
    /**
     * TTK 的绝对误差容差
     */
    private static final double TTK_TOLERANCE = 1.0E-3D;
    /**
     * 面板分位的绝对误差容差
     */
    private static final double PANEL_TOLERANCE = 1.0E-3D;
    /**
     * 真实金标准样本条数
     */
    private static final int GOLDEN_SAMPLE_COUNT = 46;
    /**
     * 人工构造的深水区演示样本 id
     */
    private static final long DEMO_SAMPLE_ID = 990001L;
    /**
     * 夹具中的武器型号名，用于边界用例
     */
    private static final String SAMPLE_ITEM_NAME = "Axe";

    private static WeaponValuationModel model;
    private static WeaponValuationEngine engine;
    private static List<ListingDto> listings;
    private static Map<String, ValuationDto> valuationById;

    /**
     * 加载生产模型与金标准夹具
     *
     * @throws IOException 夹具读取失败
     */
    @BeforeAll
    static void setUp() throws IOException {
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader();
        model = loader.getModel().orElseThrow();
        engine = new WeaponValuationEngine(loader);
        try (InputStream stream = WeaponValuationEngineTest.class.getResourceAsStream(GOLDEN_PATH)) {
            GoldenDto golden = new ObjectMapper().readValue(stream, GoldenDto.class);
            listings = golden.listings();
            valuationById = golden.valuationById();
        }
    }

    @Test
    @DisplayName("46 条真实金标准样本逐条复现中位价、分位、TTK、面板分位与档位")
    void evaluate_matchesGoldenSamples() {
        int matched = 0;
        for (ListingDto listing : listings) {
            ValuationDto expected = valuationById.get(String.valueOf(listing.id()));
            if (expected == null || listing.id() == DEMO_SAMPLE_ID) {
                continue;
            }
            assertSample(listing, expected, requireValuation(listing));
            matched++;
        }
        assertEquals(GOLDEN_SAMPLE_COUNT, matched);
    }

    @Test
    @DisplayName("人工构造的深水区演示样本可估值且主特效为 Red")
    void evaluate_deepWaterDemoSample() {
        ListingDto listing = listings.stream()
                .filter(item -> item.id() == DEMO_SAMPLE_ID)
                .findFirst()
                .orElseThrow();
        WeaponValuationResult result = requireValuation(listing);
        assertEquals("Red", result.primaryTier());
        assertTrue(result.median().doubleValue() > 0.0D);
        assertEquals(model.baselineDate(), result.baselineDate());
    }

    @Test
    @DisplayName("其余 15 条无估值样本全部返回空")
    void evaluate_returnsEmptyForUncoveredListings() {
        int empty = 0;
        for (ListingDto listing : listings) {
            if (valuationById.containsKey(String.valueOf(listing.id()))) {
                continue;
            }
            assertTrue(engine.evaluate(toInput(listing), model).isEmpty(),
                    () -> "样本 " + listing.id() + " 不应有估值");
            empty++;
        }
        assertEquals(15, empty);
    }

    @Test
    @DisplayName("未覆盖型号返回空")
    void evaluate_returnsEmptyForUncoveredModel() {
        WeaponValuationInput input = new WeaponValuationInput("Unknown Weapon", "Weapon",
                new BigDecimal("40.0"), new BigDecimal("55.0"), List.of());
        assertTrue(engine.evaluate(input, model).isEmpty());
    }

    @Test
    @DisplayName("含模型未收录 bonus 类型返回空")
    void evaluate_returnsEmptyForUnlistedBonus() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("40.81"), new BigDecimal("55.78"),
                List.of(new WeaponValuationBonusInput("Spray", 25)));
        assertTrue(engine.evaluate(input, model).isEmpty());
    }

    @Test
    @DisplayName("白板无 bonus 时 TTK 降幅为 0")
    void evaluate_whiteboardHasZeroReduction() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("40.81"), new BigDecimal("55.78"), List.of());
        WeaponValuationResult result = engine.evaluate(input, model).orElseThrow();
        assertEquals(0.0D, result.ttkReductionPct(), 1.0E-12D);
        assertEquals(result.ttkWhiteboard(), result.ttk(), 1.0E-12D);
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    @DisplayName("双 bonus 时次特效档位更高则取次特效为主特效")
    void evaluate_secondBonusHigherTierBecomesPrimary() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("40.81"), new BigDecimal("55.78"),
                List.of(new WeaponValuationBonusInput("Berserk", 25),
                        new WeaponValuationBonusInput("Bleed", 60)));
        WeaponValuationResult result = engine.evaluate(input, model).orElseThrow();
        assertEquals("Red", result.primaryTier());
    }

    @Test
    @DisplayName("面板伤害缺失返回空")
    void evaluate_returnsEmptyWhenPanelMissing() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                null, new BigDecimal("55.78"), List.of());
        assertTrue(engine.evaluate(input, model).isEmpty());
    }

    @Test
    @DisplayName("面板值越界时面板分位夹取到端点且不越出 [0, 1]")
    void evaluate_clampsPanelPct() {
        WeaponValuationModel.ModelEntry axe = model.modelsByName().get(SAMPLE_ITEM_NAME);
        double expectedLow = Math.clamp((axe.dmP().getFirst().second() + axe.acP().getFirst().second()) / 2.0D,
                0.0D, 1.0D);
        WeaponValuationResult low = engine.evaluate(new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("-100"), new BigDecimal("-100"), List.of()), model).orElseThrow();
        assertEquals(expectedLow, low.panelPct(), 1.0E-12D);
        assertTrue(low.panelPct() >= 0.0D && low.panelPct() <= 1.0D);

        double expectedHigh = Math.clamp((axe.dmP().getLast().second() + axe.acP().getLast().second()) / 2.0D,
                0.0D, 1.0D);
        WeaponValuationResult high = engine.evaluate(new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("1E+9"), new BigDecimal("1E+9"), List.of()), model).orElseThrow();
        assertEquals(expectedHigh, high.panelPct(), 1.0E-12D);
        assertTrue(high.panelPct() >= 0.0D && high.panelPct() <= 1.0D);
    }

    @Test
    @DisplayName("ArmaLite M-15A4 极深水区红武高输出组合应触发深水区告警")
    void evaluate_m15a4DeepWater_emitsWarning() {
        WeaponValuationInput input = new WeaponValuationInput("ArmaLite M-15A4", "Weapon",
                new BigDecimal("82.00"), new BigDecimal("63.00"),
                List.of(new WeaponValuationBonusInput("Deadly", 12),
                        new WeaponValuationBonusInput("Expose", 18)));
        WeaponValuationResult result = engine.evaluate(input, model).orElseThrow();
        assertEquals("Red", result.primaryTier());
        assertTrue(result.ttkLogDelta() < -0.4D);
        assertEquals(1, result.warnings().size());
        assertTrue(result.warnings().getFirst().contains("M-15A4 极深水区"));
    }

    @Test
    @DisplayName("同一输入重复调用结果完全一致")
    void evaluate_isPureFunction() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("40.81"), new BigDecimal("55.78"),
                List.of(new WeaponValuationBonusInput("Plunder", 22)));
        WeaponValuationResult first = engine.evaluate(input, model).orElseThrow();
        WeaponValuationResult second = engine.evaluate(input, model).orElseThrow();
        assertEquals(first, second);
    }

    @Test
    @DisplayName("非武器大类或模型缺失返回空")
    void evaluate_returnsEmptyForNonWeaponKind() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Armor",
                new BigDecimal("40.81"), new BigDecimal("55.78"), List.of());
        assertTrue(engine.evaluate(input, model).isEmpty());
        assertTrue(engine.evaluate(input, null).isEmpty());
    }

    @Test
    @DisplayName("已加载模型的便捷入口可估值")
    void evaluate_usesLoadedModel() {
        WeaponValuationInput input = new WeaponValuationInput(SAMPLE_ITEM_NAME, "Weapon",
                new BigDecimal("40.81"), new BigDecimal("55.78"), List.of());
        Optional<WeaponValuationResult> result = engine.evaluate(input);
        assertTrue(result.isPresent());
        assertEquals(model.baselineDate(), result.orElseThrow().baselineDate());
    }

    @Test
    @DisplayName("Specialist 分型号修正、dualH、funcNoTtk 与功能类 sz3 二次项与新版 JS 引擎一致")
    void evaluate_specialistAndFuncFeatures_matchUpdatedFormula() {
        WeaponValuationInput specInput = new WeaponValuationInput("ArmaLite M-15A4", "Weapon",
                new BigDecimal("70"), new BigDecimal("65"),
                List.of(new WeaponValuationBonusInput("Specialist", 15),
                        new WeaponValuationBonusInput("Assassinate", 70)));
        WeaponValuationResult specResult = engine.evaluate(specInput, model).orElseThrow();
        assertEquals(609301731.5076809D, specResult.median().doubleValue(), 609301731.5076809D * MEDIAN_TOLERANCE);
        assertEquals(13.134886589025069D, specResult.ttk(), TTK_TOLERANCE);

        WeaponValuationInput funcInput = new WeaponValuationInput("ArmaLite M-15A4", "Weapon",
                new BigDecimal("74"), new BigDecimal("58"),
                List.of(new WeaponValuationBonusInput("Revitalize", 16)));
        WeaponValuationResult funcResult = engine.evaluate(funcInput, model).orElseThrow();
        assertEquals(5002953305.559765D, funcResult.median().doubleValue(), 5002953305.559765D * MEDIAN_TOLERANCE);
        assertEquals(14.372973050725545D, funcResult.ttk(), TTK_TOLERANCE);
    }

    /**
     * 逐字段断言单条样本
     *
     * @param listing  挂单样本
     * @param expected 夹具期望值
     * @param actual   引擎输出
     */
    private static void assertSample(ListingDto listing, ValuationDto expected, WeaponValuationResult actual) {
        String prefix = "样本 " + listing.id() + "(" + listing.name() + ")";
        assertEquals(expected.median().doubleValue(), actual.median().doubleValue(),
                Math.abs(expected.median().doubleValue()) * MEDIAN_TOLERANCE, prefix + " median");
        assertEquals(expected.p25().doubleValue(), actual.p25().doubleValue(),
                Math.abs(expected.p25().doubleValue()) * MEDIAN_TOLERANCE, prefix + " p25");
        assertEquals(expected.p75().doubleValue(), actual.p75().doubleValue(),
                Math.abs(expected.p75().doubleValue()) * MEDIAN_TOLERANCE, prefix + " p75");
        assertEquals(expected.ttk(), actual.ttk(), TTK_TOLERANCE, prefix + " ttk");
        assertEquals(expected.panelPct(), actual.panelPct(), PANEL_TOLERANCE, prefix + " panelPct");
        assertEquals(expected.primaryTier(), actual.primaryTier(), prefix + " primaryTier");
        assertEquals(expected.warnings(), actual.warnings(), prefix + " warnings");
    }

    /**
     * 断言样本可估值并返回结果
     *
     * @param listing 挂单样本
     * @return 估值结果
     */
    private static WeaponValuationResult requireValuation(ListingDto listing) {
        Optional<WeaponValuationResult> result = engine.evaluate(toInput(listing), model);
        assertTrue(result.isPresent(), () -> "样本 " + listing.id() + " 应可估值");
        return result.orElseThrow();
    }

    /**
     * 把挂单样本转换为估值入参
     *
     * @param listing 挂单样本
     * @return 估值入参
     */
    private static WeaponValuationInput toInput(ListingDto listing) {
        List<WeaponValuationBonusInput> bonuses = listing.bonuses() == null ? List.of()
                : listing.bonuses().stream()
                .map(bonus -> new WeaponValuationBonusInput(bonus.type(), bonus.value()))
                .toList();
        return new WeaponValuationInput(listing.name(), listing.kind(),
                listing.stats() == null ? null : listing.stats().damage(),
                listing.stats() == null ? null : listing.stats().accuracy(),
                bonuses);
    }

    /**
     * 金标准夹具
     *
     * @param listings      挂单样本
     * @param valuationById 以挂单 id 为键的期望估值
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GoldenDto(
            List<ListingDto> listings,
            Map<String, ValuationDto> valuationById) {
    }

    /**
     * 挂单样本
     *
     * @param id      挂单 id
     * @param name    物品型号名
     * @param kind    物品大类
     * @param stats   面板属性
     * @param bonuses bonus 列表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ListingDto(
            long id,
            String name,
            String kind,
            StatsDto stats,
            List<BonusDto> bonuses) {
    }

    /**
     * 面板属性
     *
     * @param damage   面板伤害
     * @param accuracy 面板命中
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StatsDto(
            BigDecimal damage,
            BigDecimal accuracy) {
    }

    /**
     * 单条 bonus
     *
     * @param type  特效类型
     * @param value 特效数值
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BonusDto(
            String type,
            int value) {
    }

    /**
     * 期望估值
     *
     * @param median      中位价
     * @param p25         25% 分位价
     * @param p75         75% 分位价
     * @param panelPct    面板分位
     * @param ttk         含特效标准口径 TTK
     * @param primaryTier 主特效档位
     * @param warnings    告警列表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ValuationDto(
            BigDecimal median,
            BigDecimal p25,
            BigDecimal p75,
            double panelPct,
            double ttk,
            String primaryTier,
            List<String> warnings) {
    }
}
