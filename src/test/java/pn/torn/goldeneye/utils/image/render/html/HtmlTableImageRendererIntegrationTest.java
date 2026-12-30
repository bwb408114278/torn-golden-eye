package pn.torn.goldeneye.utils.image.render.html;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import pn.torn.goldeneye.configuration.property.TableImageRenderProperty;
import pn.torn.goldeneye.utils.image.document.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Chromium真实渲染集成测试。
 * <p>
 * 仅在设置{@code TABLE_IMAGE_RENDER_INTEGRATION=true}时执行；未设置时由JUnit明确跳过，不能视为通过。
 *
 * @author Bai
 * @version 1.10.2
 * @since 2026.08.31
 */
@DisplayName("HTML表格图片Chromium集成测试")
@EnabledIfEnvironmentVariable(named = "TABLE_IMAGE_RENDER_INTEGRATION", matches = "true")
class HtmlTableImageRendererIntegrationTest {
    private static final int STANDARD_WIDTH = 1600;
    private static final String DOCUMENT_TITLE = "当前OC查询";
    private static final String TEAM_STATUS_TEXT = "Recruiting\n2026-12-31 14:18:22";
    private static final String VACANT_LABEL = "空缺";
    private static final String STATUS_LEGEND = "状态说明：💤 空转 ｜ ⏳ 准备中 ｜ ✅ 准备完成 ｜ ⚠️ 缺少道具";
    private static final List<String> SIX_SLOT_POSITIONS = List.of(
            "Bomber#1", "Hacker#1", "Muscle#1", "Picklock#1", "Picklock#2", "Engineer#1");

    @Test
    @DisplayName("应通过Chromium生成PNG产物")
    void shouldRenderPngWithChromium() throws IOException {
        TableImageRenderProperty property = new TableImageRenderProperty();
        property.validate();
        PlaywrightBrowserManager browserManager = new PlaywrightBrowserManager(property);
        try (browserManager) {
            browserManager.start();
            Path output = Path.of("target", "table-image-verification", "integration.png");
            HtmlTableImageRenderer renderer = new HtmlTableImageRenderer(
                    new HtmlTableMarkupRenderer(), browserManager, property);
            String result = renderer.render(new TableDocument("中文 💤 ⏳ ✅ ⚠️", List.of(new TableRow(List.of(
                    new TableCell("阶段A 中文 💤 ⏳ ✅ ⚠️", TableCellStyleEnum.TITLE, 1, 1,
                            TableTextOverflowEnum.WRAP)))), 1600, TableThemeEnum.OC.getDocumentType()));

            byte[] png = Base64.getDecoder().decode(result);
            Files.createDirectories(output.getParent());
            Files.write(output, png);
            assertTrue(png.length > 8);
            assertArrayEquals(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47},
                    new byte[]{png[0], png[1], png[2], png[3]});
        }
    }

    @Test
    @DisplayName("6槽位长昵称OC应有完整宽度不被1600像素截断")
    void shouldExpandWidthForSixSlotsWithLongNicknames() throws IOException {
        TableDocument document = buildOcDocument(List.of(
                new OcBlock("Clinical Precision", SIX_SLOT_POSITIONS, List.of(
                        "bondi9[3139923]", "CookieMonsterer[3312686]", "Sapporo_MILK[4001129]",
                        "SbBaiPiPiG4000J[2965491]", "KearnsDesmond[2919930]", VACANT_LABEL)),
                new OcBlock("No Respect", SIX_SLOT_POSITIONS, List.of(
                        "LegendaryRider[1234567]", "NoMercyGangster[2233445]", "ThunderStruckKing[3344556]",
                        "NightmareBringer[4455667]", "SilentAssassinX[5566778]", "MasterOfDisaster[6677889]"))));

        BufferedImage image = renderOcImage(document, "oc-wide-6-slots.png");

        assertTrue(image.getWidth() > STANDARD_WIDTH,
                "6槽位长昵称OC图片宽度应大于1600，实际宽度=" + image.getWidth());
    }

    @Test
    @DisplayName("4槽位常规OC未超宽时应维持1600像素")
    void shouldKeepStandardWidthForFourSlots() throws IOException {
        TableDocument document = buildOcDocument(List.of(new OcBlock("Clinical Precision",
                List.of("Bomber#1", "Hacker#1", "Muscle#1", "Engineer#1"),
                List.of("bondi9[3139923]", "CookieMonsterer[3312686]", "Sapporo_MILK[4001129]", VACANT_LABEL))));

        BufferedImage image = renderOcImage(document, "oc-standard-4-slots.png");

        assertEquals(STANDARD_WIDTH, image.getWidth());
    }

    /**
     * 渲染OC表格文档、写入验证产物并读取实际PNG像素尺寸。
     *
     * @param document 待渲染的OC表格文档
     * @param fileName 验证产物文件名
     * @return 实际渲染出的PNG图片
     * @throws IOException 写入产物或读取PNG失败时抛出
     */
    private BufferedImage renderOcImage(TableDocument document, String fileName) throws IOException {
        TableImageRenderProperty property = new TableImageRenderProperty();
        property.validate();
        PlaywrightBrowserManager browserManager = new PlaywrightBrowserManager(property);
        try (browserManager) {
            browserManager.start();
            HtmlTableImageRenderer renderer = new HtmlTableImageRenderer(
                    new HtmlTableMarkupRenderer(), browserManager, property);
            byte[] png = Base64.getDecoder().decode(renderer.render(document));
            Path output = Path.of("target", "table-image-verification", fileName);
            Files.createDirectories(output.getParent());
            Files.write(output, png);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            assertNotNull(image, "PNG产物应可被ImageIO读取");
            return image;
        }
    }

    /**
     * 按OC查询的线上行列结构组装贴近真实输出的表格文档。
     *
     * @param blocks OC表格块列表
     * @return OC主题表格文档
     */
    private TableDocument buildOcDocument(List<OcBlock> blocks) {
        int columnCount = blocks.stream().mapToInt(block -> block.positions().size()).max().orElse(0) + 1;
        List<TableRow> rows = new ArrayList<>();
        rows.add(new TableRow(List.of(TableCell.plainText(DOCUMENT_TITLE, TableCellStyleEnum.TITLE,
                1, columnCount, TableTextOverflowEnum.WRAP))));
        for (OcBlock block : blocks) {
            rows.add(new TableRow(List.of(TableCell.plainText(block.sectionText(), TableCellStyleEnum.SECTION,
                    1, columnCount, TableTextOverflowEnum.WRAP))));
            rows.add(buildPositionRow(block.positions(), block.members()));
            rows.add(buildMemberRow(block.members()));
        }
        rows.add(new TableRow(List.of(TableCell.plainText(STATUS_LEGEND, TableCellStyleEnum.FOOTER,
                1, columnCount, TableTextOverflowEnum.WRAP))));
        return new TableDocument(DOCUMENT_TITLE, rows, STANDARD_WIDTH, TableThemeEnum.OC.getDocumentType());
    }

    /**
     * 组装岗位行：团队状态单元格跨两行，岗位格使用左中右三段式内容。
     *
     * @param positions 岗位名称列表
     * @param members   与岗位一一对应的成员文本
     * @return 岗位行
     */
    private TableRow buildPositionRow(List<String> positions, List<String> members) {
        List<TableCell> cells = new ArrayList<>();
        cells.add(TableCell.plainText(TEAM_STATUS_TEXT, TableCellStyleEnum.TEAM_READY, 2, 1,
                TableTextOverflowEnum.CLIP));
        for (int index = 0; index < positions.size(); index++) {
            cells.add(buildPositionCell(positions.get(index), VACANT_LABEL.equals(members.get(index))));
        }
        return new TableRow(cells);
    }

    /**
     * 组装单个岗位格：空缺岗位使用当前OC空缺样式，已填充岗位展示状态Emoji、岗位名与成功率。
     *
     * @param position 岗位名称
     * @param vacant   是否空缺
     * @return 岗位单元格
     */
    private TableCell buildPositionCell(String position, boolean vacant) {
        if (vacant) {
            return TableCell.threePartText("💤", position, "", TableCellStyleEnum.CURRENT_SLOT_EMPTY,
                    1, 1, TableTextOverflowEnum.CLIP);
        }
        return TableCell.threePartText("✅", position, "89", TableCellStyleEnum.SLOT_FILLED,
                1, 1, TableTextOverflowEnum.CLIP);
    }

    /**
     * 组装成员行：已填充成员展示完整昵称[ID]，空缺位使用当前OC空缺样式。
     *
     * @param members 成员文本列表
     * @return 成员行
     */
    private TableRow buildMemberRow(List<String> members) {
        List<TableCell> cells = new ArrayList<>();
        for (String member : members) {
            TableCellStyleEnum style = VACANT_LABEL.equals(member)
                    ? TableCellStyleEnum.CURRENT_MEMBER_EMPTY : TableCellStyleEnum.MEMBER_FILLED;
            cells.add(TableCell.plainText(member, style, 1, 1, TableTextOverflowEnum.ELLIPSIS));
        }
        return new TableRow(cells);
    }

    /**
     * 一个OC表格块的分隔标题、岗位列表与成员列表。
     *
     * @param sectionText 分隔行标题
     * @param positions   岗位名称列表
     * @param members     与岗位一一对应的成员文本列表
     */
    private record OcBlock(
            String sectionText,
            List<String> positions,
            List<String> members) {
    }
}
