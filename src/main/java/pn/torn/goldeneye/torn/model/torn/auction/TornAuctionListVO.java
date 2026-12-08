package pn.torn.goldeneye.torn.model.torn.auction;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import pn.torn.goldeneye.torn.model.common.TornRespMetaDataVO;

import java.util.List;

/**
 * Torn拍卖行列表响应参数
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.01.13
 */
@Data
public class TornAuctionListVO {
    /**
     * 拍卖信息列表
     */
    @JsonProperty("auctionhouse")
    private List<TornAuctionVO> auctionList;
    /**
     * 在拍快照生成时间戳（秒，仅 ongoing 类别返回）
     */
    @JsonProperty("auctionhouse_timestamp")
    private Long auctionhouseTimestamp;
    /**
     * 分页元数据
     */
    @JsonProperty("_metadata")
    private TornRespMetaDataVO metadata;
}