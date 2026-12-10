package pn.torn.goldeneye.torn.service.auction.valuation;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.*;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationTierEnum.*;

/**
 * 拍卖行武器估值引擎
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
@Component
@RequiredArgsConstructor
public class WeaponValuationEngine {
    /**
     * 参与估值的物品大类
     */
    private static final String WEAPON_TYPE = "Weapon";
    /**
     * 存在市场天花板的型号名
     */
    private static final String DEEP_WATER_ITEM_NAME = "ArmaLite M-15A4";
    /**
     * 深水区告警文案，与线上推理实现的 {@code jc} 常量一致
     */
    private static final String DEEP_WATER_WARNING =
            "M-15A4 极深水区(u<-0.40)存在市场天花板，模型中位价可能偏高约 1.5~2 倍";
    /**
     * 档位区间的固定键顺序，与 JS 版的区间判定顺序一致
     */
    private static final List<String> TIER_KEYS = List.of("red", "orange", "yellow");
    /**
     * 无主特效时的残差分组档位名
     */
    private static final String NONE_TIER = "None";
    /**
     * 档位跃迁平滑开始的档位分位
     */
    private static final double TIER_SMOOTH_START = 0.94D;
    /**
     * 档位跃迁平滑区间宽度
     */
    private static final double TIER_SMOOTH_RANGE = 0.06D;
    /**
     * 含分型号 TTK 专项修正的特效名
     */
    private static final String SPECIALIST_EFFECT = "Specialist";
    /**
     * 功能类特效标准化数值上限
     */
    private static final double FUNC_NORM_MAX = 1.5D;

    private final WeaponValuationModelLoader modelLoader;

    /**
     * 使用已加载的模型对单件武器估值
     *
     * @param input 估值入参
     * @return 估值结果；模型未加载或输入不满足估值条件时返回空
     */
    public Optional<WeaponValuationResult> evaluate(WeaponValuationInput input) {
        return modelLoader.getModel().flatMap(model -> evaluate(input, model));
    }

    /**
     * 纯函数估值入口，使用调用方显式传入的模型
     *
     * @param input 估值入参
     * @param model 估值模型
     * @return 估值结果；输入不满足估值条件时返回空
     */
    public Optional<WeaponValuationResult> evaluate(WeaponValuationInput input, WeaponValuationModel model) {
        if (input == null || model == null || !WEAPON_TYPE.equals(input.itemType())) {
            return Optional.empty();
        }
        String itemName = input.itemName();
        if (itemName == null) {
            return Optional.empty();
        }
        ModelEntry entry = model.modelsByName().get(itemName);
        if (entry == null || !isUsable(input.damage()) || !isUsable(input.accuracy())) {
            return Optional.empty();
        }
        if (!isBonusSupported(input.bonuses(), model)) {
            return Optional.empty();
        }
        return Optional.of(compute(input, model, entry));
    }

    /**
     * 判断面板数值是否可用于推理
     *
     * @param value 面板数值
     * @return 非空且有限时返回 true
     */
    private static boolean isUsable(BigDecimal value) {
        return value != null && Double.isFinite(value.doubleValue());
    }

    /**
     * 判断全部 bonus 类型是否都被模型收录
     *
     * @param bonuses 入参 bonus 列表
     * @param model   估值模型
     * @return 全部收录时返回 true
     */
    private static boolean isBonusSupported(List<WeaponValuationBonusInput> bonuses, WeaponValuationModel model) {
        for (WeaponValuationBonusInput bonus : bonuses) {
            if (bonus.type() == null || !model.effectsByName().containsKey(bonus.type())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 执行一次完整估值
     *
     * @param input 估值入参
     * @param model 估值模型
     * @param entry 命中的型号模型
     * @return 估值结果
     */
    private static WeaponValuationResult compute(WeaponValuationInput input, WeaponValuationModel model,
                                                 ModelEntry entry) {
        double damage = input.damage().doubleValue();
        double accuracy = input.accuracy().doubleValue();
        BonusSlot first = toSlot(model, input.bonuses(), 0);
        BonusSlot second = toSlot(model, input.bonuses(), 1);
        BonusSlot primary = primaryOf(first, second);
        double damagePct = interp(entry.dmP(), damage);
        double accuracyPct = interp(entry.acP(), accuracy);
        double panelPct = clamp01((damagePct + accuracyPct) / 2.0D);
        double panelDiff = accuracyPct - damagePct;
        EffectEntry firstEffect = resolveEffect(model, first);
        EffectEntry secondEffect = resolveEffect(model, second);
        double firstPct = firstEffect == null ? 0.0D : interp(firstEffect.p1(), first.value());
        double secondPct = secondEffect == null ? 0.0D : interp(secondTable(secondEffect), second.value());
        double firstNorm = normalizeFuncValue(firstEffect, first.value());
        double secondNorm = normalizeFuncValue(secondEffect, second.value());
        double whiteboardLog = whiteboardLogTtk(model.ttk(), entry, damage, accuracy);
        double ttkWhiteboard = Math.exp(whiteboardLog);
        double ttk = Math.exp(logTtk(model.ttk(), entry.name(), whiteboardLog, first, second));
        PriceContext context = new PriceContext(panelPct, panelDiff, Math.log(ttk) - Math.log(entry.ttkM()),
                primary, first, second, firstEffect, secondEffect, firstPct, secondPct, firstNorm, secondNorm);
        double median = Math.exp(logPrice(model, entry, context));
        return buildResult(model, entry, context, median, ttk, ttkWhiteboard);
    }

    /**
     * 组装估值结果，含残差区间与深水区告警
     *
     * @param model         估值模型
     * @param entry         命中的型号模型
     * @param context       推理中间量
     * @param median        对数价格还原后的中位价
     * @param ttk           含特效的标准口径 TTK
     * @param ttkWhiteboard 白板标准口径 TTK
     * @return 估值结果
     */
    private static WeaponValuationResult buildResult(WeaponValuationModel model, ModelEntry entry,
                                                     PriceContext context, double median, double ttk,
                                                     double ttkWhiteboard) {
        ResidQuantiles residual = residualOf(model, context);
        double reduction = ttkWhiteboard > 0 ? (1.0D - ttk / ttkWhiteboard) * 100.0D : 0.0D;
        List<String> warnings = new ArrayList<>(1);
        if (DEEP_WATER_ITEM_NAME.equals(entry.name()) && context.primary().tier() == RED
                && context.logTtkDelta() < -0.4D) {
            warnings.add(DEEP_WATER_WARNING);
        }
        return new WeaponValuationResult(BigDecimal.valueOf(median),
                BigDecimal.valueOf(median * Math.exp(residual.p10())),
                BigDecimal.valueOf(median * Math.exp(residual.p25())),
                BigDecimal.valueOf(median * Math.exp(residual.p75())),
                BigDecimal.valueOf(median * Math.exp(residual.p90())),
                context.panelPct(), ttk, ttkWhiteboard, reduction, context.logTtkDelta(),
                context.primary().tier() == null ? null : context.primary().tier().getCode(),
                warnings, model.baselineDate());
    }

    /**
     * 按主特效档位与是否双特效选择残差分组
     *
     * @param model   估值模型
     * @param context 推理中间量
     * @return 残差分位，分组缺失时回退全局残差
     */
    private static ResidQuantiles residualOf(WeaponValuationModel model, PriceContext context) {
        String tierCode = context.primary().tier() == null ? NONE_TIER : context.primary().tier().getCode();
        String segmentKey = tierCode + "|" + (context.hasDual() ? "1" : "0");
        return model.residSeg().getOrDefault(segmentKey, model.resid());
    }

    /**
     * 把入参 bonus 转换为档位槽，缺省槽为空类型与零数值
     *
     * @param model   估值模型
     * @param bonuses 入参 bonus 列表
     * @param index   槽位下标
     * @return 档位槽
     */
    private static BonusSlot toSlot(WeaponValuationModel model, List<WeaponValuationBonusInput> bonuses, int index) {
        if (index >= bonuses.size()) {
            return new BonusSlot("", 0, null);
        }
        WeaponValuationBonusInput bonus = bonuses.get(index);
        String type = bonus.type();
        return new BonusSlot(type == null ? "" : type, bonus.value(), inferTier(model, type, bonus.value()));
    }

    /**
     * 按档位更高者确定主特效，档位相同时取第一条
     *
     * @param first  第一条 bonus 槽
     * @param second 第二条 bonus 槽
     * @return 主特效槽
     */
    private static BonusSlot primaryOf(BonusSlot first, BonusSlot second) {
        return rank(second.tier()) > rank(first.tier()) ? second : first;
    }

    /**
     * 档位权重，空档位视为 0
     *
     * @param tier 档位
     * @return 档位权重
     */
    private static int rank(WeaponValuationTierEnum tier) {
        return tier == null ? 0 : tier.getRank();
    }

    /**
     * 解析 bonus 对应的特效模型
     *
     * @param model 估值模型
     * @param slot  档位槽
     * @return 特效模型，空槽返回 null
     */
    private static EffectEntry resolveEffect(WeaponValuationModel model, BonusSlot slot) {
        return slot.type().isEmpty() ? null : model.effectsByName().get(slot.type());
    }

    /**
     * 取特效作为次特效时的分位表，模型未提供时沿用主分位表
     *
     * @param effect 特效模型
     * @return 分位表
     */
    private static List<DoublePair> secondTable(EffectEntry effect) {
        return effect.p2().isEmpty() ? effect.p1() : effect.p2();
    }

    /**
     * 二分线性插值，越界时返回端点值，空表返回 0.5
     *
     * @param table 升序分位表
     * @param value 待插值数值
     * @return 插值结果
     */
    private static double interp(List<DoublePair> table, double value) {
        if (table.isEmpty()) {
            return 0.5D;
        }
        DoublePair first = table.getFirst();
        if (value <= first.first()) {
            return first.second();
        }
        DoublePair last = table.getLast();
        if (value >= last.first()) {
            return last.second();
        }
        int low = 0;
        int high = table.size() - 1;
        while (low < high - 1) {
            int middle = (low + high) >>> 1;
            if (table.get(middle).first() <= value) {
                low = middle;
            } else {
                high = middle;
            }
        }
        DoublePair left = table.get(low);
        DoublePair right = table.get(high);
        return right.first() > left.first()
                ? left.second() + (right.second() - left.second()) * (value - left.first())
                / (right.first() - left.first())
                : left.second();
    }

    /**
     * 查找分位表中最后一个不大于目标数值的条目
     *
     * @param table 升序分位表
     * @param value 目标数值
     * @return 命中的分位值，没有命中时返回 null
     */
    private static Double lastAtOrBelow(List<DoublePair> table, double value) {
        int low = 0;
        int high = table.size() - 1;
        int found = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (table.get(middle).first() <= value) {
                found = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return found < 0 ? null : table.get(found).second();
    }

    /**
     * 按特效区间推断档位，未命中区间时取最近档位
     *
     * @param model 估值模型
     * @param type  特效类型
     * @param value 特效数值
     * @return 档位，类型为空、数值为 0 或特效无区间时返回 null
     */
    private static WeaponValuationTierEnum inferTier(WeaponValuationModel model, String type, int value) {
        if (type == null || type.isEmpty() || value == 0) {
            return null;
        }
        EffectEntry effect = model.effectsByName().get(type);
        if (effect == null || effect.tiers().isEmpty()) {
            return null;
        }
        for (String key : TIER_KEYS) {
            DoublePair range = effect.tiers().get(key);
            if (range != null && value >= range.first() && value <= range.second()) {
                return WeaponValuationTierEnum.fromTierKey(key);
            }
        }
        List<String> candidates = TIER_KEYS.stream().filter(effect.tiers()::containsKey).toList();
        if (candidates.isEmpty()) {
            return null;
        }
        String nearest = candidates.stream()
                .min(Comparator.comparingDouble((String key) -> Math.abs(value - effect.tiers().get(key).first()))
                        .thenComparing(Comparator.naturalOrder()))
                .orElse(candidates.getFirst());
        return WeaponValuationTierEnum.fromTierKey(nearest);
    }

    /**
     * 面板分位夹取到 [0, 1]
     *
     * @param value 面板分位
     * @return 夹取后的面板分位
     */
    private static double clamp01(double value) {
        return Math.clamp(value, 0.0D, 1.0D);
    }

    /**
     * 计算白板对数 TTK
     *
     * @param ttk      TTK 参数
     * @param entry    命中的型号模型
     * @param damage   面板伤害
     * @param accuracy 面板命中
     * @return 白板对数 TTK
     */
    private static double whiteboardLogTtk(TtkParams ttk, ModelEntry entry, double damage, double accuracy) {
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
    private static double logTtk(TtkParams ttk, String modelName, double base, BonusSlot first, BonusSlot second) {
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
     * 按字典序拼接特效对
     *
     * @param first     第一个特效名
     * @param second    第二个特效名
     * @param separator 连接符
     * @return 字典序拼接结果
     */
    private static String dictionaryPair(String first, String second, String separator) {
        return first.compareTo(second) <= 0 ? first + separator + second : second + separator + first;
    }

    /**
     * 计算对数价格
     *
     * @param model   估值模型
     * @param entry   命中的型号模型
     * @param context 推理中间量
     * @return 对数价格
     */
    private static double logPrice(WeaponValuationModel model, ModelEntry entry, PriceContext context) {
        Coef coef = model.coef();
        double logPrice = coef.b0() + entry.alpha() + ttkHinge(coef, entry, context.logTtkDelta());
        logPrice += primaryEffectAdjust(entry, context.primary());
        logPrice += panelAdjust(coef, context.panelPct());
        logPrice += panelDiffAdjust(coef, context);
        logPrice += coef.time() * model.weeks();
        logPrice += effectAdjust(coef, context);
        logPrice += tierStep(coef, entry, context.primary().tier());
        logPrice += tierSmoothStep(model, entry, coef, context);
        logPrice += dualAdjust(model, coef, context);
        logPrice += dualOutputAdjust(model, entry, coef, context);
        return logPrice;
    }

    /**
     * 计算型号主特效固定修正
     *
     * @param entry   命中的型号模型
     * @param primary 主特效槽
     * @return 固定修正
     */
    private static double primaryEffectAdjust(ModelEntry entry, BonusSlot primary) {
        return primary.hasType() ? entry.ef().getOrDefault(primary.type(), 0.0D) : 0.0D;
    }

    /**
     * 计算 TTK 对数差相关的铰链项
     *
     * @param coef  全局回归系数
     * @param entry 命中的型号模型
     * @param delta TTK 对数差
     * @return 铰链项合计
     */
    private static double ttkHinge(Coef coef, ModelEntry entry, double delta) {
        return coef.gu() * delta + hingeSum(coef.gh(), delta)
                + entry.u() * delta + hingeSum(entry.h(), delta);
    }

    /**
     * 累加铰链项
     *
     * @param table 铰链项表
     * @param delta TTK 对数差
     * @return 铰链项合计
     */
    private static double hingeSum(List<DoublePair> table, double delta) {
        double total = 0.0D;
        for (DoublePair item : table) {
            total += item.second() * Math.max(0.0D, -(delta + item.first()));
        }
        return total;
    }

    /**
     * 计算面板分位相关项
     *
     * @param coef     全局回归系数
     * @param panelPct 面板分位
     * @return 面板分位项合计
     */
    private static double panelAdjust(Coef coef, double panelPct) {
        return coef.pctl() * panelPct
                + coef.pctl50() * Math.max(0.0D, panelPct - 0.5D)
                + coef.pctl80() * Math.max(0.0D, panelPct - 0.8D)
                + coef.pctl95() * Math.max(0.0D, panelPct - 0.95D);
    }

    /**
     * 计算面板分位差（命中分位减伤害分位）修正项
     *
     * @param coef    全局回归系数
     * @param context 推理中间量
     * @return 面板分位差修正项
     */
    private static double panelDiffAdjust(Coef coef, PriceContext context) {
        double firstFa = context.firstEffect() == null ? 0.0D : context.firstEffect().fa();
        double secondFa = context.secondEffect() == null ? 0.0D : context.secondEffect().fa();
        return (coef.pdiff() + firstFa + secondFa) * context.panelDiff();
    }

    /**
     * 计算功能类特效标准化数值，夹取到 [0, 1.5]
     *
     * @param effect 特效模型
     * @param value  特效数值
     * @return 标准化数值，非功能类或无有效区间时返回 0
     */
    private static double normalizeFuncValue(EffectEntry effect, int value) {
        if (!isFunc(effect) || effect.vr() == null) {
            return 0.0D;
        }
        double min = effect.vr().first();
        double max = effect.vr().second();
        if (max <= min) {
            return 0.0D;
        }
        return Math.clamp((value - min) / (max - min), 0.0D, FUNC_NORM_MAX);
    }

    /**
     * 计算特效相关的线性项、功能类标准化二次项与功能类铰链项
     *
     * @param coef    全局回归系数
     * @param context 推理中间量
     * @return 特效项合计
     */
    private static double effectAdjust(Coef coef, PriceContext context) {
        double total = 0.0D;
        if (context.firstEffect() != null) {
            EffectEntry first = context.firstEffect();
            double norm = context.firstNorm();
            total += first.b1() + first.s1() * context.firstPct()
                    + first.sz() * norm + first.sz2() * norm * norm;
        }
        if (context.secondEffect() != null) {
            EffectEntry second = context.secondEffect();
            double norm = context.secondNorm();
            total += secondIntercept(second) + secondSlope(second) * context.secondPct()
                    + second.sz() * norm + second.sz2() * norm * norm;
        }
        if (isFunc(context.firstEffect())) {
            total += coef.v1p50() * Math.max(0.0D, context.firstPct() - 0.5D)
                    + coef.v1p80() * Math.max(0.0D, context.firstPct() - 0.8D)
                    + coef.v1p95() * Math.max(0.0D, context.firstPct() - 0.95D);
        }
        if (isFunc(context.secondEffect())) {
            total += coef.v2p50() * Math.max(0.0D, context.secondPct() - 0.5D)
                    + coef.v2p80() * Math.max(0.0D, context.secondPct() - 0.8D)
                    + coef.v2p95() * Math.max(0.0D, context.secondPct() - 0.95D);
        }
        return total;
    }

    /**
     * 取特效作为次特效时的截距，模型未提供时沿用主截距
     *
     * @param effect 特效模型
     * @return 截距
     */
    private static double secondIntercept(EffectEntry effect) {
        return effect.b2() == null ? effect.b1() : effect.b2();
    }

    /**
     * 取特效作为次特效时的斜率，模型未提供时沿用主斜率
     *
     * @param effect 特效模型
     * @return 斜率
     */
    private static double secondSlope(EffectEntry effect) {
        return effect.s2() == null ? effect.s1() : effect.s2();
    }

    /**
     * 判断特效是否为功能类
     *
     * @param effect 特效模型
     * @return 功能类返回 true
     */
    private static boolean isFunc(EffectEntry effect) {
        return effect != null && "func".equals(effect.cls());
    }

    /**
     * 计算档位台阶
     *
     * @param coef  全局回归系数
     * @param entry 命中的型号模型
     * @param tier  主特效档位
     * @return 档位台阶
     */
    private static double tierStep(Coef coef, ModelEntry entry, WeaponValuationTierEnum tier) {
        if (tier == ORANGE) {
            return coef.orap() + entry.or();
        }
        if (tier == RED) {
            return coef.redp() + entry.rd() + coef.redlift();
        }
        return 0.0D;
    }

    /**
     * 计算档位跃迁的平滑过渡项
     *
     * @param model   估值模型
     * @param entry   命中的型号模型
     * @param coef    全局回归系数
     * @param context 推理中间量
     * @return 平滑过渡项
     */
    private static double tierSmoothStep(WeaponValuationModel model, ModelEntry entry, Coef coef,
                                         PriceContext context) {
        BonusSlot primary = context.primary();
        if (!primary.hasType() || primary.value() <= 0) {
            return 0.0D;
        }
        List<DoublePair> table = model.effpct().get(primary.type());
        EffectEntry effect = model.effectsByName().get(primary.type());
        List<DoublePair> percentileTable = table;
        if (percentileTable == null && effect != null) {
            percentileTable = effect.p1();
        }
        if (percentileTable == null) {
            return 0.0D;
        }
        Double percentile = lastAtOrBelow(percentileTable, primary.value());
        if (percentile == null || percentile <= TIER_SMOOTH_START) {
            return 0.0D;
        }
        double weight = Math.min(1.0D, (percentile - TIER_SMOOTH_START) / TIER_SMOOTH_RANGE);
        if (primary.tier() == YELLOW) {
            return weight * (coef.orap() + entry.or());
        }
        if (primary.tier() == ORANGE) {
            return weight * (coef.redp() - coef.orap() + (entry.rd() - entry.or()) + coef.redlift());
        }
        return 0.0D;
    }

    /**
     * 计算双特效修正
     *
     * @param model   估值模型
     * @param coef    全局回归系数
     * @param context 推理中间量
     * @return 双特效修正
     */
    private static double dualAdjust(WeaponValuationModel model, Coef coef, PriceContext context) {
        if (!context.hasDual()) {
            return 0.0D;
        }
        double total = coef.dualp()
                + coef.dualp60() * Math.max(0.0D, context.panelPct() - 0.6D)
                + coef.dualp80() * Math.max(0.0D, context.panelPct() - 0.8D)
                + coef.dualp90() * Math.max(0.0D, context.panelPct() - 0.9D);
        if (context.primary().tier() == ORANGE) {
            total += coef.dualO();
        }
        if (context.primary().tier() == RED) {
            total += coef.dualR();
        }
        String pairKey = dictionaryPair(context.first().type(), context.second().type(), "+");
        return total + model.duals().getOrDefault(pairKey, 0.0D);
    }

    /**
     * 计算双输出特效修正
     *
     * @param model   估值模型
     * @param entry   命中的型号模型
     * @param coef    全局回归系数
     * @param context 推理中间量
     * @return 双输出特效修正
     */
    private static double dualOutputAdjust(WeaponValuationModel model, ModelEntry entry, Coef coef,
                                           PriceContext context) {
        if (!context.hasDual() || isFunc(context.firstEffect()) || isFunc(context.secondEffect())) {
            return 0.0D;
        }
        double total = coef.dout() + coef.doutp2() * context.panelPct() + entry.doValue();
        if (model.weakSet().contains(context.first().type())
                || model.weakSet().contains(context.second().type())) {
            total += coef.wpair();
        }
        if (context.panelPct() >= 0.9D && context.logTtkDelta() <= -0.2D) {
            total += coef.duallift();
        }
        return total;
    }

    /**
     * 单条 bonus 的档位槽
     *
     * @param type  特效类型，空串表示槽位缺失
     * @param value 特效数值
     * @param tier  依据特效区间反推的档位
     */
    private record BonusSlot(String type, int value, WeaponValuationTierEnum tier) {
        /**
         * 判断槽位是否有特效类型
         *
         * @return 有类型返回 true
         */
        boolean hasType() {
            return !type.isEmpty();
        }
    }

    /**
     * 对数价格的推理中间量
     *
     * @param panelPct     面板分位
     * @param panelDiff    面板分位差（命中分位减伤害分位）
     * @param logTtkDelta  TTK 对数差
     * @param primary      主特效槽
     * @param first        第一条 bonus 槽
     * @param second       第二条 bonus 槽
     * @param firstEffect  第一条 bonus 的特效模型
     * @param secondEffect 第二条 bonus 的特效模型
     * @param firstPct     第一条 bonus 的分位插值
     * @param secondPct    第二条 bonus 的分位插值
     * @param firstNorm    第一条功能类 bonus 的标准化数值
     * @param secondNorm   第二条功能类 bonus 的标准化数值
     */
    private record PriceContext(double panelPct, double panelDiff, double logTtkDelta, BonusSlot primary,
                                BonusSlot first, BonusSlot second, EffectEntry firstEffect, EffectEntry secondEffect,
                                double firstPct, double secondPct, double firstNorm, double secondNorm) {
        /**
         * 判断是否为双特效
         *
         * @return 双特效返回 true
         */
        boolean hasDual() {
            return first.hasType() && second.hasType();
        }
    }
}
