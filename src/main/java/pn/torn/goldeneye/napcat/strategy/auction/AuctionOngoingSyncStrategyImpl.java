package pn.torn.goldeneye.napcat.strategy.auction;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import pn.torn.goldeneye.constants.bot.BotCommands;
import pn.torn.goldeneye.constants.torn.enums.TornFactionRoleTypeEnum;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.strategy.base.BaseGroupMsgStrategy;
import pn.torn.goldeneye.torn.model.torn.auction.TornOngoingAuctionSyncSummary;
import pn.torn.goldeneye.torn.service.data.TornOngoingAuctionSyncService;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.util.List;

/**
 * 手动同步当前在拍拍卖行策略实现类（超管专用）
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Component
@RequiredArgsConstructor
public class AuctionOngoingSyncStrategyImpl extends BaseGroupMsgStrategy {
    private final TornOngoingAuctionSyncService ongoingSyncService;

    @Override
    public boolean isNeedSa() {
        return true;
    }

    @Override
    public TornFactionRoleTypeEnum getRoleType() {
        return null;
    }

    @Override
    public String getCommand() {
        return BotCommands.AUCTION_CURRENT_SYNC;
    }

    @Override
    public String getCommandDescription() {
        return "手动刷新当前拍卖行在拍挂单";
    }

    @Override
    public List<? extends QqMsgParam<?>> handle(long groupId, QqRecMsgSender sender, String msg) {
        TornOngoingAuctionSyncSummary summary = ongoingSyncService.syncOngoingAuctions(true);
        return super.buildTextMsg("当前拍卖同步完成(" + DateTimeUtils.convertToString(summary.snapshotTime()) + ")\n"
                + "拉取: " + summary.fetchedCount()
                + " | 新增: " + summary.insertedCount()
                + " | 更新: " + summary.updatedCount()
                + " | 新截标: " + summary.endedCount()
                + " | 清理: " + summary.purgedCount());
    }
}
