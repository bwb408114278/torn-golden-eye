package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeTextFormat;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * β策略通知正文渲染器 - β建仓/β换仓/α退役切流公告的唯一文案来源(含标题)。
 * <p>
 * 本类只做纯静态文案渲染,不发送、不落审计、不查询订阅关系:通知在创建时一次性渲染为最终正文
 * 并随payload冻结,自动重发只复用冻结文本,不重新渲染。价格、净变化、持有区间与时间格式统一复用
 * {@link StockNoticeTextFormat},与α通知保持同一展示口径。
 * <p>
 * 每类通知只输出一次免责声明;α退役切流公告同股时追加"可直接保留省去0.1%卖出费"提示。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StockBetaNoticeRenderer {
    /**
     * β建仓通知标题前缀。
     */
    public static final String ENTRY_TITLE_PREFIX = "【β建仓】";
    /**
     * β换仓通知标题前缀。
     */
    public static final String REBALANCE_TITLE_PREFIX = "【β换仓】";
    /**
     * α退役切换β公告标题。
     */
    public static final String CUTOVER_TITLE = "【策略升级｜α正式退役 → β正式启航】";
    /**
     * 切流公告正文:说明年报已结算与β接棒。
     */
    public static final String CUTOVER_DECLARATION = "2026 年报已结算完成，即日起由 β 策略正式接棒。";
    /**
     * α退役与β首单同股时的可保留提示。
     */
    public static final String SAME_STOCK_TIP = "提示：新老策略标的相同，已持仓成员可直接保留，省去0.1%卖出费";
    /**
     * 订阅提示:建仓与切流公告附在末尾,引导未订阅成员私聊订阅。
     */
    public static final String SUBSCRIBE_HINT = "私聊发送 g#股票订阅 可开启每次换仓 @ 提醒";
    /**
     * 单次免责声明:每类通知只出现一次,放在正文底部。
     */
    public static final String DISCLAIMER = "免责声明：本条为系统虚拟组合的内部记录，不构成投资建议。";
    /**
     * 批次对象缺失时的统一参数校验消息。
     */
    private static final String BATCH_REQUIRED_MESSAGE = "批次不能为空";
    /**
     * 批次编号缺失时的统一参数校验消息。
     */
    private static final String BATCH_NO_REQUIRED_MESSAGE = "批次编号不能为空";
    /**
     * 买卖标的间箭头。
     */
    private static final String ARROW = " → ";

    /**
     * 渲染β初始建仓通知全文(含标题)。
     *
     * @param newBatch          新建的β批次(须含batchNo、stocksShortname、entryReferencePrice、followUntil)
     * @param executionBarStart 本轮执行桶起点
     * @return β建仓通知全文(含标题、免责声明与订阅提示)
     */
    public static String renderEntry(TornStockVirtualBatchDO newBatch, LocalDateTime executionBarStart) {
        requireBatch(newBatch);
        String stock = StockNoticeTextFormat.nullSafeText(newBatch.getStocksShortname());
        return ENTRY_TITLE_PREFIX + stock + "\n" +
                "建仓批次：" + newBatch.getBatchNo() + "\n" +
                "买入参考价：$" + StockNoticeTextFormat.formatPrice(newBatch.getEntryReferencePrice()) + "\n" +
                "跟随有效期至：" + StockNoticeTextFormat.formatFollowUntil(newBatch.getFollowUntil()) + "\n" +
                "执行时间：" + StockNoticeTextFormat.formatFollowUntil(executionBarStart) + "\n" +
                "\n" +
                DISCLAIMER + "\n" +
                SUBSCRIBE_HINT;
    }

    /**
     * 渲染β换仓通知全文(含标题):平仓腿与建仓腿合一精简卡片,底部只输出单次免责声明。
     *
     * @param closedBatch       被换出的原β批次(须含batchNo、stocksShortname、entryReferencePrice、
     *                          exitReferencePrice、netReturn、entryTime、exitTime)
     * @param newBatch          新建的β批次(须含batchNo、stocksShortname、entryReferencePrice、followUntil)
     * @param executionBarStart 本轮执行桶起点
     * @return β换仓通知全文(含标题与单次免责声明)
     */
    public static String renderRebalance(TornStockVirtualBatchDO closedBatch, TornStockVirtualBatchDO newBatch,
                                         LocalDateTime executionBarStart) {
        requireBatch(closedBatch);
        requireBatch(newBatch);
        String closedStock = StockNoticeTextFormat.nullSafeText(closedBatch.getStocksShortname());
        String newStock = StockNoticeTextFormat.nullSafeText(newBatch.getStocksShortname());
        return REBALANCE_TITLE_PREFIX + closedStock + ARROW + newStock + "\n" +
                "平仓 " + closedStock + "（原批次 " + closedBatch.getBatchNo() + "）\n" +
                "买入参考价：$" + StockNoticeTextFormat.formatPrice(closedBatch.getEntryReferencePrice()) + "\n" +
                "卖出参考价：$" + StockNoticeTextFormat.formatPrice(closedBatch.getExitReferencePrice()) + "\n" +
                "扣除0.1%卖出费后净变化：" + StockNoticeTextFormat.formatNetReturn(closedBatch.getNetReturn()) + "\n" +
                "持有区间：" + StockNoticeTextFormat.formatHoldDuration(
                closedBatch.getEntryTime(), closedBatch.getExitTime()) + "\n" +
                "建仓 " + newStock + "（新批次 " + newBatch.getBatchNo() + "）\n" +
                "买入参考价：$" + StockNoticeTextFormat.formatPrice(newBatch.getEntryReferencePrice()) + "\n" +
                "跟随有效期至：" + StockNoticeTextFormat.formatFollowUntil(newBatch.getFollowUntil()) + "\n" +
                "执行时间：" + StockNoticeTextFormat.formatFollowUntil(executionBarStart) + "\n" +
                "\n" +
                DISCLAIMER;
    }

    /**
     * 渲染α退役切换β首单公告全文(含标题)。
     * <p>
     * 原α在途仓存在时展示其退场价格与扣费后净变化;原α无在途仓(retiredAlphaBatch为null)时省略退场段,
     * 只展示β首单建仓信息。影子批次不参与本渲染,由调用方只挑选VIP_ALPHA正式在途仓传入。
     *
     * @param retiredAlphaBatch       被退役的原α正式在途仓,可为null(α无在途仓)
     * @param newBetaBatch            β首单新建批次(须含batchNo、stocksShortname、entryReferencePrice、followUntil)
     * @param executionBarStart       本轮执行桶起点
     * @param sameStockAsRetiredAlpha β目标股是否与被退役α正式在途仓同股
     * @return 切流公告全文(含标题、同股提示、订阅提示与单次免责声明)
     */
    public static String renderCutover(TornStockVirtualBatchDO retiredAlphaBatch,
                                       TornStockVirtualBatchDO newBetaBatch,
                                       LocalDateTime executionBarStart,
                                       boolean sameStockAsRetiredAlpha) {
        requireBatch(newBetaBatch);
        StringBuilder text = new StringBuilder();
        appendLine(text, CUTOVER_TITLE);
        appendLine(text, CUTOVER_DECLARATION);
        appendRetiredAlphaLeg(text, retiredAlphaBatch);
        appendBetaFirstEntryLeg(text, newBetaBatch, executionBarStart);
        if (sameStockAsRetiredAlpha) {
            appendLine(text, SAME_STOCK_TIP);
        }
        appendLine(text, "");
        appendLine(text, DISCLAIMER);
        text.append(SUBSCRIBE_HINT);
        return text.toString();
    }

    /**
     * 追加原α在途仓退场段;无原仓时不输出。
     *
     * @param text              文案缓冲区
     * @param retiredAlphaBatch 被退役的原α正式在途仓,可为null
     */
    private static void appendRetiredAlphaLeg(StringBuilder text, TornStockVirtualBatchDO retiredAlphaBatch) {
        if (retiredAlphaBatch == null) {
            return;
        }
        requireBatch(retiredAlphaBatch);
        String alphaStock = StockNoticeTextFormat.nullSafeText(retiredAlphaBatch.getStocksShortname());
        appendLine(text, "原α仓退场：" + alphaStock + "（原批次 " + retiredAlphaBatch.getBatchNo() + "）");
        appendLine(text, "α退场价格：$" + StockNoticeTextFormat.formatPrice(retiredAlphaBatch.getExitReferencePrice()));
        appendLine(text, "扣除0.1%卖出费后净变化："
                + StockNoticeTextFormat.formatNetReturn(retiredAlphaBatch.getNetReturn()));
    }

    /**
     * 追加β首单建仓段与执行时间。
     *
     * @param text              文案缓冲区
     * @param newBetaBatch      β首单新建批次
     * @param executionBarStart 本轮执行桶起点
     */
    private static void appendBetaFirstEntryLeg(StringBuilder text, TornStockVirtualBatchDO newBetaBatch,
                                                LocalDateTime executionBarStart) {
        String betaStock = StockNoticeTextFormat.nullSafeText(newBetaBatch.getStocksShortname());
        appendLine(text, "β首单建仓：" + betaStock + "（新批次 " + newBetaBatch.getBatchNo() + "）");
        appendLine(text, "买入参考价：$" + StockNoticeTextFormat.formatPrice(newBetaBatch.getEntryReferencePrice()));
        appendLine(text, "跟随有效期至：" + StockNoticeTextFormat.formatFollowUntil(newBetaBatch.getFollowUntil()));
        appendLine(text, "执行时间：" + StockNoticeTextFormat.formatFollowUntil(executionBarStart));
    }

    /**
     * 追加一行文本并换行。
     *
     * @param text 文案缓冲区
     * @param line 行内容
     */
    private static void appendLine(StringBuilder text, String line) {
        text.append(line).append('\n');
    }

    /**
     * 校验批次及其批次编号非空,避免渲染出缺少身份的通知。
     *
     * @param batch 待渲染批次
     */
    private static void requireBatch(TornStockVirtualBatchDO batch) {
        Objects.requireNonNull(batch, BATCH_REQUIRED_MESSAGE);
        Objects.requireNonNull(batch.getBatchNo(), BATCH_NO_REQUIRED_MESSAGE);
    }
}
