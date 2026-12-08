package pn.torn.goldeneye.repository.dao.torn;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Repository;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.repository.mapper.torn.TornAuctionOngoingMapper;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver.AuctionFilterQuery;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Torn当前在拍拍卖行持久层类
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Repository
public class TornAuctionOngoingDAO extends ServiceImpl<TornAuctionOngoingMapper, TornAuctionOngoingDO> {
    /**
     * 按内部滚动短编号查询挂单记录（含截标宽限期内记录）。
     *
     * @param shortId 内部滚动短编号
     * @return 命中的挂单记录，不存在时返回 null
     */
    public TornAuctionOngoingDO queryByShortId(int shortId) {
        return lambdaQuery()
                .eq(TornAuctionOngoingDO::getShortId, shortId)
                .last("LIMIT 1")
                .one();
    }

    /**
     * 查询当前表中最近一次快照同步时间。
     *
     * @return 最近同步时间，表为空时返回 null
     */
    public LocalDateTime queryLatestSnapshotTime() {
        TornAuctionOngoingDO latest = lambdaQuery()
                .select(TornAuctionOngoingDO::getSnapshotTime)
                .orderByDesc(TornAuctionOngoingDO::getSnapshotTime)
                .last("LIMIT 1")
                .one();
        return latest == null ? null : latest.getSnapshotTime();
    }

    /**
     * 按过滤条件查询当前仍在拍且未到截标时间的挂单列表（按截标时间升序）。
     *
     * @param query 过滤条件，为 null 表示不限条件查询即将截标的前 limit 条
     * @param now   统一当前时间
     * @param limit 最多返回条数
     * @return 命中的在拍挂单列表
     */
    public List<TornAuctionOngoingDO> queryOngoingList(AuctionFilterQuery query, LocalDateTime now, int limit) {
        var wrapper = lambdaQuery()
                .eq(TornAuctionOngoingDO::getStatus, TornAuctionOngoingDO.STATUS_ONGOING)
                .gt(TornAuctionOngoingDO::getEndTime, now);
        if (query != null) {
            List<String> bonus = query.bonus();
            int bonusValue = query.bonusValue();
            wrapper.and(!bonus.isEmpty() || bonusValue > 0, w -> w.or(
                                    b1 -> b1.in(!bonus.isEmpty(), TornAuctionOngoingDO::getBonus1Title, bonus)
                                            .and(bonusValue > 0, v1 -> v1.ge(TornAuctionOngoingDO::getBonus1Value, bonusValue)))
                            .or(b2 -> b2.in(!bonus.isEmpty(), TornAuctionOngoingDO::getBonus2Title, bonus)
                                    .and(bonusValue > 0, v2 -> v2.ge(TornAuctionOngoingDO::getBonus2Value, bonusValue))))
                    .in(!query.itemName().isEmpty(), TornAuctionOngoingDO::getItemName, query.itemName())
                    .eq(StringUtils.hasText(query.rarity()), TornAuctionOngoingDO::getItemRarity, query.rarity())
                    .eq(StringUtils.hasText(query.category()), TornAuctionOngoingDO::getWeaponCategory, query.category());
        }
        Page<TornAuctionOngoingDO> page = wrapper
                .orderByAsc(TornAuctionOngoingDO::getEndTime)
                .orderByAsc(TornAuctionOngoingDO::getId)
                .page(new Page<>(1, limit));
        return page.getRecords();
    }

    /**
     * 物理清理超过宽限期的已截标挂单行。
     *
     * @param ids 待物理删除的挂单ID列表
     * @return 实际删除行数
     */
    public int physicalDeleteByIds(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return 0;
        }
        return baseMapper.physicalDeleteByIds(ids);
    }
}
