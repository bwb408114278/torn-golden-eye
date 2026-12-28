package pn.torn.goldeneye.torn.service.stocks.alert.beta.subscription;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pn.torn.goldeneye.repository.dao.vip.VipNoticeConfigDAO;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.repository.model.vip.VipNoticeConfigDO;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * β策略换仓@提醒订阅服务 - 私聊订阅指令与通知冻结名单的唯一读写入口。
 * <p>
 * 零新增表:复用 {@code vip_notice_config.enable_types} 的 bit 64({@code 1 << 6}),
 * 与既有 {@code VipNoticeTypeEnum} 的 bit 1..32 完全正交,不修改既有枚举与提醒管理器。
 * 订阅与退订均通过数据库端原子位运算完成,不会覆盖或清除其他提醒类型的位。
 * <p>
 * 有效订阅名单口径与 {@code BaseVipMsgStrategy.isVip()} 对齐:永久VIP的
 * {@code vip_subscribe.end_date} 可为NULL,同样视为有效订阅。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockBetaSubscriptionService {
    /**
     * β策略换仓@提醒订阅位,与VipNoticeTypeEnum的bit 1..32完全正交。
     */
    public static final int STOCK_BETA_REBALANCE_BIT = 1 << 6;

    private final VipNoticeConfigDAO vipNoticeConfigDao;

    /**
     * 开启当前用户的β策略换仓@提醒订阅。
     * <p>
     * 已订阅时幂等返回false且不重复写库;未订阅时以原子位或开启bit 64并返回true。
     *
     * @param user 当前VIP用户
     * @return true表示本次新订阅;false表示此前已订阅
     */
    public boolean subscribe(TornUserDO user) {
        Objects.requireNonNull(user, "用户不能为空");
        VipNoticeConfigDO config = vipNoticeConfigDao.getOrCreate(user);
        int enableTypes = config.getEnableTypes() == null ? 0 : config.getEnableTypes();
        if ((enableTypes & STOCK_BETA_REBALANCE_BIT) != 0) {
            log.info("β策略换仓提醒-用户已订阅,幂等跳过: userId={}", user.getId());
            return false;
        }
        vipNoticeConfigDao.enableBit(config.getId(), STOCK_BETA_REBALANCE_BIT);
        log.info("β策略换仓提醒-新订阅完成: userId={}", user.getId());
        return true;
    }

    /**
     * 取消当前用户的β策略换仓@提醒订阅。
     * <p>
     * 配置不存在或bit 64未开启时幂等返回false且不写库;已开启时只清除bit 64并返回true,
     * 不影响bit 1..32的既有提醒设置。
     *
     * @param user 当前VIP用户
     * @return true表示本次成功退订;false表示当前未订阅或配置不存在
     */
    public boolean unsubscribe(TornUserDO user) {
        Objects.requireNonNull(user, "用户不能为空");
        VipNoticeConfigDO config = vipNoticeConfigDao.lambdaQuery()
                .eq(VipNoticeConfigDO::getUserId, user.getId())
                .one();
        if (config == null) {
            return false;
        }
        int enableTypes = config.getEnableTypes() == null ? 0 : config.getEnableTypes();
        if ((enableTypes & STOCK_BETA_REBALANCE_BIT) == 0) {
            return false;
        }
        vipNoticeConfigDao.disableBit(config.getId(), STOCK_BETA_REBALANCE_BIT);
        log.info("β策略换仓提醒-退订完成: userId={}", user.getId());
        return true;
    }

    /**
     * 查询指定业务日有效的β策略换仓@提醒订阅QQ号列表。
     *
     * @param today 业务日期
     * @return 过滤非正数、去重并升序排列的不可变QQ号列表
     */
    public List<Long> listActiveSubscriberQqIds(LocalDate today) {
        if (today == null) {
            return List.of();
        }
        List<Long> qqIds = vipNoticeConfigDao.selectActiveQqIdsByBit(STOCK_BETA_REBALANCE_BIT, today);
        if (qqIds == null || qqIds.isEmpty()) {
            return List.of();
        }
        return qqIds.stream()
                .filter(Objects::nonNull)
                .filter(qqId -> qqId > 0)
                .distinct()
                .sorted()
                .toList();
    }
}
