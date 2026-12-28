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
 * 私聊指令: g#股票订阅 - 订阅VIP股票β策略换仓@提醒。
 * <p>
 * 继承 {@link BaseVipMsgStrategy} 自动校验私聊与有效VIP资格,不要求绑定Torn API Key;
 * 订阅状态复用 vip_notice_config 的bit 64,不新增数据表。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Component
@RequiredArgsConstructor
public class StockBetaSubscribeStrategyImpl extends BaseVipMsgStrategy {
    private final StockBetaSubscriptionService subscriptionService;

    @Override
    public String getCommand() {
        return BotCommands.STOCK_BETA_SUBSCRIBE;
    }

    @Override
    public String getCommandDescription() {
        return "订阅VIP股票β策略换仓@提醒";
    }

    @Override
    protected List<? extends QqMsgParam<?>> handle(TornUserDO user, String msg) {
        boolean newlySubscribed = subscriptionService.subscribe(user);
        String reply = newlySubscribed
                ? "订阅成功，后续β策略每次换仓将在VIP群内 @ 提醒你。\n如需取消请私聊发送 g#" + BotCommands.STOCK_BETA_UNSUBSCRIBE
                : "你已订阅β策略换仓提醒，无需重复操作。\n如需取消请私聊发送 g#" + BotCommands.STOCK_BETA_UNSUBSCRIBE;
        return List.of(new TextQqMsg(reply));
    }
}
