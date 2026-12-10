package pn.torn.goldeneye.torn.service.auction.valuation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 武器估值模型 JSON 反序列化载体集合（包级可见，专供 {@link WeaponValuationModelLoader} 使用）
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.10
 */
@NoArgsConstructor(access = AccessLevel.NONE)
final class WeaponValuationModelDTO {

    /**
     * manifest 反序列化载体
     *
     * @param version 模型结构版本
     * @param file    模型文件名
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ManifestDTO(
            Integer version,
            String file) {
    }

    /**
     * 模型文件反序列化载体
     *
     * @param version      模型结构版本
     * @param baselineDate 训练基线日期
     * @param sourceHash   源模型 hash
     * @param weeks        训练期周数
     * @param coef         全局回归系数
     * @param resid        全局残差
     * @param residSeg     分组残差
     * @param duals        双特效修正表
     * @param weak         弱搭档清单
     * @param ttk          TTK 参数
     * @param effpct       特效经验分位表
     * @param models       型号表
     * @param effects      特效表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelFileDTO(
            Integer version,
            String baselineDate,
            String sourceHash,
            Double weeks,
            CoefDTO coef,
            ResidDTO resid,
            Map<String, ResidDTO> residSeg,
            Map<String, Double> duals,
            List<String> weak,
            TtkDTO ttk,
            Map<String, List<double[]>> effpct,
            List<ModelDTO> models,
            List<EffectDTO> effects) {
    }

    /**
     * 全局回归系数反序列化载体
     *
     * @param b0        对数价格截距
     * @param time      时间项系数
     * @param gu        TTK 对数差总体系数
     * @param gh        TTK 对数差铰链项表
     * @param dualH     双特效 TTK 对数差铰链项表
     * @param funcNoTtk 纯功能特效是否跳过 TTK 价格项
     * @param pctl      面板分位线性项系数
     * @param pctl50    面板分位 0.5 铰链项系数
     * @param pctl80    面板分位 0.8 铰链项系数
     * @param pctl95    面板分位 0.95 铰链项系数
     * @param pdiff     面板分位差全局系数
     * @param orap      Orange 档位台阶
     * @param redp      Red 档位台阶
     * @param redlift   Red 档位抬升项
     * @param duallift  双特效抬升项
     * @param dualp     双特效基础修正
     * @param dualp60   双特效 0.6 铰链项
     * @param dualp80   双特效 0.8 铰链项
     * @param dualp90   双特效 0.9 铰链项
     * @param dualO     双特效 Orange 档位修正
     * @param dualR     双特效 Red 档位修正
     * @param dout      双输出特效基础修正
     * @param doutp2    双输出特效面板系数
     * @param wpair     弱搭档惩罚
     * @param v1p50     主特效功能类 0.5 铰链项系数
     * @param v1p80     主特效功能类 0.8 铰链项系数
     * @param v1p95     主特效功能类 0.95 铰链项系数
     * @param v2p50     次特效功能类 0.5 铰链项系数
     * @param v2p80     次特效功能类 0.8 铰链项系数
     * @param v2p95     次特效功能类 0.95 铰链项系数
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record CoefDTO(
            Double b0,
            Double time,
            Double gu,
            List<double[]> gh,
            List<double[]> dualH,
            Boolean funcNoTtk,
            Double pctl,
            Double pctl50,
            Double pctl80,
            Double pctl95,
            Double pdiff,
            Double orap,
            Double redp,
            Double redlift,
            Double duallift,
            Double dualp,
            Double dualp60,
            Double dualp80,
            Double dualp90,
            Double dualO,
            Double dualR,
            Double dout,
            Double doutp2,
            Double wpair,
            Double v1p50,
            Double v1p80,
            Double v1p95,
            Double v2p50,
            Double v2p80,
            Double v2p95) {
    }

    /**
     * 残差分位反序列化载体
     *
     * @param p10 10% 分位
     * @param p25 25% 分位
     * @param p50 50% 分位
     * @param p75 75% 分位
     * @param p90 90% 分位
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ResidDTO(
            Double p10,
            Double p25,
            Double p50,
            Double p75,
            Double p90) {
    }

    /**
     * TTK 参数反序列化载体
     *
     * @param b0    对数 TTK 截距
     * @param dmg   伤害线性项系数
     * @param acc   命中线性项系数
     * @param dmg2  伤害平方项系数
     * @param acc2  命中平方项系数
     * @param dac   伤害命中交互项系数
     * @param e12   双特效交互项系数
     * @param eo    Orange 计数项系数
     * @param er    Red 计数项系数
     * @param p12   双特效配对修正表
     * @param model 型号截距表
     * @param eff   特效修正表
     * @param specM Specialist 分型号修正表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record TtkDTO(
            Double b0,
            Double dmg,
            Double acc,
            Double dmg2,
            Double acc2,
            Double dac,
            Double e12,
            Double eo,
            Double er,
            Map<String, Double> p12,
            Map<String, Double> model,
            Map<String, double[]> eff,
            Map<String, double[]> specM) {
    }

    /**
     * 单型号反序列化载体
     *
     * @param name    型号名
     * @param alpha   型号截距
     * @param or      Orange 档位修正
     * @param rd      Red 档位修正
     * @param u       TTK 对数差系数
     * @param doValue 双输出特效修正，JSON 键为 Java 保留字 do
     * @param ttkM    白板基准 TTK
     * @param h       TTK 对数差铰链项表
     * @param ef      主特效固定修正表
     * @param dmP     伤害分位表
     * @param acP     命中分位表
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelDTO(
            String name,
            Double alpha,
            Double or,
            Double rd,
            Double u,
            @JsonProperty("do") Double doValue,
            Double ttkM,
            List<double[]> h,
            Map<String, Double> ef,
            List<double[]> dmP,
            List<double[]> acP) {
    }

    /**
     * 单特效反序列化载体
     *
     * @param name  特效名
     * @param cls   特效分类
     * @param tiers 档位区间表
     * @param b1    主特效截距
     * @param s1    主特效斜率
     * @param b2    次特效截距
     * @param s2    次特效斜率
     * @param p1    主特效分位表
     * @param p2    次特效分位表
     * @param sz    功能类特效标准化一次项系数
     * @param sz2   功能类特效标准化二次项系数
     * @param sz3   功能类特效标准化超过 0.5 后的二次项系数
     * @param vr    功能类特效标准化区间
     * @param fa    特效与面板分位差交互系数
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record EffectDTO(
            String name,
            String cls,
            Map<String, double[]> tiers,
            Double b1,
            Double s1,
            Double b2,
            Double s2,
            List<double[]> p1,
            List<double[]> p2,
            Double sz,
            Double sz2,
            Double sz3,
            double[] vr,
            Double fa) {
    }
}
