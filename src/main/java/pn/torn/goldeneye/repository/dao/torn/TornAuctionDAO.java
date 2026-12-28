package pn.torn.goldeneye.repository.dao.torn;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Repository;
import pn.torn.goldeneye.repository.mapper.torn.TornAuctionMapper;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver.AuctionFilterColumns;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver.AuctionFilterQuery;

import java.util.List;

/**
 * Torn拍卖持久层类
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.01.13
 */
@Repository
public class TornAuctionDAO extends ServiceImpl<TornAuctionMapper, TornAuctionDO> {
    /**
     * 历史成交表通用筛选列映射
     */
    private static final AuctionFilterColumns<TornAuctionDO> FILTER_COLUMNS = new AuctionFilterColumns<>(
            TornAuctionDO::getBonus1Title,
            TornAuctionDO::getBonus1Value,
            TornAuctionDO::getBonus2Title,
            TornAuctionDO::getBonus2Value,
            TornAuctionDO::getItemName,
            TornAuctionDO::getItemRarity,
            TornAuctionDO::getWeaponCategory);

    /**
     * 按通用过滤条件查询近期历史成交记录（按成交时间倒序）。
     *
     * @param query 过滤条件
     * @param limit 最多返回条数
     * @return 历史成交列表
     */
    public List<TornAuctionDO> queryHistoryList(AuctionFilterQuery query, int limit) {
        var wrapper = lambdaQuery();
        AuctionQueryParamResolver.applyFilter(wrapper, query, FILTER_COLUMNS);
        Page<TornAuctionDO> page = wrapper
                .orderByDesc(TornAuctionDO::getFinishTime)
                .page(new Page<>(1, limit));
        return page.getRecords();
    }

    /**
     * 查询同武器含指定单特效的近期成交记录（按成交时间倒序）。
     *
     * @param itemName  武器全名
     * @param bonusName 特效全名
     * @param limit     最多返回条数
     * @return 历史成交列表
     */
    public List<TornAuctionDO> queryRecentByWeaponAndBonus(String itemName, String bonusName, int limit) {
        Page<TornAuctionDO> page = lambdaQuery()
                .eq(TornAuctionDO::getItemName, itemName)
                .and(wrapper -> wrapper.eq(TornAuctionDO::getBonus1Title, bonusName)
                        .or().eq(TornAuctionDO::getBonus2Title, bonusName))
                .orderByDesc(TornAuctionDO::getFinishTime)
                .page(new Page<>(1, limit));
        return page.getRecords();
    }

    /**
     * 查询同武器同时含两条特效的近期成交记录（按成交时间倒序）。
     *
     * @param itemName 武器全名
     * @param first    特效1全名
     * @param second   特效2全名
     * @param limit    最多返回条数
     * @return 历史成交列表
     */
    public List<TornAuctionDO> queryRecentByWeaponAndDualBonus(String itemName, String first, String second,
                                                               int limit) {
        Page<TornAuctionDO> page = lambdaQuery()
                .eq(TornAuctionDO::getItemName, itemName)
                .and(wrapper -> wrapper
                        .or(w -> w.eq(TornAuctionDO::getBonus1Title, first)
                                .eq(TornAuctionDO::getBonus2Title, second))
                        .or(w -> w.eq(TornAuctionDO::getBonus1Title, second)
                                .eq(TornAuctionDO::getBonus2Title, first)))
                .orderByDesc(TornAuctionDO::getFinishTime)
                .page(new Page<>(1, limit));
        return page.getRecords();
    }
}
