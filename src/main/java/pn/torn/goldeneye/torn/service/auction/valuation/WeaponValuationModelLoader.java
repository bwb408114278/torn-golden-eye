package pn.torn.goldeneye.torn.service.auction.valuation;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.cache.DataCacheManager;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.DoublePair;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel.TtkEffectCoef;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationModelDTO.*;
import pn.torn.goldeneye.utils.JsonUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 武器估值模型加载器
 *
 * <p>优先从外部挂载目录读取 {@code valuation-manifest.json} 与对应模型文件，未配置或外部文件不存在时自动回退至
 * classpath 内置模型；实现 {@link DataCacheManager}，支持通过 {@code g#刷新缓存} 无锁原子热切换纯参数模型。</p>
 *
 * @author Bai
 * @version 1.9.11
 * @since 2026.12.08
 */
@Slf4j
@Component
public class WeaponValuationModelLoader implements DataCacheManager {
    /**
     * manifest 文件名
     */
    private static final String MANIFEST_FILE_NAME = "valuation-manifest.json";
    /**
     * 模型 JSON 所在的 classpath 目录
     */
    private static final String MODEL_DIR = "auction/valuation/";
    /**
     * manifest 的 classpath 路径
     */
    private static final String MANIFEST_PATH = MODEL_DIR + MANIFEST_FILE_NAME;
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

    private final ClassLoader classLoader;
    private final Path externalDir;
    private final AtomicReference<Optional<WeaponValuationModel>> modelRef = new AtomicReference<>(Optional.empty());

    /**
     * 生产构造器，优先从外部挂载目录加载模型并回退 classpath 内置模型
     *
     * @param projectProperty 项目属性配置
     */
    @Autowired
    public WeaponValuationModelLoader(ProjectProperty projectProperty) {
        this(WeaponValuationModelLoader.class.getClassLoader(), resolveExternalDir(projectProperty));
    }

    /**
     * 仅从 classpath 加载的无参构造器，供无外部目录场景与单测复用
     */
    public WeaponValuationModelLoader() {
        this(WeaponValuationModelLoader.class.getClassLoader(), null);
    }

    /**
     * 可注入 classpath 的构造器，供测试覆盖资源缺失与结构损坏场景
     *
     * @param classLoader 模型资源所在的 classpath 加载器
     */
    WeaponValuationModelLoader(ClassLoader classLoader) {
        this(classLoader, null);
    }

    /**
     * 可同时注入 classpath 与外部目录的构造器，供热加载与外部覆盖单测使用
     *
     * @param classLoader 模型资源所在的 classpath 加载器
     * @param externalDir 外部模型目录，可为 null
     */
    WeaponValuationModelLoader(ClassLoader classLoader, Path externalDir) {
        this.classLoader = classLoader;
        this.externalDir = externalDir;
        reloadModel(false);
    }

    /**
     * 获取当前生效的深度不可变武器估值模型
     *
     * @return 当前模型，不可用时返回空
     */
    public Optional<WeaponValuationModel> getModel() {
        return modelRef.get();
    }

    @Override
    public void warmUpCache() {
        if (modelRef.get().isEmpty()) {
            reloadModel(false);
        }
    }

    @Override
    public void refreshCache() {
        reloadModel(true);
    }

    /**
     * 解析配置中的外部模型目录路径
     *
     * @param projectProperty 项目属性配置
     * @return 外部目录路径，未配置时返回 null
     */
    private static Path resolveExternalDir(ProjectProperty projectProperty) {
        if (projectProperty == null || !StringUtils.hasText(projectProperty.getValuationDir())) {
            return null;
        }
        return Path.of(projectProperty.getValuationDir().trim());
    }

    /**
     * 按“外部目录优先、classpath 兜底”策略重新加载模型；热刷新失败时保留当前有效模型
     *
     * @param keepExistingOnFailure true 表示刷新场景，外部加载失败时保留旧模型不降级
     */
    private void reloadModel(boolean keepExistingOnFailure) {
        if (hasExternalManifest()) {
            Optional<WeaponValuationModel> external = loadFromExternal();
            if (external.isPresent()) {
                modelRef.set(external);
                return;
            }
            if (keepExistingOnFailure && modelRef.get().isPresent()) {
                log.warn("外部目录武器估值模型刷新失败，继续保留当前内存模型[sourceHash={}]",
                        modelRef.get().orElseThrow().sourceHash());
                return;
            }
            log.warn("外部目录武器估值模型加载失败，尝试回退内置 classpath 模型");
        }
        Optional<WeaponValuationModel> bundled = loadFromClasspath();
        if (bundled.isPresent() || !keepExistingOnFailure) {
            modelRef.set(bundled);
        }
    }

    /**
     * 判断外部模型目录中是否存在 manifest 文件
     *
     * @return 存在常规 manifest 文件时返回 true
     */
    private boolean hasExternalManifest() {
        return externalDir != null && Files.isRegularFile(externalDir.resolve(MANIFEST_FILE_NAME));
    }

    /**
     * 从外部挂载目录加载并校验模型
     *
     * @return 加载成功返回模型，失败返回空
     */
    private Optional<WeaponValuationModel> loadFromExternal() {
        try {
            Path normalizedDir = externalDir.toAbsolutePath().normalize();
            ManifestDTO manifest = readExternalJson(normalizedDir, MANIFEST_FILE_NAME, ManifestDTO.class,
                    "manifest-missing");
            String fileName = validateManifest(manifest);
            ModelFileDTO dto = readExternalJson(normalizedDir, fileName, ModelFileDTO.class, "model-missing");
            WeaponValuationModel loaded = build(dto);
            log.info("武器估值模型已从外部目录加载[file={}, baselineDate={}, sourceHash={}]",
                    fileName, loaded.baselineDate(), loaded.sourceHash());
            return Optional.of(loaded);
        } catch (ModelRejectedException ex) {
            log.warn("外部武器估值模型校验失败[{}]", ex.getReason());
            return Optional.empty();
        } catch (IOException | BizException ex) {
            log.warn("外部武器估值模型读取失败: {}", extractErrorMessage(ex));
            return Optional.empty();
        }
    }

    /**
     * 从 classpath 内置资源加载并校验模型，失败时降级为空模型
     *
     * @return 模型
     */
    private Optional<WeaponValuationModel> loadFromClasspath() {
        try {
            ManifestDTO manifest = readClasspathJson(MANIFEST_PATH, ManifestDTO.class, "manifest-missing");
            String fileName = validateManifest(manifest);
            ModelFileDTO dto = readClasspathJson(MODEL_DIR + fileName, ModelFileDTO.class, "model-missing");
            WeaponValuationModel loaded = build(dto);
            log.info("武器估值模型已从内置资源加载[file={}, baselineDate={}, sourceHash={}]",
                    fileName, loaded.baselineDate(), loaded.sourceHash());
            return Optional.of(loaded);
        } catch (ModelRejectedException ex) {
            log.warn("武器估值模型校验失败[{}], 估值能力降级为不可用", ex.getReason());
            return Optional.empty();
        } catch (IOException | BizException ex) {
            log.warn("武器估值模型读取失败, 估值能力降级为不可用: {}", extractErrorMessage(ex));
            return Optional.empty();
        }
    }

    /**
     * 读取并解析外部目录中的 JSON 文件（带目录边界校验）
     *
     * @param normalizedDir 已规范化的外部目录
     * @param fileName      目标文件名
     * @param type          反序列化目标类型
     * @param missingReason 资源缺失时使用的拒绝原因
     * @param <T>           反序列化目标类型
     * @return 反序列化结果
     * @throws IOException 资源读取或 JSON 解析失败
     */
    private <T> T readExternalJson(Path normalizedDir, String fileName, Class<T> type, String missingReason)
            throws IOException {
        Path target = normalizedDir.resolve(fileName).normalize();
        if (!target.startsWith(normalizedDir)) {
            throw invalid();
        }
        if (!Files.isRegularFile(target)) {
            throw new ModelRejectedException(missingReason);
        }
        String json = Files.readString(target, StandardCharsets.UTF_8);
        return JsonUtils.jsonToObj(json, type);
    }

    /**
     * 读取并解析 classpath JSON
     *
     * @param path          classpath 路径
     * @param type          反序列化目标类型
     * @param missingReason 资源缺失时使用的拒绝原因
     * @param <T>           反序列化目标类型
     * @return 反序列化结果
     * @throws IOException 资源读取或 JSON 解析失败
     */
    private <T> T readClasspathJson(String path, Class<T> type, String missingReason) throws IOException {
        try (InputStream stream = classLoader.getResourceAsStream(path)) {
            if (stream == null) {
                throw new ModelRejectedException(missingReason);
            }
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return JsonUtils.jsonToObj(json, type);
        }
    }

    /**
     * 提取可读错误消息（兼容 {@link BizException} 自定义 msg 字段）
     *
     * @param ex 异常对象
     * @return 错误消息
     */
    private static String extractErrorMessage(Exception ex) {
        if (ex instanceof BizException bizException) {
            return bizException.getMsg();
        }
        return ex.getMessage();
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
        List<DoublePair> dualH = dto.dualH() == null ? List.of() : copyPairs(dto.dualH(), false);
        boolean funcNoTtk = Boolean.TRUE.equals(dto.funcNoTtk());
        return new WeaponValuationModel.Coef(dto.b0(), dto.time(), dto.gu(), copyPairs(dto.gh(), false),
                dualH, funcNoTtk, dto.pctl(), dto.pctl50(), dto.pctl80(), dto.pctl95(), optional(dto.pdiff()),
                dto.orap(), dto.redp(), optional(dto.redlift()), optional(dto.duallift()), dto.dualp(),
                optional(dto.dualp60()), optional(dto.dualp80()), optional(dto.dualp90()), dto.dualO(), dto.dualR(),
                optional(dto.dout()), optional(dto.doutp2()), optional(dto.wpair()), dto.v1p50(), dto.v1p80(),
                dto.v1p95(), dto.v2p50(), dto.v2p80(), dto.v2p95());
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
        requireOptionalFinite(dto.b2(), dto.s2(), dto.sz(), dto.sz2(), dto.sz3(), dto.fa());
        DoublePair vr = null;
        if (dto.vr() != null) {
            requirePair(dto.vr());
            vr = new DoublePair(dto.vr()[0], dto.vr()[1]);
        }
        return new WeaponValuationModel.EffectEntry(dto.name(), dto.cls(), buildTiers(dto.tiers()),
                dto.b1(), dto.s1(), dto.b2(), dto.s2(), copyPairs(dto.p1(), true),
                dto.p2() == null ? List.of() : copyPairs(dto.p2(), true),
                optional(dto.sz()), optional(dto.sz2()), optional(dto.sz3()), vr, optional(dto.fa()));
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
}
