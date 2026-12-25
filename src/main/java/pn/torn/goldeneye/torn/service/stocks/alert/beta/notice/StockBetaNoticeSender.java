package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockNoticeAuditDO;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeBotSender;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadReader;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeSendRecorder;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.mention.StockNoticeDeliverySnapshot;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * β策略通知发送器 - 逐条领取、按冻结投递快照投递β通知并回写发送终态。
 * <p>
 * β建仓/β换仓/α退役切流公告均正文自包含(创建时已渲染并冻结),与其他通知类型完全隔离:
 * <ul>
 *   <li>逐条独立发送,绝不跨条合并,也不与旧普通通知或α换仓关联组混发;</li>
 *   <li>每条都以 {@link StockNoticeSendRecorder#claim} 原子领取为唯一入口,未领取成功禁止调用Bot;</li>
 *   <li>正文与{@code atQqIds}只从冻结payloadSnapshot读取,自动重发不重新查询订阅关系,
 *       成员在首次冻结后退订不会改变已冻结的@名单;</li>
 *   <li>载荷读取异常或缺少正文时 fail-closed,标记发送失败且不调用Bot;</li>
 *   <li>载荷缺少{@code frozenAt}时按本次{@code businessNow}兜底冻结,仍以冻结正文与@名单投递;</li>
 *   <li>成功回写SENT;失败回写FAILED_RETRYABLE,完整复用288次/24h重试、5分钟间隔与租约恢复语义。</li>
 * </ul>
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StockBetaNoticeSender {
    /**
     * 载荷读取异常时的统一失败原因(不调用Bot,进入自动重发由后续调度重试)。
     */
    public static final String INVALID_PAYLOAD_FAILURE_MESSAGE = "β通知载荷解析失败";
    /**
     * 载荷缺少可发送正文时的统一失败原因。
     */
    public static final String MISSING_MESSAGE_TEXT_FAILURE_MESSAGE = "通知载荷缺少可发送正文";
    /**
     * 兜底冻结更新行数不符时的统一失败原因。
     */
    public static final String FINALIZE_FAILURE_MESSAGE = "发送前最终payload冻结行数不符";

    private final StockNoticeSendRecorder sendRecorder;
    private final StockNoticeBotSender botSender;

    /**
     * 逐条发送本轮的β通知(建仓/换仓/切流公告)。
     * <p>
     * 每条通知独立领取、独立调用Bot、独立回写终态;单条失败不会中断后续β通知投递。
     *
     * @param betaNotices 本轮筛出的β通知列表
     * @param businessNow 本次发送编排的统一业务时间
     * @return 本次发送成功与失败的β通知条数汇总
     */
    public BetaSendSummary sendPendingBetaNotices(List<TornStockNoticeAuditDO> betaNotices, LocalDateTime businessNow) {
        if (CollectionUtils.isEmpty(betaNotices) || businessNow == null) {
            return new BetaSendSummary(0, 0);
        }
        int successCount = 0;
        int failedCount = 0;
        for (TornStockNoticeAuditDO notice : betaNotices) {
            if (sendSingleBetaNotice(notice, businessNow)) {
                successCount++;
            } else {
                failedCount++;
            }
        }
        return new BetaSendSummary(successCount, failedCount);
    }

    /**
     * 领取并发送单条β通知;任何异常都只影响本条,且保证已领取的通知回写失败终态。
     *
     * @param notice      待发送β通知
     * @param businessNow 本次发送编排的统一业务时间
     * @return 本条通知发送成功返回true;缺主键、领取失败、解析异常、缺正文、兜底冻结失败、Bot发送失败或异常捕获返回false
     */
    private boolean sendSingleBetaNotice(TornStockNoticeAuditDO notice, LocalDateTime businessNow) {
        if (notice == null || notice.getId() == null) {
            log.error("β通知发送-通知缺少主键,跳过发送");
            return false;
        }
        List<Long> noticeIds = List.of(notice.getId());
        String claimToken = sendRecorder.newClaimToken();
        if (!sendRecorder.claim(noticeIds, claimToken, businessNow)) {
            log.warn("β通知发送-本条通知未领取成功,跳过发送: noticeId={}", notice.getId());
            return false;
        }
        try {
            return deliverClaimedNotice(notice, noticeIds, claimToken, businessNow);
        } catch (Exception e) {
            log.error("β通知发送-单条通知发送异常,回写失败终态: noticeId={}", notice.getId(), e);
            sendRecorder.markSendFailed(noticeIds, claimToken,
                    "β通知发送异常: " + e.getClass().getSimpleName(), businessNow);
            return false;
        }
    }

    /**
     * 投递已领取的β通知: 读取冻结快照 → 必要时兜底冻结 → 调用Bot → 回写终态。
     *
     * @param notice      已领取的β通知
     * @param noticeIds   本条通知ID列表(仅含本条)
     * @param claimToken  本次领取标识
     * @param businessNow 本次发送编排的统一业务时间
     * @return 本条通知发送成功返回true;任一失败分支返回false
     */
    private boolean deliverClaimedNotice(TornStockNoticeAuditDO notice, List<Long> noticeIds, String claimToken,
                                         LocalDateTime businessNow) {
        StockNoticeDeliverySnapshot delivery;
        try {
            delivery = StockNoticePayloadReader.readDeliverySnapshot(notice.getPayloadSnapshot());
        } catch (Exception e) {
            log.error("β通知发送-载荷读取异常,禁止调用Bot: noticeId={}", notice.getId(), e);
            sendRecorder.markSendFailed(noticeIds, claimToken, INVALID_PAYLOAD_FAILURE_MESSAGE, businessNow);
            return false;
        }
        if (delivery.messageText() == null || delivery.messageText().isBlank()) {
            log.error("β通知发送-载荷缺少可发送正文,禁止调用Bot: noticeId={}", notice.getId());
            sendRecorder.markSendFailed(noticeIds, claimToken, MISSING_MESSAGE_TEXT_FAILURE_MESSAGE, businessNow);
            return false;
        }
        if (!isFrozenWithTime(notice) && !freezeDeliveryFallback(notice, delivery, noticeIds, claimToken,
                businessNow)) {
            return false;
        }
        StockNoticeBotSender.SendResult sendResult = botSender.send(delivery.messageText(), delivery.atQqIds());
        if (sendResult.success()) {
            sendRecorder.markSent(noticeIds, claimToken, businessNow);
            log.info("β通知发送-发送成功: noticeId={}, atCount={}", notice.getId(), delivery.atQqIds().size());
            return true;
        }
        log.warn("β通知发送-发送失败进入可重发: noticeId={}, reason={}", notice.getId(), sendResult.failureReason());
        sendRecorder.markSendFailed(noticeIds, claimToken, sendResult.failureReason(), businessNow);
        return false;
    }

    /**
     * 判断载荷是否已同时具备冻结正文与可解析的冻结时间。
     *
     * @param notice 通知审计
     * @return 已冻结且冻结时间可解析返回true
     */
    private boolean isFrozenWithTime(TornStockNoticeAuditDO notice) {
        return StockNoticePayloadReader.isAlreadyFrozen(notice)
                && StockNoticePayloadReader.readFrozenAt(notice.getPayloadSnapshot()) != null;
    }

    /**
     * 载荷缺失冻结时间时按本次业务时间兜底冻结正文与@名单。
     * <p>
     * 冻结行数不符时禁止调用Bot并回写失败终态。
     *
     * @param notice      已领取的β通知
     * @param delivery    从载荷读取的冻结投递快照
     * @param noticeIds   本条通知ID列表
     * @param claimToken  本次领取标识
     * @param businessNow 本次发送编排的统一业务时间
     * @return 兜底冻结成功返回true;行数不符返回false
     */
    private boolean freezeDeliveryFallback(TornStockNoticeAuditDO notice, StockNoticeDeliverySnapshot delivery,
                                           List<Long> noticeIds, String claimToken, LocalDateTime businessNow) {
        Map<Long, TornStockNoticeAuditDO> noticeById = Map.of(notice.getId(), notice);
        boolean frozen = sendRecorder.freezePayload(noticeById, noticeIds, delivery, businessNow,
                claimToken, businessNow);
        if (!frozen) {
            log.error("β通知发送-兜底冻结行数不符,停止发送: noticeId={}", notice.getId());
            sendRecorder.markSendFailed(noticeIds, claimToken, FINALIZE_FAILURE_MESSAGE, businessNow);
            return false;
        }
        return true;
    }

    /**
     * β通知本次发送汇总。
     *
     * @param successCount 发送成功条数
     * @param failedCount  发送失败或未成功发送条数
     */
    public record BetaSendSummary(int successCount, int failedCount) {
    }
}
