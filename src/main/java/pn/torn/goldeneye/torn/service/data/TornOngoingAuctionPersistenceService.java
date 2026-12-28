package pn.torn.goldeneye.torn.service.data;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.constants.torn.SettingConstants;
import pn.torn.goldeneye.repository.dao.setting.SysSettingDAO;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.TornOngoingAuctionSyncSummary;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 当前在拍拍卖行增量持久化服务
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TornOngoingAuctionPersistenceService {
    /**
     * 滚动短编号上限（闭区间 1..9999）
     */
    static final int MAX_SHORT_ID = 9999;
    /**
     * 已截标挂单保留宽限期（小时）
     */
    static final long ENDED_GRACE_HOURS = 2L;

    private final TornAuctionOngoingDAO ongoingDao;
    private final SysSettingDAO settingDao;

    /**
     * 将本轮拉取到的全量在拍挂单按增量 Diff 落库，并返回同步统计摘要。
     *
     * @param fetchedList  本轮从Torn API拉取并算好页码的在拍挂单列表
     * @param snapshotTime 本轮同步快照时间
     * @return 增量同步结果摘要
     */
    @Transactional(rollbackFor = Exception.class)
    public TornOngoingAuctionSyncSummary applyIncrementalSync(List<TornAuctionOngoingDO> fetchedList,
                                                              LocalDateTime snapshotTime) {
        List<TornAuctionOngoingDO> existingList = ongoingDao.list();
        Map<Long, TornAuctionOngoingDO> existingById = indexById(existingList);
        Map<Long, TornAuctionOngoingDO> fetchedById = indexById(fetchedList);
        LocalDateTime purgeCutoff = snapshotTime.minusHours(ENDED_GRACE_HOURS);

        List<Long> purgeIds = collectPurgeIds(existingList, fetchedById, purgeCutoff);
        int purgedCount = ongoingDao.physicalDeleteByIds(purgeIds);
        Set<Long> purgedIdSet = new HashSet<>(purgeIds);

        Set<Integer> occupiedShortIds = collectOccupiedShortIds(existingList, purgedIdSet);
        int cursor = loadCursor();

        List<TornAuctionOngoingDO> toInsert = new ArrayList<>();
        List<TornAuctionOngoingDO> toUpdate = new ArrayList<>();
        for (TornAuctionOngoingDO incoming : fetchedList) {
            TornAuctionOngoingDO existing = existingById.get(incoming.getId());
            if (existing == null || purgedIdSet.contains(existing.getId())) {
                cursor = nextAvailableShortId(cursor, occupiedShortIds);
                incoming.setShortId(cursor);
                occupiedShortIds.add(cursor);
                toInsert.add(incoming);
            } else if (hasMutableFieldChanged(existing, incoming)) {
                incoming.setShortId(existing.getShortId());
                toUpdate.add(incoming);
            }
        }

        List<TornAuctionOngoingDO> newlyEnded = collectNewlyEnded(existingList, fetchedById, purgedIdSet, snapshotTime);
        toUpdate.addAll(newlyEnded);

        if (!toInsert.isEmpty()) {
            ongoingDao.saveBatch(toInsert);
        }
        if (!toUpdate.isEmpty()) {
            ongoingDao.updateBatchById(toUpdate);
        }
        settingDao.updateSetting(SettingConstants.KEY_AUCTION_ONGOING_SHORT_ID, String.valueOf(cursor));

        return new TornOngoingAuctionSyncSummary(
                fetchedList.size(),
                toInsert.size(),
                toUpdate.size() - newlyEnded.size(),
                newlyEnded.size(),
                purgedCount,
                snapshotTime);
    }

    /**
     * 按主键ID构建挂单映射。
     *
     * @param list 挂单列表
     * @return 按ID索引的映射
     */
    private static Map<Long, TornAuctionOngoingDO> indexById(List<TornAuctionOngoingDO> list) {
        Map<Long, TornAuctionOngoingDO> map = HashMap.newHashMap(list.size());
        for (TornAuctionOngoingDO item : list) {
            map.put(item.getId(), item);
        }
        return map;
    }

    /**
     * 收集需要物理清理的已超宽限期挂单ID。
     *
     * @param existingList 库内存量列表
     * @param fetchedById  本轮在拍映射
     * @param purgeCutoff  宽限期截止时间
     * @return 待清理ID列表
     */
    private static List<Long> collectPurgeIds(List<TornAuctionOngoingDO> existingList,
                                              Map<Long, TornAuctionOngoingDO> fetchedById,
                                              LocalDateTime purgeCutoff) {
        List<Long> purgeIds = new ArrayList<>();
        for (TornAuctionOngoingDO existing : existingList) {
            if (fetchedById.containsKey(existing.getId())) {
                continue;
            }
            if (isPastGracePeriod(existing, purgeCutoff)) {
                purgeIds.add(existing.getId());
            }
        }
        return purgeIds;
    }

    /**
     * 判断未出现在本轮在拍列表中的存量记录是否已超过截标宽限期。
     *
     * @param existing    库内存量记录
     * @param purgeCutoff 宽限期截止时间
     * @return 超过宽限期返回 true
     */
    private static boolean isPastGracePeriod(TornAuctionOngoingDO existing, LocalDateTime purgeCutoff) {
        if (existing.getEndTime() != null && !existing.getEndTime().isAfter(purgeCutoff)) {
            return true;
        }
        return TornAuctionOngoingDO.STATUS_ENDED.equals(existing.getStatus())
                && existing.getSnapshotTime() != null
                && !existing.getSnapshotTime().isAfter(purgeCutoff);
    }

    /**
     * 收集未被物理清理的存量记录所占用的短编号集合。
     *
     * @param existingList 库内存量列表
     * @param purgedIdSet  待清理ID集合
     * @return 已占用短编号集合
     */
    private static Set<Integer> collectOccupiedShortIds(List<TornAuctionOngoingDO> existingList,
                                                        Set<Long> purgedIdSet) {
        Set<Integer> occupied = HashSet.newHashSet(existingList.size());
        for (TornAuctionOngoingDO existing : existingList) {
            if (!purgedIdSet.contains(existing.getId()) && existing.getShortId() != null) {
                occupied.add(existing.getShortId());
            }
        }
        return occupied;
    }

    /**
     * 收集本轮消失且仍在宽限期内的挂单，标记为已截标。
     *
     * @param existingList 库内存量列表
     * @param fetchedById  本轮在拍映射
     * @param purgedIdSet  待清理ID集合
     * @param snapshotTime 本轮同步时间
     * @return 需标记为 ENDED 的记录列表
     */
    private static List<TornAuctionOngoingDO> collectNewlyEnded(List<TornAuctionOngoingDO> existingList,
                                                                Map<Long, TornAuctionOngoingDO> fetchedById,
                                                                Set<Long> purgedIdSet,
                                                                LocalDateTime snapshotTime) {
        List<TornAuctionOngoingDO> ended = new ArrayList<>();
        for (TornAuctionOngoingDO existing : existingList) {
            if (purgedIdSet.contains(existing.getId()) || fetchedById.containsKey(existing.getId())) {
                continue;
            }
            if (!TornAuctionOngoingDO.STATUS_ENDED.equals(existing.getStatus())) {
                existing.setStatus(TornAuctionOngoingDO.STATUS_ENDED);
                existing.setPageNo(null);
                existing.setSnapshotTime(snapshotTime);
                ended.add(existing);
            }
        }
        return ended;
    }

    /**
     * 判断存量在拍挂单的可变业务字段是否发生变化。
     *
     * @param existing 库内存量记录
     * @param incoming 本轮拉取记录
     * @return 任一可变字段变化返回 true
     */
    private static boolean hasMutableFieldChanged(TornAuctionOngoingDO existing, TornAuctionOngoingDO incoming) {
        return !Objects.equals(existing.getStatus(), incoming.getStatus())
                || !Objects.equals(existing.getPrice(), incoming.getPrice())
                || !Objects.equals(existing.getBids(), incoming.getBids())
                || !Objects.equals(existing.getBuyerId(), incoming.getBuyerId())
                || !Objects.equals(existing.getBuyerName(), incoming.getBuyerName())
                || !Objects.equals(existing.getEndTime(), incoming.getEndTime())
                || !Objects.equals(existing.getPageNo(), incoming.getPageNo());
    }

    /**
     * 从系统设置读取上次滚动短ID游标。
     *
     * @return 游标值（0..9999），非法或缺失时归零
     */
    private int loadCursor() {
        String raw = settingDao.querySettingValue(SettingConstants.KEY_AUCTION_ONGOING_SHORT_ID);
        if (!StringUtils.hasText(raw)) {
            return 0;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value < 0 || value > MAX_SHORT_ID ? 0 : value;
        } catch (NumberFormatException e) {
            log.warn("滚动短ID游标格式非法[{}]，已重置为0", raw);
            return 0;
        }
    }

    /**
     * 在 1..9999 范围内循环分配下一个未被占用的短编号。
     *
     * @param currentCursor 当前游标
     * @param occupied      已占用的短编号集合
     * @return 新分配的短编号
     * @throws IllegalStateException 1..9999 全部被占满时抛出
     */
    static int nextAvailableShortId(int currentCursor, Set<Integer> occupied) {
        int candidate = currentCursor;
        for (int attempt = 0; attempt < MAX_SHORT_ID; attempt++) {
            candidate = candidate >= MAX_SHORT_ID ? 1 : candidate + 1;
            if (!occupied.contains(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("在拍挂单滚动短ID空间(1-" + MAX_SHORT_ID + ")已耗尽");
    }
}
