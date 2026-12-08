package pn.torn.goldeneye.torn.service.auction.valuation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 武器估值模型加载器降级测试
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@DisplayName("武器估值模型加载器降级测试")
class WeaponValuationModelLoaderTest {
    /**
     * manifest 的 classpath 键
     */
    private static final String MANIFEST_KEY = "auction/valuation/valuation-manifest.json";
    /**
     * manifest 的绝对资源路径
     */
    private static final String MANIFEST_RESOURCE = "/".concat(MANIFEST_KEY);
    /**
     * 模型 JSON 的目录
     */
    private static final String MODEL_DIR = "auction/valuation/";
    /**
     * 生产模型的型号数量
     */
    private static final int EXPECTED_MODEL_COUNT = 101;

    private static byte[] manifestBytes;
    private static byte[] modelBytes;
    private static String modelFile;

    /**
     * 缓存生产资源字节，供各场景复用
     *
     * @throws IOException 资源读取失败
     */
    @BeforeAll
    static void loadResources() throws IOException {
        manifestBytes = readResource(MANIFEST_RESOURCE);
        ManifestDto manifest = new ObjectMapper().readValue(manifestBytes, ManifestDto.class);
        modelFile = manifest.file();
        modelBytes = readResource("/".concat(MODEL_DIR).concat(modelFile));
    }

    @Test
    @DisplayName("正常加载：解析生产模型并保留基线日期与型号表")
    void load_productionModel() {
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper());
        WeaponValuationModel model = loader.getModel().orElseThrow();
        assertEquals(1, model.version());
        assertEquals("2026-11-18", model.baselineDate());
        assertEquals(EXPECTED_MODEL_COUNT, model.modelsByName().size());
        assertTrue(model.effectsByName().keySet().stream()
                .allMatch(model.ttk().eff()::containsKey));
    }

    @Test
    @DisplayName("manifest 缺失：降级为空模型")
    void load_missingManifest_returnsEmpty() {
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper(),
                classLoader(Map.of()));
        assertTrue(loader.getModel().isEmpty());
    }

    @Test
    @DisplayName("版本不识别：降级为空模型")
    void load_unsupportedVersion_returnsEmpty() {
        byte[] unsupported = ("{\"version\":2,\"file\":\"" + modelFile + "\"}").getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> resources = new HashMap<>();
        resources.put(MANIFEST_KEY, unsupported);
        resources.put(MODEL_DIR.concat(modelFile), modelBytes);
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper(),
                classLoader(resources));
        assertTrue(loader.getModel().isEmpty());
    }

    @Test
    @DisplayName("结构缺字段：降级为空模型")
    void load_missingStructure_returnsEmpty() throws IOException {
        Map<String, byte[]> resources = new HashMap<>();
        resources.put(MANIFEST_KEY, manifestBytes);
        resources.put(MODEL_DIR.concat(modelFile), removeCoef());
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper(),
                classLoader(resources));
        assertTrue(loader.getModel().isEmpty());
    }

    @Test
    @DisplayName("manifest 文件名越界：降级为空模型")
    void load_illegalFileName_returnsEmpty() {
        byte[] illegal = "{\"version\":1,\"file\":\"../valuation.json\"}".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> resources = new HashMap<>();
        resources.put(MANIFEST_KEY, illegal);
        WeaponValuationModelLoader loader = new WeaponValuationModelLoader(new ObjectMapper(),
                classLoader(resources));
        assertTrue(loader.getModel().isEmpty());
    }

    /**
     * 去掉全局系数字段，构造结构损坏的模型 JSON
     *
     * @return 缺字段的模型 JSON 字节
     * @throws IOException JSON 处理失败
     */
    private static byte[] removeCoef() throws IOException {
        ObjectMapper objectMapper = new ObjectMapper();
        ObjectNode node = (ObjectNode) objectMapper.readTree(modelBytes);
        node.remove("coef");
        return objectMapper.writeValueAsBytes(node);
    }

    /**
     * 读取 classpath 资源字节
     *
     * @param path 绝对资源路径
     * @return 资源字节
     * @throws IOException 资源不存在或读取失败
     */
    private static byte[] readResource(String path) throws IOException {
        try (InputStream stream = WeaponValuationModelLoaderTest.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IOException("资源不存在: " + path);
            }
            return stream.readAllBytes();
        }
    }

    /**
     * 构造只返回指定资源的 classpath 加载器
     *
     * @param resources 资源键值表
     * @return classpath 加载器
     */
    private static ClassLoader classLoader(Map<String, byte[]> resources) {
        return new ClassLoader(WeaponValuationModelLoaderTest.class.getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] content = resources.get(name);
                return content == null ? null : new ByteArrayInputStream(content);
            }
        };
    }

    /**
     * manifest 反序列化载体
     *
     * @param version 模型结构版本
     * @param file    模型文件名
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ManifestDto(Integer version, String file) {
    }
}
