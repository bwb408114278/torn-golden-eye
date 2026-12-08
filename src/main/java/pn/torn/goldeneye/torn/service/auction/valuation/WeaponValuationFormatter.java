package pn.torn.goldeneye.torn.service.auction.valuation;

import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationBonusInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.List;
import java.util.Locale;

/**
 * 武器估值格式化工具
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Component
public class WeaponValuationFormatter {
    /**
     * 金额千位分隔格式
     */
    private static final String PRICE_PATTERN = "#,###";
    /**
     * 缺失值占位符
     */
    private static final String MISSING = "—";
    /**
     * 区间连接符
     */
    private static final String RANGE_DASH = "–";
    /**
     * 负号，使用 Unicode 减号以与游戏内展示一致
     */
    private static final String MINUS = "−";
    /**
     * 面板分位前缀
     */
    private static final String PANEL_PREFIX = "P";
    /**
     * 回合数后缀
     */
    private static final String ROUND_SUFFIX = " 回合";
    /**
     * 风险提示前缀
     */
    private static final String WARNING_PREFIX = "⚠ ";

    /**
     * 格式化参考价：四舍五入为整数并加千位分隔符
     *
     * @param value 金额
     * @return 格式化结果，null 返回缺失占位符
     */
    public String formatPrice(BigDecimal value) {
        if (value == null) {
            return MISSING;
        }
        return new DecimalFormat(PRICE_PATTERN).format(value.setScale(0, RoundingMode.HALF_UP));
    }

    /**
     * 格式化分位区间
     *
     * @param p25 25% 分位
     * @param p75 75% 分位
     * @return 形如 128,400,000–178,200,000 的区间
     */
    public String formatRange(BigDecimal p25, BigDecimal p75) {
        return formatPrice(p25) + RANGE_DASH + formatPrice(p75);
    }

    /**
     * 格式化面板分位
     *
     * @param panelPct 面板分位，先夹取到 [0, 1]
     * @return 形如 P97.3 的展示值
     */
    public String formatPanelPct(double panelPct) {
        double clamped = Math.clamp(panelPct, 0.0D, 1.0D);
        return PANEL_PREFIX + String.format(Locale.ROOT, "%.1f", clamped * 100.0D);
    }

    /**
     * 格式化 TTK 降幅
     *
     * @param reductionPct 降幅百分比，正数表示相对白板更快
     * @return 0 返回 0%，正数返回 −32%，负数返回 +2%
     */
    public String formatTtkReduction(double reductionPct) {
        long rounded = Math.round(reductionPct);
        if (rounded == 0) {
            return "0%";
        }
        if (rounded > 0) {
            return MINUS + rounded + "%";
        }
        return "+" + Math.abs(rounded) + "%";
    }

    /**
     * 格式化标准口径 TTK
     *
     * @param ttk 含特效的标准口径 TTK
     * @return 形如 38.13 回合的展示值
     */
    public String formatTtk(double ttk) {
        return String.format(Locale.ROOT, "%.2f", ttk) + ROUND_SUFFIX;
    }

    /**
     * 拼装单件武器估价文本
     *
     * @param input        估值入参
     * @param result       估值结果
     * @param extraContext 在拍上下文，可为 null 或空
     * @return 逐行分隔的估价文本
     */
    public String formatValuationText(WeaponValuationInput input, WeaponValuationResult result,
                                      String extraContext) {
        StringBuilder text = new StringBuilder(256);
        appendHeader(text, input, result);
        text.append("参考价 ").append(formatPrice(result.median()))
                .append("（P25").append(RANGE_DASH).append("P75 ")
                .append(formatRange(result.p25(), result.p75())).append('）').append('\n');
        text.append("标准口径 TTK ").append(formatTtk(result.ttk()))
                .append("（较白板 ").append(formatTtkReduction(result.ttkReductionPct())).append('）')
                .append('\n');
        for (String warning : result.warnings()) {
            text.append(WARNING_PREFIX).append(warning).append('\n');
        }
        text.append("基线 ").append(result.baselineDate())
                .append("；参考价仅为模型估算，不是权威定价").append('\n');
        if (extraContext != null && !extraContext.isBlank()) {
            text.append(extraContext.strip()).append('\n');
        }
        return text.toString().stripTrailing();
    }

    /**
     * 追加首行：武器名、面板分位、主特效档位与特效列表
     *
     * @param text   文本缓冲
     * @param input  估值入参
     * @param result 估值结果
     */
    private void appendHeader(StringBuilder text, WeaponValuationInput input, WeaponValuationResult result) {
        text.append("【武器估值】").append(input.itemName())
                .append(" · 面板 ").append(formatPanelPct(result.panelPct()));
        if (result.primaryTier() != null) {
            text.append(" · 档位 ").append(result.primaryTier());
        }
        appendBonuses(text, input.bonuses());
        text.append('\n');
    }

    /**
     * 追加特效列表
     *
     * @param text    文本缓冲
     * @param bonuses 入参 bonus 列表
     */
    private void appendBonuses(StringBuilder text, List<WeaponValuationBonusInput> bonuses) {
        if (bonuses.isEmpty()) {
            text.append(" · 白板");
            return;
        }
        text.append(" · 特效 ");
        for (int index = 0; index < bonuses.size(); index++) {
            if (index > 0) {
                text.append("，");
            }
            WeaponValuationBonusInput bonus = bonuses.get(index);
            text.append(bonus.type()).append(' ').append(bonus.value()).append('%');
        }
    }
}
