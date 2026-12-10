package pn.torn.goldeneye.torn.service.auction.valuation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.DoublePair;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.TtkEffectCoef;
import pn.torn.goldeneye.utils.JsonUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 武器估值模型加载器
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
@Slf4j
@Component
public class WeaponValuationModelLoader {
    /**
     * manifest 的 classpath 路径
     */
    private static final String MANIFEST_PATH = "auction/valuation/valuation-manifest.json";
    /**
     * 模型 JSON 所在的 classpath 目录
     */
    private static final String MODEL_DIR = "auction/valuation/";
    /**
     * 支持的模型结构版本
     */
    private static final int SUPPORTED_VERSION = 1;
    /**
     * 模型文件名白名单，防止 manifest 指向目录外的任意资源
     */
    private static final Pattern MODEL_FILE_PATTERN = Pattern.compile("^valuation-[A-Za-z0-9._-]+\\.json$");
    /**
     * 档位区间的固定键顺序，与 JS 版的区间判定顺序一致
     */
    private static final List<String> TIER_KEYS = List.of("red", "orange", "yellow");
    @Getter
    private final Optional<WeaponValuationModel> model;

    /**
     * 生产构造器，从当前类加载器的 classpath 一次性加载并发布深度不可变模型
     */
    @Autowired
    public WeaponValuationModelLoader() {
        this(WeaponValuationModelLoader.class.getClassLoader());
    }

    /**
     * 可注入 classpath 的构造器，供测试覆盖资源缺失与结构损坏场景
     *
     * @param classLoader 模型资源所在的 classpath 加载器
     */
    WeaponValuationModelLoader(ClassLoader classLoader) {
        this.model = load(classLoader);
    }

    /**
     * 加载并校验模型，失败时降级为空模型
     *
     * @param classLoader 模型资源所在的 classpath 加载器
     * @return 模型
     */
    private Optional<WeaponValuationModel> load(ClassLoader classLoader) {
        try {
            return Optional.of(loadRequired(classLoader));
        } catch (ModelRejectedException ex) {
            log.warn("武器估值模型校验失败[{}], 估值能力降级为不可用", ex.getReason());
            return Optional.empty();
        } catch (IOException | BizException ex) {
            log.warn("武器估值模型读取失败, 估值能力降级为不可用: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 按 manifest 指向加载模型文件
     *
     * @param classLoader 模型资源所在的 classpath 加载器
     * @return 校验后的不可变模型
     * @throws IOException 资源读取或 JSON 解析失败
     */
    private WeaponValuationModel loadRequired(ClassLoader classLoader) throws IOException {
        ManifestDTO manifest = readJson(classLoader, MANIFEST_PATH, ManifestDTO.class, "manifest-missing");
        String fileName = validateManifest(manifest);
        ModelFileDTO dto = readJson(classLoader, MODEL_DIR + fileName, ModelFileDTO.class, "model-missing");
        return build(dto);
    }

    /**
     * 读取并解析 classpath JSON
     *
     * @param classLoader   模型资源所在的 classpath 加载器
     * @param path          classpath 路径
     * @param type          反序列化目标类型
     * @param missingReason 资源缺失时使用的拒绝原因
     * @param <T>           反序列化目标类型
     * @return 反序列化结果
     * @throws IOException 资源读取或 JSON 解析失败
     */
    private <T> T readJson(ClassLoader classLoader, String path, Class<T> type, String missingReason)
            throws IOException {
        try (InputStream stream = classLoader.getResourceAsStream(path)) {
            if (stream == null) {
                throw new ModelRejectedException(missingReason);
            }
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return JsonUtils.jsonToObj(json, type);
        }
    }

    /**
     * 校验 manifest 并返回模型文件名
     *
     * @param manifest manifest 反序列化结果
     * @return 模型文件名
     */
    private String validateManifest(ManifestDTO manifest) {
        if (manifest == null || manifest.version() == null || manifest.file() == null) {
            throw invalid();
        }
        if (manifest.version() != SUPPORTED_VERSION) {
            throw new ModelRejectedException("unsupported-version");
        }
        if (!MODEL_FILE_PATTERN.matcher(manifest.file()).matches()) {
            throw invalid();
        }
        return manifest.file();
    }

    /**
     * 校验模型 JSON 并构建不可变模型
     *
     * @param dto 模型 JSON 反序列化结果
     * @return 不可变模型
     */
    private WeaponValuationModel build(ModelFileDTO dto) {
        if (dto == null || dto.version() == null) {
            throw invalid();
        }
        if (dto.version() != SUPPORTED_VERSION) {
            throw new ModelRejectedException("unsupported-version");
        }
        requireText(dto.baselineDate());
        requireText(dto.sourceHash());
        requireFinite(dto.weeks());
        WeaponValuationModel.TtkParams ttk = buildTtk(dto.ttk());
        return new WeaponValuationModel(dto.version(), dto.baselineDate(), dto.sourceHash(), dto.weeks(),
                buildCoef(dto.coef()), buildResid(dto.resid()), buildResidSeg(dto.residSeg()),
                buildFiniteMap(dto.duals()), buildWeak(dto.weak()), ttk,
                buildEffpct(dto.effpct()), buildModels(dto.models()),
                buildEffects(dto.effects(), ttk.eff()));
    }

    /**
     * 校验并构建全局回归系数
     *
     * @param dto 系数反序列化结果
     * @return 全局回归系数
     */
    private WeaponValuationModel.Coef buildCoef(CoefDTO dto) {
        if (dto == null) {
            throw invalid();
        }
        requireFinite(dto.b0(), dto.time(), dto.gu(), dto.pctl(), dto.pctl50(), dto.pctl80(), dto.pctl95(),
                dto.orap(), dto.redp(), dto.dualp(), dto.dualO(), dto.dualR(),
                dto.v1p50(), dto.v1p80(), dto.v1p95(), dto.v2p50(), dto.v2p80(), dto.v2p95());
        requireOptionalFinite(dto.pdiff(), dto.redlift(), dto.duallift(), dto.dualp60(), dto.dualp80(),
                dto.dualp90(), dto.dout(), dto.doutp2(), dto.wpair());
        return new WeaponValuationModel.Coef(dto.b0(), dto.time(), dto.gu(), copyPairs(dto.gh(), false),
                dto.pctl(), dto.pctl50(), dto.pctl80(), dto.pctl95(), optional(dto.pdiff()), dto.orap(), dto.redp(),
                optional(dto.redlift()), optional(dto.duallift()), dto.dualp(), optional(dto.dualp60()),
                optional(dto.dualp80()), optional(dto.dualp90()), dto.dualO(), dto.dualR(), optional(dto.dout()),
                optional(dto.doutp2()), optional(dto.wpair()), dto.v1p50(), dto.v1p80(), dto.v1p95(), dto.v2p50(),
                dto.v2p80(), dto.v2p95());
    }

    /**
     * 校验并构建残差分位
     *
     * @param dto 残差反序列化结果
     * @return 残差分位
     */
    private WeaponValuationModel.ResidQuantiles buildResid(ResidDTO dto) {
        if (dto == null) {
            throw invalid();
        }
        requireFinite(dto.p10(), dto.p25(), dto.p50(), dto.p75(), dto.p90());
        return new WeaponValuationModel.ResidQuantiles(dto.p10(), dto.p25(), dto.p50(), dto.p75(), dto.p90());
    }

    /**
     * 校验并构建按档位分组的残差表
     *
     * @param raw 残差分组反序列化结果
     * @return 残差分组表
     */
    private Map<String, WeaponValuationModel.ResidQuantiles> buildResidSeg(Map<String, ResidDTO> raw) {
        if (raw == null) {
            throw invalid();
        }
        Map<String, WeaponValuationModel.ResidQuantiles> result = HashMap.newHashMap(raw.size());
        for (Map.Entry<String, ResidDTO> entry : raw.entrySet()) {
            result.put(entry.getKey(), buildResid(entry.getValue()));
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建有限数值表
     *
     * @param raw 反序列化结果
     * @return 有限数值表
     */
    private Map<String, Double> buildFiniteMap(Map<String, Double> raw) {
        if (raw == null) {
            throw invalid();
        }
        Map<String, Double> result = HashMap.newHashMap(raw.size());
        for (Map.Entry<String, Double> entry : raw.entrySet()) {
            requireFinite(entry.getValue());
            result.put(entry.getKey(), entry.getValue());
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建弱搭档特效集合
     *
     * @param raw 弱搭档反序列化结果
     * @return 弱搭档特效集合
     */
    private Set<String> buildWeak(List<String> raw) {
        if (raw == null) {
            throw invalid();
        }
        Set<String> result = HashSet.newHashSet(raw.size());
        for (String item : raw) {
            requireText(item);
            result.add(item);
        }
        return Set.copyOf(result);
    }

    /**
     * 校验并构建 TTK 参数
     *
     * @param dto TTK 参数反序列化结果
     * @return TTK 参数
     */
    private WeaponValuationModel.TtkParams buildTtk(TtkDTO dto) {
        if (dto == null) {
            throw invalid();
        }
        requireFinite(dto.b0(), dto.dmg(), dto.acc(), dto.dmg2(), dto.acc2(), dto.dac());
        requireOptionalFinite(dto.e12(), dto.eo(), dto.er());
        return new WeaponValuationModel.TtkParams(dto.b0(), dto.dmg(), dto.acc(), dto.dmg2(), dto.acc2(),
                dto.dac(), optional(dto.e12()), optional(dto.eo()), optional(dto.er()),
                buildFiniteMap(dto.p12()), buildFiniteMap(dto.model()), buildEffTable(dto.eff()),
                buildOptionalPairMap(dto.specM()));
    }

    /**
     * 校验并构建可选的二元数值对表，缺失时返回空表
     *
     * @param raw 反序列化结果
     * @return 不可变二元数值对表
     */
    private Map<String, DoublePair> buildOptionalPairMap(Map<String, double[]> raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, DoublePair> result = HashMap.newHashMap(raw.size());
        for (Map.Entry<String, double[]> entry : raw.entrySet()) {
            double[] pair = entry.getValue();
            requirePair(pair);
            result.put(entry.getKey(), new DoublePair(pair[0], pair[1]));
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建特效修正表
     *
     * @param raw 特效修正反序列化结果
     * @return 特效修正表
     */
    private Map<String, TtkEffectCoef> buildEffTable(Map<String, double[]> raw) {
        if (raw == null) {
            throw invalid();
        }
        Map<String, TtkEffectCoef> result = HashMap.newHashMap(raw.size());
        for (Map.Entry<String, double[]> entry : raw.entrySet()) {
            double[] values = entry.getValue();
            if (values == null || values.length < 2) {
                throw invalid();
            }
            requireAllFinite(values);
            double c2 = values.length > 2 ? values[2] : 0.0D;
            double c3 = values.length > 3 ? values[3] : 0.0D;
            result.put(entry.getKey(), new TtkEffectCoef(values[0], values[1], c2, c3));
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建特效经验分位表
     *
     * @param raw 特效分位反序列化结果
     * @return 特效经验分位表
     */
    private Map<String, List<DoublePair>> buildEffpct(Map<String, List<double[]>> raw) {
        if (raw == null) {
            throw invalid();
        }
        Map<String, List<DoublePair>> result = HashMap.newHashMap(raw.size());
        for (Map.Entry<String, List<double[]>> entry : raw.entrySet()) {
            result.put(entry.getKey(), copyPairs(entry.getValue(), true));
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建型号表
     *
     * @param raw 型号反序列化结果
     * @return 型号表
     */
    private Map<String, WeaponValuationModel.ModelEntry> buildModels(List<ModelDTO> raw) {
        if (raw == null || raw.isEmpty()) {
            throw invalid();
        }
        Map<String, WeaponValuationModel.ModelEntry> result = HashMap.newHashMap(raw.size());
        for (ModelDTO dto : raw) {
            WeaponValuationModel.ModelEntry entry = buildModel(dto);
            result.put(entry.name(), entry);
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建单型号模型
     *
     * @param dto 型号反序列化结果
     * @return 单型号模型
     */
    private WeaponValuationModel.ModelEntry buildModel(ModelDTO dto) {
        if (dto == null) {
            throw invalid();
        }
        requireText(dto.name());
        requireFinite(dto.alpha(), dto.or(), dto.rd(), dto.u(), dto.doValue(), dto.ttkM());
        if (dto.ttkM() <= 0) {
            throw invalid();
        }
        return new WeaponValuationModel.ModelEntry(dto.name(), dto.alpha(), dto.or(), dto.rd(), dto.u(),
                dto.doValue(), dto.ttkM(), copyPairs(dto.h(), false), buildFiniteMap(dto.ef()),
                copyPairs(dto.dmP(), true), copyPairs(dto.acP(), true));
    }

    /**
     * 校验并构建特效表，同时要求每个特效都有 TTK 修正参数
     *
     * @param raw    特效反序列化结果
     * @param ttkEff TTK 特效修正表
     * @return 特效表
     */
    private Map<String, WeaponValuationModel.EffectEntry> buildEffects(List<EffectDTO> raw,
                                                                       Map<String, TtkEffectCoef> ttkEff) {
        if (raw == null || raw.isEmpty()) {
            throw invalid();
        }
        Map<String, WeaponValuationModel.EffectEntry> result = HashMap.newHashMap(raw.size());
        for (EffectDTO dto : raw) {
            WeaponValuationModel.EffectEntry entry = buildEffect(dto);
            if (!ttkEff.containsKey(entry.name())) {
                throw invalid();
            }
            result.put(entry.name(), entry);
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并构建单特效模型
     *
     * @param dto 特效反序列化结果
     * @return 单特效模型
     */
    private WeaponValuationModel.EffectEntry buildEffect(EffectDTO dto) {
        if (dto == null) {
            throw invalid();
        }
        requireText(dto.name());
        if (!"func".equals(dto.cls()) && !"out".equals(dto.cls())) {
            throw invalid();
        }
        requireFinite(dto.b1(), dto.s1());
        requireOptionalFinite(dto.b2(), dto.s2(), dto.sz(), dto.sz2(), dto.fa());
        DoublePair vr = null;
        if (dto.vr() != null) {
            requirePair(dto.vr());
            vr = new DoublePair(dto.vr()[0], dto.vr()[1]);
        }
        return new WeaponValuationModel.EffectEntry(dto.name(), dto.cls(), buildTiers(dto.tiers()),
                dto.b1(), dto.s1(), dto.b2(), dto.s2(), copyPairs(dto.p1(), true),
                dto.p2() == null ? List.of() : copyPairs(dto.p2(), true),
                optional(dto.sz()), optional(dto.sz2()), vr, optional(dto.fa()));
    }

    /**
     * 校验并构建档位区间表，未知档位键按 JS 口径忽略
     *
     * @param raw 档位区间反序列化结果
     * @return 档位区间表
     */
    private Map<String, DoublePair> buildTiers(Map<String, double[]> raw) {
        if (raw == null) {
            return Map.of();
        }
        Map<String, DoublePair> result = HashMap.newHashMap(raw.size());
        for (String key : TIER_KEYS) {
            double[] range = raw.get(key);
            if (range == null) {
                continue;
            }
            requirePair(range);
            result.put(key, new DoublePair(range[0], range[1]));
        }
        return Map.copyOf(result);
    }

    /**
     * 校验并转换为不可变二元点列表
     *
     * @param raw      分位表反序列化结果
     * @param nonEmpty 是否要求非空
     * @return 不可变二元点列表
     */
    private List<DoublePair> copyPairs(List<double[]> raw, boolean nonEmpty) {
        if (raw == null || (nonEmpty && raw.isEmpty())) {
            throw invalid();
        }
        List<DoublePair> result = new ArrayList<>(raw.size());
        for (double[] pair : raw) {
            requirePair(pair);
            result.add(new DoublePair(pair[0], pair[1]));
        }
        return List.copyOf(result);
    }

    /**
     * 校验"数值对"
     *
     * @param pair 待校验的数值对
     */
    private static void requirePair(double[] pair) {
        if (pair == null || pair.length != 2) {
            throw invalid();
        }
        requireAllFinite(pair);
    }

    /**
     * 校验数值数组中每个元素都有限
     *
     * @param values 待校验的数值数组
     */
    private static void requireAllFinite(double[] values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                throw invalid();
            }
        }
    }

    /**
     * 校验文本非空
     *
     * @param value 待校验的文本
     */
    private static void requireText(String value) {
        if (value == null || value.isEmpty()) {
            throw invalid();
        }
    }

    /**
     * 校验数值非空且有限
     *
     * @param values 待校验的数值
     */
    private static void requireFinite(Double... values) {
        for (Double value : values) {
            if (value == null || !Double.isFinite(value)) {
                throw invalid();
            }
        }
    }

    /**
     * 校验数值为空或有限
     *
     * @param values 待校验的数值
     */
    private static void requireOptionalFinite(Double... values) {
        for (Double value : values) {
            if (value != null && !Double.isFinite(value)) {
                throw invalid();
            }
        }
    }

    /**
     * 可空数值转双精度浮点，null 按原实现的 {@code || 0} 口径取 0
     *
     * @param value 可空数值
     * @return 双精度浮点
     */
    private static double optional(Double value) {
        return value == null ? 0.0D : value;
    }

    /**
     * 构造结构非法信号
     *
     * @return 结构非法信号
     */
    private static ModelRejectedException invalid() {
        return new ModelRejectedException("invalid-format");
    }

    /**
     * 模型加载被拒绝的内部信号异常，只用于在加载链路内传递拒绝原因
     */
    private static final class ModelRejectedException extends RuntimeException {
        private final String reason;

        /**
         * 构造拒绝信号
         *
         * @param reason 拒绝原因
         */
        private ModelRejectedException(String reason) {
            super(reason, null, false, false);
            this.reason = reason;
        }

        /**
         * 获取拒绝原因
         *
         * @return 拒绝原因
         */
        private String getReason() {
            return reason;
        }
    }

    /**
     * manifest 反序列化载体
     *
     * @param version 模型结构版本
     * @param file    模型文件名
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ManifestDTO(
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
    private record ModelFileDTO(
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
     * @param b0       对数价格截距
     * @param time     时间项系数
     * @param gu       TTK 对数差总体系数
     * @param gh       TTK 对数差铰链项表
     * @param pctl     面板分位线性项系数
     * @param pctl50   面板分位 0.5 铰链项系数
     * @param pctl80   面板分位 0.8 铰链项系数
     * @param pctl95   面板分位 0.95 铰链项系数
     * @param pdiff    面板分位差全局系数
     * @param orap     Orange 档位台阶
     * @param redp     Red 档位台阶
     * @param redlift  Red 档位抬升项
     * @param duallift 双特效抬升项
     * @param dualp    双特效基础修正
     * @param dualp60  双特效 0.6 铰链项
     * @param dualp80  双特效 0.8 铰链项
     * @param dualp90  双特效 0.9 铰链项
     * @param dualO    双特效 Orange 档位修正
     * @param dualR    双特效 Red 档位修正
     * @param dout     双输出特效基础修正
     * @param doutp2   双输出特效面板系数
     * @param wpair    弱搭档惩罚
     * @param v1p50    主特效功能类 0.5 铰链项系数
     * @param v1p80    主特效功能类 0.8 铰链项系数
     * @param v1p95    主特效功能类 0.95 铰链项系数
     * @param v2p50    次特效功能类 0.5 铰链项系数
     * @param v2p80    次特效功能类 0.8 铰链项系数
     * @param v2p95    次特效功能类 0.95 铰链项系数
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record CoefDTO(
            Double b0,
            Double time,
            Double gu,
            List<double[]> gh,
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
    private record ResidDTO(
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
    private record TtkDTO(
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
    private record ModelDTO(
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
     * @param vr    功能类特效标准化区间
     * @param fa    特效与面板分位差交互系数
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EffectDTO(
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
            double[] vr,
            Double fa) {
    }
}
