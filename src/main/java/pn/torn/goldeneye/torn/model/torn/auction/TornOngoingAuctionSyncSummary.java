package pn.torn.goldeneye.torn.model.torn.auction;

import java.time.LocalDateTime;

/**
 * 当前在拍拍卖行增量同步结果摘要。
 *
 * @param fetchedCount  本轮从Torn API拉取到的在拍挂单总数
 * @param insertedCount 本轮新增入库的挂单数
 * @param updatedCount  本轮字段变更并更新的存量挂单数
 * @param endedCount    本轮新标记为已截标的挂单数
 * @param purgedCount   本轮超过宽限期被物理清理的挂单数
 * @param snapshotTime  本轮同步快照时间
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
public record TornOngoingAuctionSyncSummary(
        int fetchedCount,
        int insertedCount,
        int updatedCount,
        int endedCount,
        int purgedCount,
        LocalDateTime snapshotTime) {
}
