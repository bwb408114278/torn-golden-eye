package pn.torn.goldeneye.torn.model.torn.auction;

import lombok.Data;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.repository.model.torn.TornItemsDO;
import pn.torn.goldeneye.torn.manager.torn.TornItemsManager;
import pn.torn.goldeneye.utils.CharacterUtils;
import pn.torn.goldeneye.utils.DateTimeUtils;

import java.time.LocalDateTime;

/**
 * Torn拍卖响应参数
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.01.13
 */
@Data
public class TornAuctionVO {
    /**
     * 拍卖ID
     */
    private long id;
    /**
     * 卖方
     */
    private TornAuctionUserVO seller;
    /**
     * 买方
     */
    private TornAuctionUserVO buyer;
    /**
     * 拍卖完成时间
     */
    private long timestamp;
    /**
     * 价格
     */
    private long price;
    /**
     * 竞价次数
     */
    private int bids;
    /**
     * 物品详情
     */
    private TornAuctionItemVO item;

    public TornAuctionDO convert2DO(TornItemsManager itemsManager) {
        TornAuctionDO auction = new TornAuctionDO();
        auction.setId(this.id);
        auction.setBuyerId(this.buyer.getId());
        auction.setBuyerName(this.buyer.getName());
        auction.setSellerId(this.seller.getId());
        auction.setSellerName(this.seller.getName());
        auction.setFinishTime(DateTimeUtils.convertToDateTime(this.timestamp));
        auction.setPrice(this.price);
        auction.setBids(this.bids);
        auction.setItemId(this.item.getId());
        auction.setItemName(this.item.getName());
        auction.setItemUid(this.item.getUid());
        auction.setItemType(this.item.getType());
        auction.setItemSubType(this.item.getSubType());
        auction.setWeaponCategory(TornConstants.ITEM_TYPE_WEAPON.equals(this.item.getType()) ?
                itemsManager.getMap().get(auction.getItemId()).getWeaponCategory() : null);

        auction.setItemRarity(StringUtils.hasText(this.item.getRarity()) ?
                CharacterUtils.capitalFirstLetter(this.item.getRarity())
                : "None");

        if (this.item.getStats() != null) {
            auction.setItemDamage(this.item.getStats().getDamage());
            auction.setItemAccuracy(this.item.getStats().getAccuracy());
            auction.setItemArmor(this.item.getStats().getArmor());
            auction.setItemQuality(this.item.getStats().getQuality());
        }

        if (!CollectionUtils.isEmpty(this.item.getBonuses())) {
            String bonuses = this.item.getBonuses().getFirst().getTitle();

            auction.setBonus1Id(this.item.getBonuses().getFirst().getId());
            auction.setBonus1Title(this.item.getBonuses().getFirst().getTitle());
            auction.setBonus1Value(this.item.getBonuses().getFirst().getValue());
            auction.setBonus1Desc(this.item.getBonuses().getFirst().getDescription());

            if (this.item.getBonuses().size() > 2) {
                throw new BizException("ID为" + this.id + "的拍卖，加成超过2个!");
            } else if (this.item.getBonuses().size() == 2) {
                bonuses = this.item.getBonuses().getFirst().getTitle() + "," + this.item.getBonuses().getLast().getTitle();

                auction.setBonus2Id(this.item.getBonuses().getLast().getId());
                auction.setBonus2Title(this.item.getBonuses().getLast().getTitle());
                auction.setBonus2Value(this.item.getBonuses().getLast().getValue());
                auction.setBonus2Desc(this.item.getBonuses().getLast().getDescription());
            }

            auction.setBonuses(bonuses);
        }

        return auction;
    }

    /**
     * 转换为当前在拍挂单持久化对象，兼容无出价时买方为空及物品字典缺失的场景。
     *
     * @param itemsManager 物品字典管理器
     * @param snapshotTime 本轮同步快照时间
     * @return 在拍挂单对象
     */
    public TornAuctionOngoingDO convert2OngoingDO(TornItemsManager itemsManager, LocalDateTime snapshotTime) {
        TornAuctionOngoingDO ongoing = new TornAuctionOngoingDO();
        ongoing.setId(this.id);
        ongoing.setStatus(TornAuctionOngoingDO.STATUS_ONGOING);
        ongoing.setSellerId(this.seller == null ? 0L : this.seller.getId());
        ongoing.setSellerName(this.seller == null ? "" : this.seller.getName());
        if (this.buyer != null) {
            ongoing.setBuyerId(this.buyer.getId());
            ongoing.setBuyerName(this.buyer.getName());
        }
        ongoing.setEndTime(DateTimeUtils.convertToDateTime(this.timestamp));
        ongoing.setPrice(this.price);
        ongoing.setBids(this.bids);
        ongoing.setSnapshotTime(snapshotTime);
        fillOngoingItemFields(ongoing, itemsManager);
        fillOngoingBonuses(ongoing);
        return ongoing;
    }

    /**
     * 填充在拍挂单的物品与面板字段。
     *
     * @param ongoing      在拍挂单对象
     * @param itemsManager 物品字典管理器
     */
    private void fillOngoingItemFields(TornAuctionOngoingDO ongoing, TornItemsManager itemsManager) {
        ongoing.setItemId(this.item.getId());
        ongoing.setItemName(this.item.getName());
        ongoing.setItemUid(this.item.getUid());
        ongoing.setItemType(this.item.getType());
        ongoing.setItemSubType(this.item.getSubType());
        ongoing.setWeaponCategory(resolveWeaponCategory(itemsManager));
        ongoing.setItemRarity(StringUtils.hasText(this.item.getRarity())
                ? CharacterUtils.capitalFirstLetter(this.item.getRarity())
                : "None");
        if (this.item.getStats() != null) {
            ongoing.setItemDamage(this.item.getStats().getDamage());
            ongoing.setItemAccuracy(this.item.getStats().getAccuracy());
            ongoing.setItemArmor(this.item.getStats().getArmor());
            ongoing.setItemQuality(this.item.getStats().getQuality());
        }
    }

    /**
     * 从本地物品字典解析武器槽位。
     *
     * @param itemsManager 物品字典管理器
     * @return 武器槽位，非武器或字典未命中时返回 null
     */
    private String resolveWeaponCategory(TornItemsManager itemsManager) {
        if (!TornConstants.ITEM_TYPE_WEAPON.equals(this.item.getType()) || itemsManager == null) {
            return null;
        }
        TornItemsDO itemMeta = itemsManager.getMap().get(this.item.getId());
        return itemMeta == null ? null : itemMeta.getWeaponCategory();
    }

    /**
     * 填充在拍挂单的特效字段。
     *
     * @param ongoing 在拍挂单对象
     */
    private void fillOngoingBonuses(TornAuctionOngoingDO ongoing) {
        if (CollectionUtils.isEmpty(this.item.getBonuses())) {
            return;
        }
        TornAuctionItemBonusVO first = this.item.getBonuses().getFirst();
        ongoing.setBonus1Id(first.getId());
        ongoing.setBonus1Title(first.getTitle());
        ongoing.setBonus1Value(first.getValue());
        ongoing.setBonus1Desc(first.getDescription());
        if (this.item.getBonuses().size() > 2) {
            throw new BizException("ID为" + this.id + "的拍卖，加成超过2个!");
        }
        if (this.item.getBonuses().size() == 2) {
            TornAuctionItemBonusVO second = this.item.getBonuses().getLast();
            ongoing.setBonus2Id(second.getId());
            ongoing.setBonus2Title(second.getTitle());
            ongoing.setBonus2Value(second.getValue());
            ongoing.setBonus2Desc(second.getDescription());
            ongoing.setBonuses(first.getTitle() + "," + second.getTitle());
            return;
        }
        ongoing.setBonuses(first.getTitle());
    }
}
