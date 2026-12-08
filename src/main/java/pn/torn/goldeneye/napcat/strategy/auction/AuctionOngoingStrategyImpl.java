package pn.torn.goldeneye.napcat.strategy.auction;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.constants.bot.BotCommands;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.strategy.base.SmthMsgStrategy;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver.AuctionFilterQuery;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationEngine;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationModelLoader;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 当前拍卖行在拍挂单查询策略实现类
 *
 * <p>查询语法与 {@code g#拍卖历史} 保持完全一致，额外支持 {@code g#当前拍卖#全部}
 * 查看即将截标的前30条挂单。武器挂单自动附带模型参考价与标准口径强度，
 * 展示内部滚动短编号供 {@code g#武器估价#编号} 二次直查。</p>
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Component
@RequiredArgsConstructor
public class AuctionOngoingStrategyImpl extends SmthMsgStrategy {
    /**
     * 单图最多展示在拍挂单条数
     */
    private static final int PAGE_SIZE = 30;
    /**
     * 查看全部即将截标挂单的关键字
     */
    private static final String ALL_KEYWORD = "全部";

    private final TornAuctionOngoingDAO ongoingDao;
    private final AuctionQueryParamResolver paramResolver;
    private final WeaponValuationModelLoader modelLoader;
    private final WeaponValuationEngine valuationEngine;
    private final AuctionTableDocumentAssembler tableAssembler;
    private final TableImageRenderer tableImageRenderer;

    @Override
    public String getCommand() {
        return BotCommands.AUCTION_CURRENT;
    }

    @Override
    public String getCommandDescription() {
        return "查询拍卖行当前在拍装备及武器参考估价";
    }

    @Override
    public List<? extends QqMsgParam<?>> handle(long groupId, QqRecMsgSender sender, String msg) {
        if (!StringUtils.hasText(msg)) {
            String extra = "g#" + BotCommands.AUCTION_CURRENT + "#全部, 查询即将截标的前30条在拍装备";
            return super.buildTextMsg(paramResolver.buildFilterIntroMsg(BotCommands.AUCTION_CURRENT, extra));
        }

        LocalDateTime now = LocalDateTime.now();
        boolean queryAll = ALL_KEYWORD.equals(msg.trim());
        AuctionFilterQuery query = queryAll ? null : paramResolver.parseFilterQuery(msg);
        List<TornAuctionOngoingDO> records = ongoingDao.queryOngoingList(query, now, PAGE_SIZE);
        if (CollectionUtils.isEmpty(records)) {
            return super.buildTextMsg("当前拍卖行未找到符合条件的在拍装备");
        }

        Optional<WeaponValuationModel> modelOpt = modelLoader.getModel();
        Map<Long, WeaponValuationResult> valuationById = evaluateWeapons(records, modelOpt.orElse(null));
        LocalDateTime snapshotTime = resolveLatestSnapshotTime(records);
        String baselineDate = modelOpt.map(WeaponValuationModel::baselineDate).orElse(null);
        String title = queryAll
                ? "当前拍卖行即将截标的在拍装备"
                : "当前拍卖行 · " + paramResolver.buildTitleSegment(query);

        TableDocument document = tableAssembler.buildOngoingDocument(
                title, records, valuationById, now, snapshotTime, baselineDate);
        return super.buildImageMsg(tableImageRenderer.render(document));
    }

    /**
     * 批量为命中的在拍武器计算参考价与强度。
     *
     * @param records 在拍挂单列表
     * @param model   估值模型，可为 null
     * @return 按挂单ID索引的估值映射
     */
    private Map<Long, WeaponValuationResult> evaluateWeapons(List<TornAuctionOngoingDO> records,
                                                             WeaponValuationModel model) {
        if (model == null) {
            return Map.of();
        }
        Map<Long, WeaponValuationResult> result = HashMap.newHashMap(records.size());
        for (TornAuctionOngoingDO item : records) {
            if (!TornConstants.ITEM_TYPE_WEAPON.equals(item.getItemType())) {
                continue;
            }
            valuationEngine.evaluate(paramResolver.toValuationInput(item), model)
                    .ifPresent(val -> result.put(item.getId(), val));
        }
        return result;
    }

    /**
     * 从返回记录中提取最新的快照同步时间。
     *
     * @param records 在拍挂单列表
     * @return 最新快照时间
     */
    private static LocalDateTime resolveLatestSnapshotTime(List<TornAuctionOngoingDO> records) {
        LocalDateTime latest = null;
        for (TornAuctionOngoingDO item : records) {
            LocalDateTime snapshot = item.getSnapshotTime();
            if (snapshot != null && (latest == null || snapshot.isAfter(latest))) {
                latest = snapshot;
            }
        }
        return latest;
    }
}
