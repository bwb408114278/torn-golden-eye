package pn.torn.goldeneye.napcat.strategy.user;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.constants.bot.BotCommands;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.strategy.base.SmthMsgStrategy;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver.AuctionFilterQuery;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.util.List;

/**
 * 拍卖行历史策略实现类
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.01.15
 */
@Component
@RequiredArgsConstructor
public class AuctionHistoryStrategyImpl extends SmthMsgStrategy {
    /**
     * 单次最多展示历史成交条数
     */
    private static final int PAGE_SIZE = 30;

    private final TornAuctionDAO auctionDao;
    private final AuctionQueryParamResolver paramResolver;
    private final AuctionTableDocumentAssembler tableAssembler;
    private final TableImageRenderer tableImageRenderer;

    @Override
    public String getCommand() {
        return BotCommands.AUCTION_HISTORY;
    }

    @Override
    public String getCommandDescription() {
        return "查询RW装备拍卖成交历史";
    }

    @Override
    public List<? extends QqMsgParam<?>> handle(long groupId, QqRecMsgSender sender, String msg) {
        if (!StringUtils.hasText(msg)) {
            return super.buildTextMsg(paramResolver.buildFilterIntroMsg(BotCommands.AUCTION_HISTORY, null));
        }

        AuctionFilterQuery query = paramResolver.parseFilterQuery(msg);
        List<TornAuctionDO> records = auctionDao.queryHistoryList(query, PAGE_SIZE);
        if (CollectionUtils.isEmpty(records)) {
            return super.buildTextMsg("未找到拍卖历史记录");
        }

        String title = "最近" + paramResolver.buildTitleSegment(query) + "的拍卖成交记录";
        String footer = "最近 " + records.size() + " 条成交记录 · 按成交时间倒序";
        TableDocument document = tableAssembler.buildHistoryDocument(title, records, footer);
        return super.buildImageMsg(tableImageRenderer.render(document));
    }

    /**
     * 构建物品条件列表（委托共享解析器，保留同包测试兼容入口）。
     *
     * @param msg 物品参数
     * @return 参与 IN 查询的物品全名列表
     */
    List<String> buildItemCondition(String msg) {
        return paramResolver.buildItemCondition(msg);
    }
}
