package pn.torn.goldeneye.repository.dao.vip;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Repository;
import pn.torn.goldeneye.repository.mapper.vip.VipNoticeConfigMapper;
import pn.torn.goldeneye.repository.model.user.TornUserDO;
import pn.torn.goldeneye.repository.model.vip.VipNoticeConfigDO;

import java.time.LocalDate;
import java.util.List;

/**
 * VIP提醒设置持久层类
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.05.11
 */
@Repository
public class VipNoticeConfigDAO extends ServiceImpl<VipNoticeConfigMapper, VipNoticeConfigDO> {
    /**
     * 获取一个配置，如果没有就创建他
     */
    public VipNoticeConfigDO getOrCreate(TornUserDO user) {
        VipNoticeConfigDO config = lambdaQuery().eq(VipNoticeConfigDO::getUserId, user.getId()).one();
        if (config == null) {
            config = new VipNoticeConfigDO(user.getId(), user.getQqId());
            save(config);
        }

        return config;
    }

    /**
     * 原子开启指定提醒类型的位掩码。
     * <p>
     * 由数据库执行按位或运算，避免先读后写导致的并发更新丢失。
     *
     * @param id  提醒配置主键ID
     * @param bit 提醒类型位掩码
     * @return 受影响行数
     */
    public int enableBit(Long id, int bit) {
        return baseMapper.enableBit(id, bit);
    }

    /**
     * 原子关闭指定提醒类型的位掩码。
     * <p>
     * 由数据库执行按位与取反运算，仅清除指定位，不影响其他提醒类型。
     *
     * @param id  提醒配置主键ID
     * @param bit 提醒类型位掩码
     * @return 受影响行数
     */
    public int disableBit(Long id, int bit) {
        return baseMapper.disableBit(id, bit);
    }

    /**
     * 查询启用指定位掩码且处于有效订阅期内的提醒QQ号列表。
     * <p>
     * 有效订阅期为 start_date 至 end_date 均包含今天；结果按QQ号升序去重。
     *
     * @param bit   提醒类型位掩码
     * @param today 业务日期
     * @return 升序去重后的QQ号列表
     */
    public List<Long> selectActiveQqIdsByBit(int bit, LocalDate today) {
        return baseMapper.selectActiveQqIdsByBit(bit, today);
    }
}
