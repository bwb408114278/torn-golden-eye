package pn.torn.goldeneye.torn.service.auction.valuation;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.DoublePair;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.ModelEntry;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.TtkEffectCoef;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.TtkParams;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationTierEnum;

import static pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationTierEnum.ORANGE;
import static pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationTierEnum.RED;

/**
 * 武器标准口径 TTK 代理式计算器（包级可见，专供 {@link WeaponValuationEngine} 使用）
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.10
 */
@NoArgsConstructor(access = AccessLevel.NONE)
final class WeaponTtkCalculator {
    /**
     * 含分型号 TTK 专项修正的特效名
     */
    private static final String SPECIALIST_EFFECT = "Specialist";

    /**
     * 计算白板对数 TTK
     *
     * @param ttk      TTK 参数
     * @param entry    命中的型号模型
     * @param damage   面板伤害
     * @param accuracy 面板命中
     * @return 白板对数 TTK
     */
    static double whiteboardLogTtk(TtkParams ttk, ModelEntry entry, double damage, double accuracy) {
        return ttk.b0() + ttk.model().getOrDefault(entry.name(), 0.0D)
                + ttk.dmg() * damage + ttk.acc() * accuracy
                + ttk.dmg2() * damage * damage + ttk.acc2() * accuracy * accuracy
                + ttk.dac() * damage * accuracy;
    }

    /**
     * 计算含特效的对数 TTK
     *
     * @param ttk       TTK 参数
     * @param modelName 武器型号名
     * @param base      白板对数 TTK
     * @param first     第一条 bonus 槽
     * @param second    第二条 bonus 槽
     * @return 含特效对数 TTK
     */
    static double logTtk(TtkParams ttk, String modelName, double base, BonusSlot first, BonusSlot second) {
        double total = base + effectDelta(ttk, modelName, first, base) + effectDelta(ttk, modelName, second, base);
        if (first.hasType() && second.hasType()) {
            total += ttk.e12() * (first.value() / 100.0D) * (second.value() / 100.0D);
            total += ttk.p12().getOrDefault(dictionaryPair(first.type(), second.type(), "|"), 0.0D);
        }
        int orange = tierCount(first, ORANGE) + tierCount(second, ORANGE);
        int red = tierCount(first, RED) + tierCount(second, RED);
        return total + orange * ttk.eo() + red * ttk.er();
    }

    /**
     * 按字典序拼接特效对
     *
     * @param first     第一个特效名
     * @param second    第二个特效名
     * @param separator 连接符
     * @return 字典序拼接结果
     */
    static String dictionaryPair(String first, String second, String separator) {
        return first.compareTo(second) <= 0 ? first + separator + second : second + separator + first;
    }

    /**
     * 计算单条 bonus 对对数 TTK 的增量（含 Specialist 分型号修正）
     *
     * @param ttk       TTK 参数
     * @param modelName 武器型号名
     * @param slot      档位槽
     * @param base      白板对数 TTK
     * @return 对数 TTK 增量
     */
    private static double effectDelta(TtkParams ttk, String modelName, BonusSlot slot, double base) {
        if (!slot.hasType()) {
            return 0.0D;
        }
        TtkEffectCoef params = ttk.eff().get(slot.type());
        if (params == null) {
            return 0.0D;
        }
        double ratio = slot.value() / 100.0D;
        double delta = params.c0() + params.c1() * ratio + params.c2() * ratio * ratio + params.c3() * base;
        if (SPECIALIST_EFFECT.equals(slot.type())) {
            DoublePair specCoef = ttk.specM().get(modelName);
            if (specCoef != null) {
                delta += specCoef.first() + specCoef.second() * ratio;
            }
        }
        return delta;
    }

    /**
     * 统计档位命中次数
     *
     * @param slot 档位槽
     * @param tier 目标档位
     * @return 命中返回 1，否则返回 0
     */
    private static int tierCount(BonusSlot slot, WeaponValuationTierEnum tier) {
        return slot.hasType() && slot.tier() == tier ? 1 : 0;
    }

    /**
     * 单条 bonus 的档位槽
     *
     * @param type  特效类型，空串表示槽位缺失
     * @param value 特效数值
     * @param tier  依据特效区间反推的档位
     */
    record BonusSlot(
            String type,
            int value,
            WeaponValuationTierEnum tier) {
        /**
         * 判断槽位是否有特效类型
         *
         * @return 有类型返回 true
         */
        boolean hasType() {
            return !type.isEmpty();
        }
    }
}
