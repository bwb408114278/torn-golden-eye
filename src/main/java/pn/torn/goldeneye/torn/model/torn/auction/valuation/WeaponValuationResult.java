package pn.torn.goldeneye.torn.model.torn.auction.valuation;

import java.math.BigDecimal;
import java.util.List;

/**
 * 武器估值结果
 *
 * @param median          参考价中位值
 * @param p10             参考价 P10 分位
 * @param p25             参考价 P25 分位
 * @param p75             参考价 P75 分位
 * @param p90             参考价 P90 分位
 * @param panelPct        面板分位，已夹取在 [0, 1]
 * @param ttk             标准口径 TTK（含特效）
 * @param ttkWhiteboard   同型号白板的标准口径 TTK
 * @param ttkReductionPct 标准口径 TTK 相对白板的降幅百分比，正数表示更快
 * @param ttkLogDelta     TTK 相对同型号基准的对数差，作为价格模型的时间项输入
 * @param primaryTier     主特效档位展示名，白板场景为 null
 * @param warnings        模型给出的风险提示，无提示时为空列表
 * @param baselineDate    模型训练基线日期
 * @author Bai
 * @version 1.9.8
 * @since 2026.12.08
 */
public record WeaponValuationResult(
        BigDecimal median,
        BigDecimal p10,
        BigDecimal p25,
        BigDecimal p75,
        BigDecimal p90,
        double panelPct,
        double ttk,
        double ttkWhiteboard,
        double ttkReductionPct,
        double ttkLogDelta,
        String primaryTier,
        List<String> warnings,
        String baselineDate) {
    /**
     * 防御性复制告警列表，null 视为空列表
     */
    public WeaponValuationResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
