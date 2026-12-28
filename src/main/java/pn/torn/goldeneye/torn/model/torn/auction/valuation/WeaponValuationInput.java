package pn.torn.goldeneye.torn.model.torn.auction.valuation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * 武器估值入参
 *
 * @param itemName 物品型号名，与模型 models[].name 精确匹配
 * @param itemType 物品大类，仅 "Weapon" 参与估值
 * @param damage   面板伤害值，null 表示该条目无面板数据
 * @param accuracy 面板命中值，null 表示该条目无面板数据
 * @param bonuses  bonus 特效列表，最多只取前两条参与估值
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
public record WeaponValuationInput(
        String itemName,
        String itemType,
        BigDecimal damage,
        BigDecimal accuracy,
        List<WeaponValuationBonusInput> bonuses) {
    /**
     * 防御性复制 bonus 列表，null 视为空列表
     */
    public WeaponValuationInput {
        bonuses = bonuses == null ? List.of() : bonuses.stream().filter(Objects::nonNull).toList();
    }
}
