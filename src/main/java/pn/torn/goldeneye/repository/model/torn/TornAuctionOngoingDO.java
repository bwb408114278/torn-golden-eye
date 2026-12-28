package pn.torn.goldeneye.repository.model.torn;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import pn.torn.goldeneye.repository.model.BaseDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Torn当前在拍拍卖行挂单表
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName(value = "torn_auction_ongoing", autoResultMap = true)
public class TornAuctionOngoingDO extends BaseDO {
    /**
     * 挂单状态：在拍中
     */
    public static final String STATUS_ONGOING = "ONGOING";
    /**
     * 挂单状态：已截标（宽限期内保留）
     */
    public static final String STATUS_ENDED = "ENDED";

    /**
     * Torn拍卖行挂单ID
     */
    private Long id;
    /**
     * 内部滚动短编号（1-9999循环分配，挂单上架周期内恒定不变）
     */
    private Integer shortId;
    /**
     * 挂单状态（ONGOING在拍 / ENDED刚截标宽限期内）
     */
    private String status;
    /**
     * 游戏内拍卖行所在页码（按同类在拍截标时间升序每10条一页，已截标置空）
     */
    private Integer pageNo;
    /**
     * 卖方ID
     */
    private Long sellerId;
    /**
     * 卖方名称
     */
    private String sellerName;
    /**
     * 当前最高出价人ID（无出价时为空）
     */
    private Long buyerId;
    /**
     * 当前最高出价人名称（无出价时为空）
     */
    private String buyerName;
    /**
     * 预计截标时间
     */
    private LocalDateTime endTime;
    /**
     * 当前最高出价
     */
    private Long price;
    /**
     * 当前竞价次数
     */
    private Integer bids;
    /**
     * 物品ID
     */
    private Integer itemId;
    /**
     * 物品UID
     */
    private Long itemUid;
    /**
     * 物品名称
     */
    private String itemName;
    /**
     * 物品类型（Weapon/Armor等）
     */
    private String itemType;
    /**
     * 物品子类型
     */
    private String itemSubType;
    /**
     * 武器槽位（Primary/Secondary/Melee/Temporary）
     */
    private String weaponCategory;
    /**
     * 物品稀有度（Red/Orange/Yellow/None）
     */
    private String itemRarity;
    /**
     * 武器伤害
     */
    private BigDecimal itemDamage;
    /**
     * 武器命中
     */
    private BigDecimal itemAccuracy;
    /**
     * 护甲值
     */
    private BigDecimal itemArmor;
    /**
     * 物品品质
     */
    private BigDecimal itemQuality;
    /**
     * 所有加成名称（逗号分隔）
     */
    private String bonuses;
    /**
     * 加成1 ID
     */
    private Integer bonus1Id;
    /**
     * 加成1名称
     */
    private String bonus1Title;
    /**
     * 加成1数值
     */
    private Integer bonus1Value;
    /**
     * 加成1描述
     */
    private String bonus1Desc;
    /**
     * 加成2 ID
     */
    private Integer bonus2Id;
    /**
     * 加成2名称
     */
    private String bonus2Title;
    /**
     * 加成2数值
     */
    private Integer bonus2Value;
    /**
     * 加成2描述
     */
    private String bonus2Desc;
    /**
     * 最近一次同步快照时间
     */
    private LocalDateTime snapshotTime;
}
