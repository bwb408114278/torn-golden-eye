package pn.torn.goldeneye.torn.service.stocks.alert.beta.notice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import pn.torn.goldeneye.base.bot.Bot;
import pn.torn.goldeneye.base.bot.BotHttpReqParam;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.napcat.send.msg.GroupMsgReqParam;
import pn.torn.goldeneye.napcat.send.msg.param.AtQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.torn.stocks.portfolio.TornStockNoticeAuditDAO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockNoticeAuditDO;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.execution.BetaExecutionResult;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription.StockBetaSubscriptionService;
import pn.torn.goldeneye.torn.service.stocks.alert.market.StockMarketClock;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.NoticePayloadFinalizeCommand;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeBotSender;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadCanonicalizer;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticePayloadReader;
import pn.torn.goldeneye.torn.service.stocks.alert.notice.StockNoticeSendRecorder;
import pn.torn.goldeneye.utils.JsonUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * β策略通知发送器测试,覆盖冻结@名单在失败重试时保持不变(即使后续退订)、无订阅者纯文本发送、
 * AtQqMsg顺序与紧凑分隔、读取异常/失败进入可重发、缺失frozenAt兜底冻结与逐条独立投递。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("β策略通知发送器测试")
class StockBetaNoticeSenderTest {
    private static final LocalDateTime BUSINESS_NOW = LocalDateTime.of(2026, 12, 25, 8, 15);
    private static final LocalDateTime FROZEN_AT = LocalDateTime.of(2026, 12, 25, 8, 15, 3);
    private static final long VIP_GROUP_ID = 909796613L;

    @Mock
    private Bot bot;
    @Mock
    private ProjectProperty projectProperty;
    @Mock
    private TornStockNoticeAuditDAO noticeAuditDao;
    @Mock
    private StockBetaSubscriptionService subscriptionService;
    @Mock
    private StockMarketClock marketClock;

    private StockBetaNoticeSender sender;
    private StockBetaNoticeService noticeService;

    @BeforeEach
    void setUp() {
        lenient().when(projectProperty.getVipGroupId()).thenReturn(VIP_GROUP_ID);
        lenient().when(marketClock.now()).thenReturn(FROZEN_AT);
        lenient().when(noticeAuditDao.claimByIds(anyList(), anyString(), any(LocalDateTime.class),
                any(LocalDateTime.class))).thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).size());
        lenient().when(noticeAuditDao.markSentByIds(anyList(), anyString(), any(LocalDateTime.class)))
                .thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).size());
        lenient().when(noticeAuditDao.markSendFailedByIds(anyList(), anyString(), anyString(),
                any(LocalDateTime.class)))
                .thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).size());
        StockNoticeBotSender botSender = new StockNoticeBotSender(bot, projectProperty);
        StockNoticeSendRecorder sendRecorder = new StockNoticeSendRecorder(noticeAuditDao);
        sender = new StockBetaNoticeSender(sendRecorder, botSender);
        noticeService = new StockBetaNoticeService(noticeAuditDao, projectProperty, marketClock, subscriptionService);
    }

    @Test
    @DisplayName("首次冻结后在成员退订_失败重试仍按原冻结@名单投递且不重新查询订阅关系")
    void sendPendingBetaNotices_retryAfterSubscribersUnsubscribed_keepsFrozenAtQqIds() {
        LocalDateTime roundTime = BUSINESS_NOW;
        AtomicReference<List<Long>> activeSubscribers = new AtomicReference<>(List.of(1001L, 1002L));
        when(subscriptionService.listActiveSubscriberQqIds(roundTime.toLocalDate()))
                .thenAnswer(invocation -> activeSubscribers.get());
        BetaExecutionResult result = new BetaExecutionResult(BetaExecutionResult.ResultType.INITIAL_ENTRY,
                List.of(), null, entryBatch(), 88L, false);

        noticeService.recordExecutionNotice(result, roundTime);
        TornStockNoticeAuditDO saved = captureSavedNotice();
        saved.setId(501L);
        String frozenMessage = StockNoticePayloadReader.readFrozenMessageText(saved.getPayloadSnapshot());
        assertEquals(List.of(1001L, 1002L), StockNoticePayloadReader.readAtQqIds(saved.getPayloadSnapshot()));
        assertEquals(FROZEN_AT, StockNoticePayloadReader.readFrozenAt(saved.getPayloadSnapshot()));
        assertTrue(StockNoticePayloadReader.isAlreadyFrozen(saved));

        // 首次冻结之后成员陆续退订:有效名单清空,但审计行中的atQqIds是冻结事实
        activeSubscribers.set(List.of());
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class)))
                .thenReturn(ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("{}"))
                .thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary failedSummary =
                sender.sendPendingBetaNotices(List.of(saved), roundTime);
        assertEquals(new StockBetaNoticeSender.BetaSendSummary(0, 1), failedSummary);

        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(501L)), anyString(),
                contains("HTTP状态非2xx"), eq(roundTime));
        verify(noticeAuditDao, never()).markSentByIds(anyList(), anyString(), any(LocalDateTime.class));
        GroupMsgReqParam firstAttempt = captureSingleBotBody();
        assertEquals(List.of("TEXT:" + frozenMessage, "TEXT:\n", "AT:1001", "TEXT: ", "AT:1002"),
                segments(firstAttempt));

        LocalDateTime retryNow = roundTime.plusMinutes(6);
        StockBetaNoticeSender.BetaSendSummary successSummary =
                sender.sendPendingBetaNotices(List.of(saved), retryNow);
        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 0), successSummary);

        verify(noticeAuditDao).markSentByIds(eq(List.of(501L)), anyString(), eq(retryNow));
        List<GroupMsgReqParam> bodies = captureBotBodies(2);
        assertEquals(segments(bodies.get(0)), segments(bodies.get(1)), "重试消息必须与首次冻结的@名单完全一致");
        assertEquals(List.of("TEXT:" + frozenMessage, "TEXT:\n", "AT:1001", "TEXT: ", "AT:1002"),
                segments(bodies.get(1)));
        assertEquals(VIP_GROUP_ID, bodies.get(1).getGroupId());
        assertEquals(List.of(1001L, 1002L), StockNoticePayloadReader.readAtQqIds(saved.getPayloadSnapshot()),
                "重试与退订均不得重写已冻结快照");
        verify(subscriptionService, times(1)).listActiveSubscriberQqIds(roundTime.toLocalDate());
        verify(noticeAuditDao, never()).finalizePayload(anyList(), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("无订阅者_冻结atQqIds为空数组且只发送单个纯文本消息段不报错")
    void sendPendingBetaNotices_noSubscribers_sendsPlainTextOnly() {
        String payload = frozenPayload("纯文本β提醒", List.of(), true);
        TornStockNoticeAuditDO notice = auditNotice(502L, "BETA_ENTRY", payload);
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class))).thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 0), summary);
        GroupMsgReqParam body = captureSingleBotBody();
        assertEquals(List.of("TEXT:纯文本β提醒"), segments(body), "无订阅者时只允许一个TextQqMsg,不得追加换行或At");
        assertEquals(VIP_GROUP_ID, body.getGroupId());
        verify(noticeAuditDao).markSentByIds(eq(List.of(502L)), anyString(), eq(BUSINESS_NOW));
        verify(noticeAuditDao, never()).markSendFailedByIds(anyList(), anyString(), anyString(),
                any(LocalDateTime.class));
    }

    @Test
    @DisplayName("多个被@QQ号_按冻结顺序紧凑追加换行At与单空格分隔")
    void sendPendingBetaNotices_multipleAtQqIds_appendsCompactSegmentsInFrozenOrder() {
        String payload = frozenPayload("β通知正文", List.of(1003L, 1001L, 1002L), true);
        TornStockNoticeAuditDO notice = auditNotice(503L, "BETA_REBALANCE", payload);
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class))).thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 0), summary);
        GroupMsgReqParam body = captureSingleBotBody();
        assertEquals(List.of("TEXT:β通知正文", "TEXT:\n", "AT:1003", "TEXT: ", "AT:1001", "TEXT: ", "AT:1002"),
                segments(body), "正文→换行→At→单空格→At,顺序与冻结名单严格一致且不刷屏换行");
        List<QqMsgParam<?>> messages = body.getMessage();
        assertEquals(7, messages.size());
        assertInstanceOf(TextQqMsg.class, messages.get(0));
        assertInstanceOf(TextQqMsg.class, messages.get(1));
        assertInstanceOf(AtQqMsg.class, messages.get(2));
        assertInstanceOf(TextQqMsg.class, messages.get(3));
        assertInstanceOf(AtQqMsg.class, messages.get(4));
        assertEquals(" ", ((TextQqMsg) messages.get(3)).getData().text());
        assertEquals(VIP_GROUP_ID, body.getGroupId());
        verify(noticeAuditDao).markSentByIds(eq(List.of(503L)), anyString(), eq(BUSINESS_NOW));
    }

    @Test
    @DisplayName("Bot发送失败_回写失败终态进入可重发且不标记已发送")
    void sendPendingBetaNotices_botFailure_marksRetryableFailure() {
        String payload = frozenPayload("失败待重试正文", List.of(1001L), true);
        TornStockNoticeAuditDO notice = auditNotice(504L, "BETA_ENTRY", payload);
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class)))
                .thenReturn(ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("{}"));

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(0, 1), summary);
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(504L)), anyString(),
                contains("HTTP状态非2xx"), eq(BUSINESS_NOW));
        verify(noticeAuditDao, never()).markSentByIds(anyList(), anyString(), any(LocalDateTime.class));
        verify(bot, times(1)).sendRequest(any(BotHttpReqParam.class), eq(String.class));
    }

    @Test
    @DisplayName("载荷atQqIds非数组_读取异常时标记失败且不调用Bot")
    void sendPendingBetaNotices_invalidAtQqIdsPayload_marksFailedWithoutBot() {
        String rawPayload = "{\"noticeType\":\"BETA_ENTRY\",\"messageText\":\"正文\",\"frozenAt\":\""
                + FROZEN_AT + "\",\"atQqIds\":\"not-an-array\"}";
        TornStockNoticeAuditDO notice = auditNotice(505L, "BETA_ENTRY", rawPayload);

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(0, 1), summary);
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(505L)), anyString(),
                eq(StockBetaNoticeSender.INVALID_PAYLOAD_FAILURE_MESSAGE), eq(BUSINESS_NOW));
        verify(noticeAuditDao, never()).markSentByIds(anyList(), anyString(), any(LocalDateTime.class));
        verify(noticeAuditDao, never()).finalizePayload(anyList(), any(LocalDateTime.class));
        verifyNoInteractions(bot);
    }

    @Test
    @DisplayName("载荷缺少frozenAt_按本次业务时间兜底冻结正文与@名单后再发送")
    @SuppressWarnings("unchecked")
    void sendPendingBetaNotices_missingFrozenAt_fallbackFreezesBeforeSending() {
        String payload = frozenPayload("待补冻结正文", List.of(1001L, 1002L), false);
        TornStockNoticeAuditDO notice = auditNotice(506L, "BETA_ENTRY", payload);
        assertFalse(StockNoticePayloadReader.isAlreadyFrozen(notice));
        when(noticeAuditDao.finalizePayload(anyList(), eq(BUSINESS_NOW))).thenReturn(1);
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class))).thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 0), summary);
        ArgumentCaptor<List<NoticePayloadFinalizeCommand>> captor = ArgumentCaptor.forClass(List.class);
        verify(noticeAuditDao).finalizePayload(captor.capture(), eq(BUSINESS_NOW));
        NoticePayloadFinalizeCommand command = captor.getValue().getFirst();
        assertEquals(506L, command.noticeId());
        assertEquals("待补冻结正文", StockNoticePayloadReader.readFrozenMessageText(command.payloadSnapshot()));
        assertEquals(BUSINESS_NOW, StockNoticePayloadReader.readFrozenAt(command.payloadSnapshot()));
        assertEquals(List.of(1001L, 1002L), StockNoticePayloadReader.readAtQqIds(command.payloadSnapshot()));
        assertEquals(StockNoticePayloadCanonicalizer.sha256(command.payloadSnapshot()), command.payloadHash());
        GroupMsgReqParam body = captureSingleBotBody();
        assertEquals(List.of("TEXT:待补冻结正文", "TEXT:\n", "AT:1001", "TEXT: ", "AT:1002"), segments(body));
        verify(noticeAuditDao).markSentByIds(eq(List.of(506L)), anyString(), eq(BUSINESS_NOW));
    }

    @Test
    @DisplayName("两条β通知_逐条独立发送且首条失败不阻塞第二条")
    void sendPendingBetaNotices_twoNotices_sendsIndependentlyAndContinuesAfterFailure() {
        TornStockNoticeAuditDO first = auditNotice(507L, "BETA_ENTRY", frozenPayload("第一条β提醒", List.of(), true));
        TornStockNoticeAuditDO second = auditNotice(508L, "BETA_REBALANCE",
                frozenPayload("第二条β提醒", List.of(1001L), true));
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class)))
                .thenReturn(ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("{}"))
                .thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(first, second), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 1), summary);
        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot, times(2)).sendRequest(captor.capture(), eq(String.class));
        GroupMsgReqParam firstBody = (GroupMsgReqParam) captor.getAllValues().get(0).body();
        GroupMsgReqParam secondBody = (GroupMsgReqParam) captor.getAllValues().get(1).body();
        assertEquals(List.of("TEXT:第一条β提醒"), segments(firstBody), "每条β通知独立一条请求,绝不跨条合并");
        assertEquals(List.of("TEXT:第二条β提醒", "TEXT:\n", "AT:1001"), segments(secondBody));
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(507L)), anyString(),
                contains("HTTP状态非2xx"), eq(BUSINESS_NOW));
        verify(noticeAuditDao).markSentByIds(eq(List.of(508L)), anyString(), eq(BUSINESS_NOW));
    }

    @Test
    @DisplayName("原子领取行数不足_禁止调用Bot且不冻结不回写")
    void sendPendingBetaNotices_claimInsufficient_skipsSending() {
        TornStockNoticeAuditDO notice = auditNotice(509L, "BETA_ENTRY",
                frozenPayload("不可重复投递", List.of(1001L), true));
        when(noticeAuditDao.claimByIds(eq(List.of(509L)), anyString(), any(LocalDateTime.class),
                any(LocalDateTime.class))).thenReturn(0);

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(List.of(notice), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(0, 1), summary);
        verifyNoInteractions(bot);
        verify(noticeAuditDao, never()).finalizePayload(anyList(), any(LocalDateTime.class));
        verify(noticeAuditDao, never()).markSentByIds(anyList(), anyString(), any(LocalDateTime.class));
        verify(noticeAuditDao, never()).markSendFailedByIds(anyList(), anyString(), anyString(),
                any(LocalDateTime.class));
        verify(noticeAuditDao).releaseClaim(anyString(), eq(BUSINESS_NOW));
    }

    @Test
    @DisplayName("缺正文与兜底冻结失败与异常捕获_逐条计入失败数且正常通知计入成功数")
    void sendPendingBetaNotices_mixedFailurePaths_summaryCountsSuccessAndEachFailure() {
        TornStockNoticeAuditDO blankText = auditNotice(510L, "BETA_ENTRY", frozenPayload("", List.of(), true));
        TornStockNoticeAuditDO freezeMismatch = auditNotice(511L, "BETA_ENTRY",
                frozenPayload("兜底冻结不匹配正文", List.of(), false));
        TornStockNoticeAuditDO freezeException = auditNotice(512L, "BETA_REBALANCE",
                frozenPayload("兜底冻结异常正文", List.of(), false));
        TornStockNoticeAuditDO succeeded = auditNotice(513L, "BETA_CUTOVER",
                frozenPayload("正常β正文", List.of(), true));
        when(noticeAuditDao.finalizePayload(anyList(), any(LocalDateTime.class)))
                .thenReturn(0)
                .thenThrow(new IllegalStateException("db unavailable"));
        when(bot.sendRequest(any(BotHttpReqParam.class), eq(String.class))).thenReturn(okResponse());

        StockBetaNoticeSender.BetaSendSummary summary = sender.sendPendingBetaNotices(
                List.of(blankText, freezeMismatch, freezeException, succeeded), BUSINESS_NOW);

        assertEquals(new StockBetaNoticeSender.BetaSendSummary(1, 3), summary);
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(510L)), anyString(),
                eq(StockBetaNoticeSender.MISSING_MESSAGE_TEXT_FAILURE_MESSAGE), eq(BUSINESS_NOW));
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(511L)), anyString(),
                eq(StockBetaNoticeSender.FINALIZE_FAILURE_MESSAGE), eq(BUSINESS_NOW));
        verify(noticeAuditDao).markSendFailedByIds(eq(List.of(512L)), anyString(),
                contains("β通知发送异常"), eq(BUSINESS_NOW));
        verify(noticeAuditDao).markSentByIds(eq(List.of(513L)), anyString(), eq(BUSINESS_NOW));
        verify(bot, times(1)).sendRequest(any(BotHttpReqParam.class), eq(String.class));
    }

    private TornStockNoticeAuditDO captureSavedNotice() {
        ArgumentCaptor<TornStockNoticeAuditDO> captor = ArgumentCaptor.forClass(TornStockNoticeAuditDO.class);
        verify(noticeAuditDao).save(captor.capture());
        return captor.getValue();
    }

    private GroupMsgReqParam captureSingleBotBody() {
        return captureBotBodies(1).getFirst();
    }

    private List<GroupMsgReqParam> captureBotBodies(int expectedCalls) {
        ArgumentCaptor<BotHttpReqParam> captor = ArgumentCaptor.forClass(BotHttpReqParam.class);
        verify(bot, times(expectedCalls)).sendRequest(captor.capture(), eq(String.class));
        List<GroupMsgReqParam> bodies = new ArrayList<>();
        for (BotHttpReqParam param : captor.getAllValues()) {
            bodies.add((GroupMsgReqParam) param.body());
        }
        return bodies;
    }

    private List<String> segments(GroupMsgReqParam body) {
        List<String> result = new ArrayList<>();
        for (QqMsgParam<?> msg : body.getMessage()) {
            if (msg instanceof TextQqMsg textMsg) {
                result.add("TEXT:" + textMsg.getData().text());
            } else if (msg instanceof AtQqMsg atMsg) {
                result.add("AT:" + atMsg.getData().qq());
            } else {
                result.add("OTHER:" + msg.getType());
            }
        }
        return result;
    }

    private ResponseEntity<String> okResponse() {
        return ResponseEntity.ok("{\"status\":\"ok\",\"retcode\":0}");
    }

    private String frozenPayload(String messageText, List<Long> atQqIds, boolean withFrozenAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("noticeType", "BETA_ENTRY");
        payload.put("portfolioCode", "VIP_BETA");
        payload.put("messageText", messageText);
        payload.put("atQqIds", atQqIds);
        if (withFrozenAt) {
            payload.put("frozenAt", FROZEN_AT.toString());
        }
        return StockNoticePayloadCanonicalizer.canonicalize(JsonUtils.objToJson(payload));
    }

    private TornStockNoticeAuditDO auditNotice(long id, String noticeType, String payloadSnapshot) {
        TornStockNoticeAuditDO notice = new TornStockNoticeAuditDO();
        notice.setId(id);
        notice.setNoticeType(noticeType);
        notice.setPayloadSnapshot(payloadSnapshot);
        notice.setSendStatus("PENDING");
        notice.setSendAttemptCount(0);
        return notice;
    }

    private TornStockVirtualBatchDO entryBatch() {
        TornStockVirtualBatchDO batch = new TornStockVirtualBatchDO();
        batch.setId(701L);
        batch.setBatchNo("BB-2026-12-25-0001");
        batch.setStocksShortname("CNC");
        batch.setEntryReferencePrice(new BigDecimal("12.34"));
        batch.setFollowUntil(LocalDateTime.of(2026, 12, 31, 8, 0));
        return batch;
    }
}
