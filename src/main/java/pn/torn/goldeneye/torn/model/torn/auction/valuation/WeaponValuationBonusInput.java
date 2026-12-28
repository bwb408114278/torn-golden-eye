package pn.torn.goldeneye.torn.model.torn.auction.valuation;

/**
 * 武器估值入参中的单条 bonus 特效
 *
 * @param type  特效类型名，与模型 effects[].name 精确匹配
 * @param value 特效数值，即游戏内 bonus 的百分比数值
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
public record WeaponValuationBonusInput(
        String type,
        int value) {
}
