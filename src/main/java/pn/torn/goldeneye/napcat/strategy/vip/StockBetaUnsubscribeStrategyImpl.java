package pn.torn.goldeneye.napcat.strategy.vip;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.constants.bot.BotCommands;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.napcat.strategy.base.BaseVipMsgStrategy;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription.StockBetaSubscriptionService;

import java.util.List;

/**
 * 私聊指令: g#股票退订 - 取消VIP股票β策略换仓@提醒。
 * <p>
 * 继承 {@link BaseVipMsgStrategy} 自动校验私聊与有效VIP资格,不要求绑定Torn API Key;
 * 只清除 vip_notice_config 的bit 64,不影响其他提醒类型。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Component
@RequiredArgsConstructor
public class StockBetaUnsubscribeStrategyImpl extends BaseVipMsgStrategy {
    private final StockBetaSubscriptionService subscriptionService;

    @Override
    public String getCommand() {
        return BotCommands.STOCK_BETA_UNSUBSCRIBE;
    }

    @Override
    public String getCommandDescription() {
        return "取消VIP股票β策略换仓@提醒";
    }

    @Override
    protected List<? extends QqMsgParam<?>> handle(TornUserDO user, String msg) {
        boolean unsubscribed = subscriptionService.unsubscribe(user);
        String reply = unsubscribed
                ? "已取消β策略换仓提醒订阅。\n如需重新开启请私聊发送 g#" + BotCommands.STOCK_BETA_SUBSCRIBE
                : "你当前未订阅β策略换仓提醒。";
        return List.of(new TextQqMsg(reply));
    }
}
