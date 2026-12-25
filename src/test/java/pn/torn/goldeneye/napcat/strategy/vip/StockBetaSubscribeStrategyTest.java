package pn.torn.goldeneye.napcat.strategy.vip;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import pn.torn.goldeneye.configuration.property.ProjectProperty;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.repository.dao.vip.VipSubscribeDAO;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.repository.model.vip.VipSubscribeDO;
import pn.torn.goldeneye.torn.manager.user.TornUserManager;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription.StockBetaSubscriptionService;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 私聊订阅/退订指令策略测试: 验证指令注册名、VIP资格门禁(含永久VIP endDate=null)、
 * 新订阅/重复订阅/退订成功/未订阅文案,以及不依赖Torn API Key绑定。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("β策略私聊订阅与退订指令测试")
class StockBetaSubscribeStrategyTest {
    private static final long QQ = 10001L;

    @Mock
    private StockBetaSubscriptionService subscriptionService;
    @Mock
    private TornUserManager userManager;
    @Mock
    private VipSubscribeDAO subscribeDao;
    @Mock
    private ProjectProperty projectProperty;

    private StockBetaSubscribeStrategyImpl subscribeStrategy;
    private StockBetaUnsubscribeStrategyImpl unsubscribeStrategy;
    private TornUserDO user;

    @BeforeEach
    void setUp() {
        subscribeStrategy = new StockBetaSubscribeStrategyImpl(subscriptionService);
        unsubscribeStrategy = new StockBetaUnsubscribeStrategyImpl(subscriptionService);
        ReflectionTestUtils.setField(subscribeStrategy, "userManager", userManager);
        ReflectionTestUtils.setField(subscribeStrategy, "subscribeDao", subscribeDao);
        ReflectionTestUtils.setField(subscribeStrategy, "projectProperty", projectProperty);
        user = new TornUserDO();
        user.setId(10L);
        user.setQqId(QQ);
    }

    @Test
    @DisplayName("订阅指令_注册名与描述符合约定且未实现订阅状态指令")
    void subscribe_commandMetadata_matchesContract() {
        assertEquals("股票订阅", subscribeStrategy.getCommand());
        assertEquals("订阅VIP股票β策略换仓@提醒", subscribeStrategy.getCommandDescription());
        assertEquals("股票退订", unsubscribeStrategy.getCommand());
        assertEquals("取消VIP股票β策略换仓@提醒", unsubscribeStrategy.getCommandDescription());
    }

    @Test
    @DisplayName("永久VIP_endDate为null可通过资格校验并完成新订阅")
    void subscribe_permanentVipWithNullEndDate_subscribesSuccessfully() {
        VipSubscribeDO permanentVip = new VipSubscribeDO();
        permanentVip.setUserId(10L);
        permanentVip.setQqId(QQ);
        permanentVip.setStartDate(LocalDate.of(2026, 1, 1));
        permanentVip.setEndDate(null);
        stubVipLookup(permanentVip);
        when(userManager.getUserByQq(QQ)).thenReturn(user);
        when(subscriptionService.subscribe(user)).thenReturn(true);

        List<? extends QqMsgParam<?>> reply = subscribeStrategy.handle(sender(), "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertEquals("订阅成功，后续β策略每次换仓将在VIP群内 @ 提醒你。\n如需取消请私聊发送 g#股票退订",
                textMsg.getData().text());
        verify(subscriptionService).subscribe(user);
    }

    @Test
    @DisplayName("已订阅用户重复发送订阅指令_回复无需重复操作")
    void subscribe_alreadySubscribed_repliesNoNeedToRepeat() {
        stubVipLookup(activeVip());
        when(userManager.getUserByQq(QQ)).thenReturn(user);
        when(subscriptionService.subscribe(user)).thenReturn(false);

        List<? extends QqMsgParam<?>> reply = subscribeStrategy.handle(sender(), "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertEquals("你已订阅β策略换仓提醒，无需重复操作。\n如需取消请私聊发送 g#股票退订",
                textMsg.getData().text());
        verify(subscriptionService).subscribe(user);
    }

    @Test
    @DisplayName("非VIP用户_不调用订阅服务并返回开通提示")
    void subscribe_nonVip_isRejectedWithoutCallingService() {
        stubVipLookup(null);
        when(userManager.getUserByQq(QQ)).thenReturn(user);
        when(projectProperty.getVipEntryGroupId()).thenReturn(123456L);

        List<? extends QqMsgParam<?>> reply = subscribeStrategy.handle(sender(), "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertTrue(textMsg.getData().text().contains("当前QQ没有有效的订阅记录"));
        verify(subscriptionService, never()).subscribe(any());
    }

    @Test
    @DisplayName("VIP已过期_不调用订阅服务并返回开通提示")
    void subscribe_expiredVip_isRejectedWithoutCallingService() {
        VipSubscribeDO expiredVip = activeVip();
        expiredVip.setEndDate(LocalDate.now().minusDays(1));
        stubVipLookup(expiredVip);
        when(userManager.getUserByQq(QQ)).thenReturn(user);
        when(projectProperty.getVipEntryGroupId()).thenReturn(123456L);

        List<? extends QqMsgParam<?>> reply = subscribeStrategy.handle(sender(), "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertTrue(textMsg.getData().text().contains("当前QQ没有有效的订阅记录"));
        verify(subscriptionService, never()).subscribe(any());
    }

    @Test
    @DisplayName("退订成功_回复已取消并引导重新订阅")
    void unsubscribe_subscribed_repliesCancelled() {
        when(subscriptionService.unsubscribe(user)).thenReturn(true);

        List<? extends QqMsgParam<?>> reply = unsubscribeStrategy.handle(user, "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertEquals("已取消β策略换仓提醒订阅。\n如需重新开启请私聊发送 g#股票订阅", textMsg.getData().text());
        verify(subscriptionService).unsubscribe(user);
    }

    @Test
    @DisplayName("未订阅用户退订_幂等回复当前未订阅")
    void unsubscribe_notSubscribed_repliesNotSubscribed() {
        when(subscriptionService.unsubscribe(user)).thenReturn(false);

        List<? extends QqMsgParam<?>> reply = unsubscribeStrategy.handle(user, "");

        TextQqMsg textMsg = assertInstanceOf(TextQqMsg.class, reply.getFirst());
        assertEquals("你当前未订阅β策略换仓提醒。", textMsg.getData().text());
        verify(subscriptionService).unsubscribe(user);
    }

    @SuppressWarnings("unchecked")
    private void stubVipLookup(VipSubscribeDO subscribe) {
        LambdaQueryChainWrapper<VipSubscribeDO> wrapper = mock(LambdaQueryChainWrapper.class);
        when(subscribeDao.lambdaQuery()).thenReturn(wrapper);
        when(wrapper.eq(any(), any())).thenReturn(wrapper);
        when(wrapper.one()).thenReturn(subscribe);
    }

    private VipSubscribeDO activeVip() {
        VipSubscribeDO subscribe = new VipSubscribeDO();
        subscribe.setUserId(10L);
        subscribe.setQqId(QQ);
        subscribe.setStartDate(LocalDate.of(2026, 1, 1));
        subscribe.setEndDate(LocalDate.of(2099, 12, 31));
        return subscribe;
    }

    private QqRecMsgSender sender() {
        QqRecMsgSender sender = new QqRecMsgSender();
        sender.setUserId(QQ);
        return sender;
    }
}
