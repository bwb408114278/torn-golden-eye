package pn.torn.goldeneye.repository.mapper.vip;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import pn.torn.goldeneye.repository.model.vip.VipNoticeConfigDO;

import java.time.LocalDate;
import java.util.List;

/**
 * VIP提醒设置数据库访问层
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.05.11
 */
@Mapper
public interface VipNoticeConfigMapper extends BaseMapper<VipNoticeConfigDO> {
    /**
     * 原子开启指定提醒类型的位掩码。
     *
     * @param id  提醒配置主键ID
     * @param bit 提醒类型位掩码
     * @return 受影响行数
     */
    int enableBit(@Param("id") Long id, @Param("bit") int bit);

    /**
     * 原子关闭指定提醒类型的位掩码。
     *
     * @param id  提醒配置主键ID
     * @param bit 提醒类型位掩码
     * @return 受影响行数
     */
    int disableBit(@Param("id") Long id, @Param("bit") int bit);

    /**
     * 查询启用指定位掩码且处于有效订阅期内的提醒QQ号列表。
     *
     * @param bit   提醒类型位掩码
     * @param today 业务日期
     * @return 升序去重后的QQ号列表
     */
    List<Long> selectActiveQqIdsByBit(@Param("bit") int bit, @Param("today") LocalDate today);
}
