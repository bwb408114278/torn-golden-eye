package pn.torn.goldeneye.torn.model.torn.auction.valuation;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 武器估值模型（不可变推理载体）
 *
 * @param version       模型结构版本，当前只支持 1
 * @param baselineDate  训练基线日期，参考价隐含该时点价位水平
 * @param sourceHash    源模型文件 hash，用于追溯模型版本
 * @param weeks         训练期周数，参与价格模型的时间项
 * @param coef          全局回归系数
 * @param resid         全局残差分位，作为分组残差缺失时的兜底
 * @param residSeg      按主特效档位与是否双特效分组的残差分位
 * @param duals         双特效组合的额外修正表，键为按字典序拼接的 "A+B"
 * @param weakSet       弱搭档特效集合，命中时叠加双输出特效惩罚
 * @param ttk           TTK 代理式参数
 * @param effpct        特效数值的经验分位表，键为特效名
 * @param modelsByName  型号表，键为型号名
 * @param effectsByName 特效表，键为特效名
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
public record WeaponValuationModel(
        int version,
        String baselineDate,
        String sourceHash,
        double weeks,
        Coef coef,
        ResidQuantiles resid,
        Map<String, ResidQuantiles> residSeg,
        Map<String, Double> duals,
        Set<String> weakSet,
        TtkParams ttk,
        Map<String, List<DoublePair>> effpct,
        Map<String, ModelEntry> modelsByName,
        Map<String, EffectEntry> effectsByName) {

    /**
     * 不可变二元数值对（用于分位点、铰链点与档位区间，消除可变数组共享风险）。
     *
     * @param first  第一个数值（横坐标/拐点/下界）
     * @param second 第二个数值（分位/系数/上界）
     */
    public record DoublePair(
            double first,
            double second) {
    }

    /**
     * 不可变 TTK 特效修正系数（常数项、一次项、二次项、白板对数项）。
     *
     * @param c0 常数项
     * @param c1 一次项系数
     * @param c2 二次项系数（模型缺失时为 0）
     * @param c3 白板对数 TTK 交互项系数（模型缺失时为 0）
     */
    public record TtkEffectCoef(
            double c0,
            double c1,
            double c2,
            double c3) {
    }

    /**
     * 全局回归系数
     *
     * <p>gh 为 TTK 相对基准对数差的铰链项表，每项形如 {@code [拐点, 系数]}；
     * 其余字段为面板、档位、双特效与功能类特效的线性项系数。</p>
     *
     * @param b0        对数价格截距
     * @param time      训练期周数系数
     * @param gu        TTK 对数差的总体系数
     * @param gh        TTK 对数差的铰链项表
     * @param dualH     双特效 TTK 对数差的额外铰链项表
     * @param funcNoTtk 纯功能特效是否跳过 TTK 价格项（并限制单输出深水区铰链）
     * @param pctl      面板分位线性项系数
     * @param pctl50    面板分位超过 0.5 的铰链项系数
     * @param pctl80    面板分位超过 0.8 的铰链项系数
     * @param pctl95    面板分位超过 0.95 的铰链项系数
     * @param pdiff     命中分位与伤害分位差值的全局系数
     * @param orap      Orange 档位台阶
     * @param redp      Red 档位台阶
     * @param redlift   Red 档位的额外抬升项
     * @param duallift  双特效在高面板且 TTK 明显偏低时的抬升项
     * @param dualp     双特效基础修正
     * @param dualp60   双特效面板分位超过 0.6 的铰链项
     * @param dualp80   双特效面板分位超过 0.8 的铰链项
     * @param dualp90   双特效面板分位超过 0.9 的铰链项
     * @param dualO     双特效且主档位为 Orange 的修正
     * @param dualR     双特效且主档位为 Red 的修正
     * @param dout      双输出特效基础修正
     * @param doutp2    双输出特效的面板分位系数
     * @param wpair     弱搭档特效的额外惩罚
     * @param v1p50     主特效为功能类且分位超过 0.5 的铰链项系数
     * @param v1p80     主特效为功能类且分位超过 0.8 的铰链项系数
     * @param v1p95     主特效为功能类且分位超过 0.95 的铰链项系数
     * @param v2p50     次特效为功能类且分位超过 0.5 的铰链项系数
     * @param v2p80     次特效为功能类且分位超过 0.8 的铰链项系数
     * @param v2p95     次特效为功能类且分位超过 0.95 的铰链项系数
     */
    public record Coef(
            double b0,
            double time,
            double gu,
            List<DoublePair> gh,
            List<DoublePair> dualH,
            boolean funcNoTtk,
            double pctl,
            double pctl50,
            double pctl80,
            double pctl95,
            double pdiff,
            double orap,
            double redp,
            double redlift,
            double duallift,
            double dualp,
            double dualp60,
            double dualp80,
            double dualp90,
            double dualO,
            double dualR,
            double dout,
            double doutp2,
            double wpair,
            double v1p50,
            double v1p80,
            double v1p95,
            double v2p50,
            double v2p80,
            double v2p95) {
    }

    /**
     * 对数价格残差分位
     *
     * @param p10 10% 分位
     * @param p25 25% 分位
     * @param p50 50% 分位
     * @param p75 75% 分位
     * @param p90 90% 分位
     */
    public record ResidQuantiles(
            double p10,
            double p25,
            double p50,
            double p75,
            double p90) {
    }

    /**
     * TTK 代理式参数
     *
     * <p>白板对数 TTK 为面板二项式，含特效对数 TTK 在此基础上叠加特效项、
     * 双特效交互项与档位计数项</p>
     *
     * @param b0    对数 TTK 截距
     * @param dmg   伤害线性项系数
     * @param acc   命中线性项系数
     * @param dmg2  伤害平方项系数
     * @param acc2  命中平方项系数
     * @param dac   伤害与命中的交互项系数
     * @param e12   双特效交互项系数
     * @param eo    Orange 档位计数项系数
     * @param er    Red 档位计数项系数
     * @param p12   双特效配对修正表，键为按字典序拼接的 "A|B"
     * @param model 型号截距表，键为型号名
     * @param eff   特效修正表，值为 {@code [常数项, 一次项, 二次项, 白板对数项]}
     * @param specM Specialist 特效分型号修正表，键为型号名，值为 {@code [常数项, 一次项]}
     */
    public record TtkParams(
            double b0,
            double dmg,
            double acc,
            double dmg2,
            double acc2,
            double dac,
            double e12,
            double eo,
            double er,
            Map<String, Double> p12,
            Map<String, Double> model,
            Map<String, TtkEffectCoef> eff,
            Map<String, DoublePair> specM) {
    }

    /**
     * 单型号模型
     *
     * @param name    型号名，与拍卖条目的 name 精确匹配
     * @param alpha   型号截距
     * @param or      Orange 档位在该型号上的修正
     * @param rd      Red 档位在该型号上的修正
     * @param doValue 双输出特效在该型号上的修正
     * @param u       TTK 对数差在该型号上的系数
     * @param ttkM    该型号的白板基准 TTK 中位数
     * @param h       该型号的 TTK 对数差铰链项表
     * @param ef      该型号下主特效名称对应的固定修正
     * @param dmP     伤害分位表，每项形如 {@code [面板值, 分位]}
     * @param acP     命中分位表，每项形如 {@code [面板值, 分位]}
     */
    public record ModelEntry(
            String name,
            double alpha,
            double or,
            double rd,
            double u,
            double doValue,
            double ttkM,
            List<DoublePair> h,
            Map<String, Double> ef,
            List<DoublePair> dmP,
            List<DoublePair> acP) {
    }

    /**
     * 单特效模型
     *
     * @param name  特效名，与 bonus 的 type 精确匹配
     * @param cls   特效分类，func 为功能类、out 为输出类
     * @param tiers 档位区间表，键为 red、orange、yellow，值为 {@code [下界, 上界]}
     * @param b1    特效作为主特效（第一条 bonus）时的截距
     * @param s1    特效作为主特效时的分位斜率
     * @param b2    特效作为次特效（第二条 bonus）时的截距，null 表示沿用 b1
     * @param s2    特效作为次特效时的分位斜率，null 表示沿用 s1
     * @param p1    特效数值的分位表，作为主特效或唯一特效时使用
     * @param p2    特效数值的分位表，作为次特效时优先使用，空表表示沿用 p1
     * @param sz    功能类特效标准化数值一次项系数
     * @param sz2   功能类特效标准化数值二次项系数
     * @param sz3   功能类特效标准化数值超过 0.5 后的二次项系数
     * @param vr    功能类特效标准化区间 {@code [下界, 上界]}，无区间时为 null
     * @param fa    特效与面板分位差（命中分位减伤害分位）的交互系数
     */
    public record EffectEntry(
            String name,
            String cls,
            Map<String, DoublePair> tiers,
            double b1,
            double s1,
            Double b2,
            Double s2,
            List<DoublePair> p1,
            List<DoublePair> p2,
            double sz,
            double sz2,
            double sz3,
            DoublePair vr,
            double fa) {
    }
}
