package pn.torn.goldeneye.torn.service.stocks.alert.notice.mention;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 股票通知冻结投递快照 - 一次冻结、后续重试原样复用的正文与被@QQ号列表。
 * <p>
 * {@code atQqIds} 在构造时归一化: null 归一为空表、过滤 null 与非正数、去重保序并保存不可变副本。
 * 归一化只在进入冻结快照时发生一次,自动重发只读取冻结结果,不因成员后续退订而改变。
 *
 * @param messageText 已冻结的最终消息正文
 * @param atQqIds     已冻结的被@QQ号列表(正整数,去重保序,不可变)
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
public record StockNoticeDeliverySnapshot(String messageText, List<Long> atQqIds) {
    /**
     * 归一化被@QQ号列表,保证非空、仅正整数、去重保序且不可变。
     */
    public StockNoticeDeliverySnapshot {
        Set<Long> normalized = new LinkedHashSet<>();
        if (atQqIds != null) {
            for (Long qqId : atQqIds) {
                if (qqId != null && qqId > 0) {
                    normalized.add(qqId);
                }
            }
        }
        atQqIds = List.copyOf(new ArrayList<>(normalized));
    }
}
