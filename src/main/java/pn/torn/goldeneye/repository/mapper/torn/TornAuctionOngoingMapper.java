package pn.torn.goldeneye.repository.mapper.torn;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;

import java.util.List;

/**
 * Torn当前在拍拍卖行数据库访问层
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Mapper
public interface TornAuctionOngoingMapper extends BaseMapper<TornAuctionOngoingDO> {
    /**
     * 物理删除已超过宽限期的在拍快照行，避免逻辑删除残余导致表膨胀与短ID回收受阻。
     *
     * @param ids 待物理删除的挂单ID列表
     * @return 实际删除行数
     */
    @Delete({
            "<script>",
            "DELETE FROM torn_auction_ongoing WHERE id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "</script>"
    })
    int physicalDeleteByIds(@Param("ids") List<Long> ids);
}
