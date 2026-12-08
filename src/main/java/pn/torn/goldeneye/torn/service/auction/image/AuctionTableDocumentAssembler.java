package pn.torn.goldeneye.torn.service.auction.image;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.utils.DateTimeUtils;
import pn.torn.goldeneye.utils.NumberUtils;
import pn.torn.goldeneye.utils.image.document.TableCell;
import pn.torn.goldeneye.utils.image.document.TableCellContent;
import pn.torn.goldeneye.utils.image.document.TableCellStyleEnum;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.document.TableRow;
import pn.torn.goldeneye.utils.image.document.TableTextOverflowEnum;
import pn.torn.goldeneye.utils.image.document.TableThemeEnum;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 拍卖行表格文档组装器
 *
 * <p>统一为 {@code g#拍卖历史}、{@code g#武器估价} 附带的历史参考表与 {@code g#当前拍卖}
 * 构造渲染中立的 {@link TableDocument}。不包含任何 DAO、API、HTML 或浏览器依赖。</p>
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Component
@RequiredArgsConstructor
public class AuctionTableDocumentAssembler {
    /**
     * 拍卖行图片标准宽度
     */
    private static final int TABLE_WIDTH = 1600;
    /**
     * 缺失值占位符
     */
    private static final String MISSING = "—";
    /**
     * 告警标记前缀
     */
    private static final String WARN_PREFIX = "⚠ ";

    private final WeaponValuationFormatter valuationFormatter;

    /**
     * 组装历史成交表格文档（保持原 {@code g#拍卖历史} 列定义不变）。
     *
     * @param title       表格标题
     * @param auctionList 成交记录列表（非空）
     * @param footerText  页脚说明
     * @return 拍卖行表格文档
     */
    public TableDocument buildHistoryDocument(String title, List<TornAuctionDO> auctionList, String footerText) {
        boolean isWeapon = TornConstants.ITEM_TYPE_WEAPON.equals(auctionList.getFirst().getItemType());
        List<String> headers = buildHistoryHeaders(isWeapon);
        int columnCount = headers.size();

        List<TableRow> rows = new ArrayList<>(auctionList.size() + 3);
        rows.add(buildBannerRow(title, TableCellStyleEnum.TITLE, columnCount));
        rows.add(buildHeaderRow(headers));
        for (TornAuctionDO auction : auctionList) {
            rows.add(buildHistoryDataRow(auction, isWeapon));
        }
        rows.add(buildBannerRow(footerText, TableCellStyleEnum.FOOTER, columnCount));
        return new TableDocument(title, rows, TABLE_WIDTH, TableThemeEnum.AUCTION.getDocumentType());
    }

    /**
     * 组装当前在拍拍卖行表格文档。
     *
     * <p>武器结果包含参考价与标准口径强度两列，护甲结果不展示这两列；
     * 遵守估值规格，不展示当前出价与参考价的比值或折价率。</p>
     *
     * @param title         表格标题
     * @param ongoingList   在拍挂单列表（非空）
     * @param valuationById 按挂单ID索引的武器估值结果
     * @param now           统一的当前时间基准
     * @param snapshotTime  数据快照同步时间
     * @param baselineDate  模型基线日期，可为 null
     * @return 拍卖行表格文档
     */
    public TableDocument buildOngoingDocument(String title,
                                              List<TornAuctionOngoingDO> ongoingList,
                                              Map<Long, WeaponValuationResult> valuationById,
                                              LocalDateTime now,
                                              LocalDateTime snapshotTime,
                                              String baselineDate) {
        boolean hasWeapon = ongoingList.stream()
                .anyMatch(item -> TornConstants.ITEM_TYPE_WEAPON.equals(item.getItemType()));
        List<String> headers = buildOngoingHeaders(hasWeapon, baselineDate);
        int columnCount = headers.size();

        List<TableRow> rows = new ArrayList<>(ongoingList.size() + 3);
        rows.add(buildBannerRow(title, TableCellStyleEnum.TITLE, columnCount));
        rows.add(buildHeaderRow(headers));
        for (TornAuctionOngoingDO item : ongoingList) {
            rows.add(buildOngoingDataRow(item, hasWeapon, valuationById.get(item.getId()), now));
        }
        rows.add(buildBannerRow(buildOngoingFooter(hasWeapon, snapshotTime, baselineDate, ongoingList.size()),
                TableCellStyleEnum.FOOTER, columnCount));
        return new TableDocument(title, rows, TABLE_WIDTH, TableThemeEnum.AUCTION.getDocumentType());
    }

    /**
     * 构造历史成交表头。
     *
     * @param isWeapon 是否武器表格
     * @return 表头列表
     */
    private static List<String> buildHistoryHeaders(boolean isWeapon) {
        if (isWeapon) {
            return List.of("名称", "成交价格", "成交时间", "品质", "稀有度", "伤害", "命中", "特效");
        }
        return List.of("名称", "成交价格", "成交时间", "品质", "稀有度", "护甲", "特效");
    }

    /**
     * 构造单条历史成交数据行。
     *
     * @param auction  历史成交记录
     * @param isWeapon 是否武器表格
     * @return 表格行
     */
    private static TableRow buildHistoryDataRow(TornAuctionDO auction, boolean isWeapon) {
        TableCellStyleEnum rowStyle = rarityStyle(auction.getItemRarity());
        List<TableCell> cells = new ArrayList<>(isWeapon ? 8 : 7);
        cells.add(plainCell(safeText(auction.getItemName()), rowStyle, TableTextOverflowEnum.ELLIPSIS));
        cells.add(plainCell(NumberUtils.addDelimiters(auction.getPrice()), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(plainCell(DateTimeUtils.convertToString(auction.getFinishTime()), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(plainCell(formatDecimal(auction.getItemQuality()), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(plainCell(safeText(auction.getItemRarity()), rowStyle, TableTextOverflowEnum.CLIP));
        if (isWeapon) {
            cells.add(plainCell(formatDecimal(auction.getItemDamage()), rowStyle, TableTextOverflowEnum.CLIP));
            cells.add(plainCell(formatDecimal(auction.getItemAccuracy()), rowStyle, TableTextOverflowEnum.CLIP));
        } else {
            cells.add(plainCell(formatDecimal(auction.getItemArmor()), rowStyle, TableTextOverflowEnum.CLIP));
        }
        cells.add(plainCell(formatBonuses(auction.getBonus1Title(), auction.getBonus1Value(),
                auction.getBonus2Title(), auction.getBonus2Value()), rowStyle, TableTextOverflowEnum.WRAP));
        return new TableRow(cells);
    }

    /**
     * 构造当前在拍表头。
     *
     * @param hasWeapon    结果中是否包含武器
     * @param baselineDate 模型基线日期
     * @return 表头列表
     */
    private static List<String> buildOngoingHeaders(boolean hasWeapon, String baselineDate) {
        if (hasWeapon) {
            String refHeader = StringUtils.hasText(baselineDate)
                    ? "参考价\n(" + baselineDate + ")"
                    : "参考价";
            return List.of("编号", "名称", "面板", "稀有度", "特效", "品质",
                    refHeader, "强度(参考)\n分位·降幅 / TTK", "当前出价", "剩余时间", "页码");
        }
        return List.of("编号", "名称", "护甲", "稀有度", "特效", "品质", "当前出价", "剩余时间", "页码");
    }

    /**
     * 构造单条当前在拍数据行。
     *
     * @param item      在拍挂单
     * @param hasWeapon 是否包含武器估值列
     * @param valuation 估值结果，无估值时为 null
     * @param now       统一时间基准
     * @return 表格行
     */
    private TableRow buildOngoingDataRow(TornAuctionOngoingDO item,
                                         boolean hasWeapon,
                                         WeaponValuationResult valuation,
                                         LocalDateTime now) {
        TableCellStyleEnum rowStyle = rarityStyle(item.getItemRarity());
        List<TableCell> cells = new ArrayList<>(hasWeapon ? 11 : 9);
        cells.add(plainCell("#" + item.getShortId(), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(buildItemNameCell(item, rowStyle));
        cells.add(buildStatsCell(item, hasWeapon, rowStyle));
        cells.add(plainCell(safeText(item.getItemRarity()), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(plainCell(formatBonuses(item.getBonus1Title(), item.getBonus1Value(),
                item.getBonus2Title(), item.getBonus2Value()), rowStyle, TableTextOverflowEnum.WRAP));
        cells.add(plainCell(formatQuality(item.getItemQuality()), rowStyle, TableTextOverflowEnum.CLIP));
        if (hasWeapon) {
            cells.add(buildRefPriceCell(valuation, rowStyle));
            cells.add(buildStrengthCell(valuation, rowStyle));
        }
        cells.add(buildBidCell(item, rowStyle));
        cells.add(plainCell(formatTimeLeft(item.getEndTime(), now), rowStyle, TableTextOverflowEnum.CLIP));
        cells.add(plainCell(formatPageNo(item.getPageNo()), rowStyle, TableTextOverflowEnum.CLIP));
        return new TableRow(cells);
    }

    /**
     * 构造物品名称单元格（武器附带槽位副行）。
     *
     * @param item     在拍挂单
     * @param rowStyle 行样式
     * @return 名称单元格
     */
    private static TableCell buildItemNameCell(TornAuctionOngoingDO item, TableCellStyleEnum rowStyle) {
        if (!StringUtils.hasText(item.getWeaponCategory())) {
            return plainCell(safeText(item.getItemName()), rowStyle, TableTextOverflowEnum.ELLIPSIS);
        }
        List<TableCellContent.Line> lines = List.of(
                new TableCellContent.Line(safeText(item.getItemName()), TableCellContent.LineEmphasis.MAIN),
                new TableCellContent.Line(item.getWeaponCategory(), TableCellContent.LineEmphasis.NOTE));
        return new TableCell(new TableCellContent.StackedText(lines), rowStyle, 1, 1, TableTextOverflowEnum.ELLIPSIS);
    }

    /**
     * 构造面板单元格（武器为伤害/命中双行，护甲为护甲值单行）。
     *
     * @param item      在拍挂单
     * @param hasWeapon 当前表是否为武器布局
     * @param rowStyle  行样式
     * @return 面板单元格
     */
    private static TableCell buildStatsCell(TornAuctionOngoingDO item, boolean hasWeapon, TableCellStyleEnum rowStyle) {
        if (!hasWeapon || !TornConstants.ITEM_TYPE_WEAPON.equals(item.getItemType())) {
            return plainCell(formatDecimal(item.getItemArmor()), rowStyle, TableTextOverflowEnum.CLIP);
        }
        List<TableCellContent.Line> lines = List.of(
                new TableCellContent.Line("伤 " + formatDecimal(item.getItemDamage()), TableCellContent.LineEmphasis.MAIN),
                new TableCellContent.Line("命 " + formatDecimal(item.getItemAccuracy()), TableCellContent.LineEmphasis.SUB));
        return new TableCell(new TableCellContent.StackedText(lines), rowStyle, 1, 1, TableTextOverflowEnum.CLIP);
    }

    /**
     * 构造参考价单元格（中位值为主行，P25–P75 为副行，命中告警时主行前缀告警符）。
     *
     * @param valuation 估值结果
     * @param rowStyle  行样式
     * @return 参考价单元格
     */
    private TableCell buildRefPriceCell(WeaponValuationResult valuation, TableCellStyleEnum rowStyle) {
        if (valuation == null) {
            return plainCell(MISSING, rowStyle, TableTextOverflowEnum.CLIP);
        }
        String mainText = valuation.warnings().isEmpty()
                ? valuationFormatter.formatPrice(valuation.median())
                : WARN_PREFIX + valuationFormatter.formatPrice(valuation.median());
        String subText = valuationFormatter.formatRange(valuation.p25(), valuation.p75());
        TableCellContent.LineEmphasis mainEmphasis = valuation.warnings().isEmpty()
                ? TableCellContent.LineEmphasis.MAIN
                : TableCellContent.LineEmphasis.EMPHASIS;
        List<TableCellContent.Line> lines = List.of(
                new TableCellContent.Line(mainText, mainEmphasis),
                new TableCellContent.Line(subText, TableCellContent.LineEmphasis.SUB));
        return new TableCell(new TableCellContent.StackedText(lines), rowStyle, 1, 1, TableTextOverflowEnum.CLIP);
    }

    /**
     * 构造强度单元格（主行面板分位 · TTK 降幅，副行标准口径 TTK 回合数）。
     *
     * @param valuation 估值结果
     * @param rowStyle  行样式
     * @return 强度单元格
     */
    private TableCell buildStrengthCell(WeaponValuationResult valuation, TableCellStyleEnum rowStyle) {
        if (valuation == null) {
            return plainCell(MISSING, rowStyle, TableTextOverflowEnum.CLIP);
        }
        String mainText = valuationFormatter.formatPanelPct(valuation.panelPct())
                + " · " + valuationFormatter.formatTtkReduction(valuation.ttkReductionPct());
        String subText = valuationFormatter.formatTtk(valuation.ttk());
        List<TableCellContent.Line> lines = List.of(
                new TableCellContent.Line(mainText, TableCellContent.LineEmphasis.MAIN),
                new TableCellContent.Line(subText, TableCellContent.LineEmphasis.SUB));
        return new TableCell(new TableCellContent.StackedText(lines), rowStyle, 1, 1, TableTextOverflowEnum.CLIP);
    }

    /**
     * 构造当前出价单元格（主行金额，副行竞价次数）。
     *
     * @param item     在拍挂单
     * @param rowStyle 行样式
     * @return 出价单元格
     */
    private static TableCell buildBidCell(TornAuctionOngoingDO item, TableCellStyleEnum rowStyle) {
        long price = item.getPrice() == null ? 0L : item.getPrice();
        int bids = item.getBids() == null ? 0 : item.getBids();
        List<TableCellContent.Line> lines = List.of(
                new TableCellContent.Line(NumberUtils.addDelimiters(price), TableCellContent.LineEmphasis.MAIN),
                new TableCellContent.Line(bids + " 次出价", TableCellContent.LineEmphasis.NOTE));
        return new TableCell(new TableCellContent.StackedText(lines), rowStyle, 1, 1, TableTextOverflowEnum.CLIP);
    }

    /**
     * 构造跨全列横幅行（标题或页脚）。
     *
     * @param text        文本
     * @param style       单元格样式
     * @param columnCount 跨列数
     * @return 表格行
     */
    private static TableRow buildBannerRow(String text, TableCellStyleEnum style, int columnCount) {
        return new TableRow(List.of(new TableCell(text, style, 1, columnCount, TableTextOverflowEnum.WRAP)));
    }

    /**
     * 构造表头行。
     *
     * @param headers 表头文本列表
     * @return 表头行
     */
    private static TableRow buildHeaderRow(List<String> headers) {
        List<TableCell> cells = headers.stream()
                .map(text -> new TableCell(text, TableCellStyleEnum.HEADER, 1, 1, TableTextOverflowEnum.WRAP))
                .toList();
        return new TableRow(cells);
    }

    /**
     * 构造普通纯文本数据单元格。
     *
     * @param text     单元格文本
     * @param style    单元格样式
     * @param overflow 溢出策略
     * @return 单元格
     */
    private static TableCell plainCell(String text, TableCellStyleEnum style, TableTextOverflowEnum overflow) {
        return new TableCell(text, style, 1, 1, overflow);
    }

    /**
     * 按稀有度映射受控行样式。
     *
     * @param rarity 稀有度
     * @return 单元格样式
     */
    private static TableCellStyleEnum rarityStyle(String rarity) {
        if ("Red".equalsIgnoreCase(rarity)) {
            return TableCellStyleEnum.AUCTION_RED;
        }
        if ("Orange".equalsIgnoreCase(rarity)) {
            return TableCellStyleEnum.AUCTION_ORANGE;
        }
        if ("Yellow".equalsIgnoreCase(rarity)) {
            return TableCellStyleEnum.AUCTION_YELLOW;
        }
        return TableCellStyleEnum.AUCTION_NONE;
    }

    /**
     * 构造当前在拍表格页脚说明。
     *
     * @param hasWeapon    是否含武器估值
     * @param snapshotTime 快照时间
     * @param baselineDate 模型基线日期
     * @param rowCount     展示条数
     * @return 页脚文案
     */
    private static String buildOngoingFooter(boolean hasWeapon,
                                             LocalDateTime snapshotTime,
                                             String baselineDate,
                                             int rowCount) {
        String snap = snapshotTime == null ? MISSING : DateTimeUtils.convertToString(snapshotTime);
        if (hasWeapon) {
            String base = StringUtils.hasText(baselineDate) ? baselineDate : MISSING;
            return "共 " + rowCount + " 条 · 快照 " + snap + " · 模型基线 " + base
                    + " · 标准口径 TTK(1B属性/Marauder Q50) · 发送 g#武器估价#编号 查详情";
        }
        return "共 " + rowCount + " 条 · 快照 " + snap + " · 按截标时间升序 · 护甲不提供模型估价";
    }

    /**
     * 格式化 0~2 条特效展示文本。
     *
     * @param bonus1Title 特效1名称
     * @param bonus1Value 特效1数值
     * @param bonus2Title 特效2名称
     * @param bonus2Value 特效2数值
     * @return 特效文本
     */
    private static String formatBonuses(String bonus1Title, Integer bonus1Value,
                                        String bonus2Title, Integer bonus2Value) {
        if (!StringUtils.hasText(bonus1Title)) {
            return "无";
        }
        String first = formatSingleBonus(bonus1Title, bonus1Value);
        if (!StringUtils.hasText(bonus2Title)) {
            return first;
        }
        return first + ", " + formatSingleBonus(bonus2Title, bonus2Value);
    }

    /**
     * 格式化单条特效文本。
     *
     * @param title 特效名
     * @param value 特效值
     * @return 展示文本
     */
    private static String formatSingleBonus(String title, Integer value) {
        return value == null ? title : value + "% " + title;
    }

    /**
     * 格式化剩余截标时间。
     *
     * @param endTime 预计截标时间
     * @param now     统一当前时间
     * @return 剩余时间文案
     */
    static String formatTimeLeft(LocalDateTime endTime, LocalDateTime now) {
        if (endTime == null || !endTime.isAfter(now)) {
            return "已截标";
        }
        long seconds = Duration.between(now, endTime).getSeconds();
        long days = seconds / 86400L;
        long hours = (seconds % 86400L) / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        if (days > 0L) {
            return days + "天 " + hours + "时";
        }
        if (hours > 0L) {
            return minutes > 0L ? hours + "小时 " + minutes + "分" : hours + "小时";
        }
        return Math.max(1L, minutes) + "分钟";
    }

    /**
     * 格式化页码。
     *
     * @param pageNo 页码
     * @return 第 X 页或占位符
     */
    private static String formatPageNo(Integer pageNo) {
        return pageNo == null || pageNo <= 0 ? MISSING : "第" + pageNo + "页";
    }

    /**
     * 格式化品质百分比。
     *
     * @param quality 品质值
     * @return 品质文案
     */
    private static String formatQuality(BigDecimal quality) {
        return quality == null ? MISSING : quality.stripTrailingZeros().toPlainString() + "%";
    }

    /**
     * 格式化数值字段。
     *
     * @param value 数值
     * @return 数值文案，null 返回占位符
     */
    private static String formatDecimal(BigDecimal value) {
        return value == null ? MISSING : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 安全文本转换。
     *
     * @param text 文本
     * @return 非空文本或占位符
     */
    private static String safeText(String text) {
        return StringUtils.hasText(text) ? text : MISSING;
    }
}
