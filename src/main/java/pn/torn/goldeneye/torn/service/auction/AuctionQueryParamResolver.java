package pn.torn.goldeneye.torn.service.auction;

import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationBonusInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationInput;
import pn.torn.goldeneye.utils.CharacterUtils;
import pn.torn.goldeneye.utils.NumberUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static pn.torn.goldeneye.constants.torn.TornAuctionConstants.*;

/**
 * 拍卖行查询与估价参数解析器
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
@Component
public class AuctionQueryParamResolver {
    /**
     * 候选歧义提示最多展示条数
     */
    private static final int MAX_CANDIDATE_PREVIEW = 6;

    /**
     * 将在拍挂单持久化对象转换为武器估值入参。
     *
     * @param ongoing 在拍挂单记录
     * @return 估值入参
     */
    public WeaponValuationInput toValuationInput(TornAuctionOngoingDO ongoing) {
        List<WeaponValuationBonusInput> bonuses = new ArrayList<>(2);
        if (StringUtils.hasText(ongoing.getBonus1Title()) && ongoing.getBonus1Value() != null) {
            bonuses.add(new WeaponValuationBonusInput(ongoing.getBonus1Title(), ongoing.getBonus1Value()));
        }
        if (StringUtils.hasText(ongoing.getBonus2Title()) && ongoing.getBonus2Value() != null) {
            bonuses.add(new WeaponValuationBonusInput(ongoing.getBonus2Title(), ongoing.getBonus2Value()));
        }
        return new WeaponValuationInput(ongoing.getItemName(), ongoing.getItemType(),
                ongoing.getItemDamage(), ongoing.getItemAccuracy(), bonuses);
    }

    /**
     * 按 {@code 特效:值#稀有度#物品/位置} 口径解析过滤条件。
     *
     * @param msg 不含指令名的纯参数文本
     * @return 解析后的过滤条件
     */
    public AuctionFilterQuery parseFilterQuery(String msg) {
        String[] msgArray = msg.split("#");
        String[] bonusArray = msgArray.length > 0 ? msgArray[0].split(":") : new String[1];

        List<String> bonus = buildBonusCondition(bonusArray[0]);
        List<String> item = msgArray.length > 2 ? buildItemCondition(msgArray[2]) : List.of();
        String category = msgArray.length > 2 ? buildCategoryCondition(msgArray[2]) : "";
        if (CollectionUtils.isEmpty(bonus) && CollectionUtils.isEmpty(item) && !StringUtils.hasText(category)) {
            throw new BizException("特效和物品至少要有一个(物品缩写至少3个字母)");
        }

        int bonusValue = parseBonusValue(bonusArray);
        String rarity = msgArray.length > 1 ? buildRarityCondition(msgArray[1]) : "";
        return new AuctionFilterQuery(bonus, bonusValue, item, rarity, category);
    }

    /**
     * 构建物品条件列表（兼容套装别名展开与左起字母模糊匹配）。
     *
     * @param msg 物品参数，可为别名，也可为物品全名的左起若干字母
     * @return 参与 IN 查询的物品全名列表
     */
    public List<String> buildItemCondition(String msg) {
        if (!StringUtils.hasText(msg)) {
            return List.of();
        }

        String itemParam = normalize(msg);
        for (Map.Entry<String, String> entry : ITEM_ALAIS_MAP.entrySet()) {
            if (normalize(entry.getKey()).equals(itemParam)) {
                return expandItemName(entry.getValue());
            }
        }

        if ("日本刀".equals(msg.trim())) {
            return List.of("Kodachi", "Katana", "Yasukuni Sword", "Samurai Sword");
        }

        if (msg.trim().length() < 3) {
            return List.of();
        }

        List<String> resultList = new ArrayList<>();
        for (String itemName : ITEM_LIST) {
            if (normalize(itemName).startsWith(itemParam)) {
                resultList.add(itemName);
            }
        }
        return resultList;
    }

    /**
     * 将用户输入解析为估值模型收录的唯一武器全名。
     *
     * @param raw              用户输入的武器名或别名
     * @param validWeaponNames 模型收录的合法武器全名集合
     * @return 唯一命中的武器全名
     */
    public String resolveSingleWeaponName(String raw, Collection<String> validWeaponNames) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException("武器名称不能为空");
        }
        String normalized = normalize(raw);
        String aliasMatch = matchWeaponAlias(normalized, validWeaponNames);
        if (aliasMatch != null) {
            return aliasMatch;
        }
        for (String weapon : validWeaponNames) {
            if (normalize(weapon).equals(normalized)) {
                return weapon;
            }
        }
        List<String> prefixMatches = validWeaponNames.stream()
                .filter(name -> normalize(name).startsWith(normalized))
                .sorted()
                .toList();
        if (prefixMatches.size() == 1) {
            return prefixMatches.getFirst();
        }
        if (prefixMatches.size() > 1) {
            throw new BizException("武器名称匹配到多个型号，请写更完整: " + formatCandidates(prefixMatches));
        }
        throw new BizException("未识别的武器或模型暂未收录: " + raw.trim());
    }

    /**
     * 将用户输入解析为唯一特效标准名称。
     *
     * @param raw 用户输入的特效名或别名
     * @return 唯一命中的特效全名
     */
    public String resolveSingleBonusName(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException("特效名称不能为空");
        }
        String normalized = normalize(raw);
        for (Map.Entry<String, String> entry : BONUS_ALAIS_MAP.entrySet()) {
            if (normalize(entry.getKey()).equals(normalized)) {
                return entry.getValue();
            }
        }
        for (String bonus : BONUS_LIST) {
            if (normalize(bonus).equals(normalized)) {
                return bonus;
            }
        }
        List<String> matches = BONUS_LIST.stream()
                .filter(bonus -> normalize(bonus).startsWith(normalized))
                .sorted()
                .toList();
        if (matches.size() == 1) {
            return matches.getFirst();
        }
        if (matches.size() > 1) {
            throw new BizException("特效名称不唯一，请补充更完整名称: " + formatCandidates(matches));
        }
        throw new BizException("未识别的特效: " + raw.trim());
    }

    /**
     * 拼装筛选条件对应的可读标题核心片段。
     *
     * @param query 过滤条件
     * @return 标题片段
     */
    public String buildTitleSegment(AuctionFilterQuery query) {
        return query.rarityLabel()
                + (query.bonus().isEmpty() ? "" : String.join("/", query.bonus()))
                + (query.bonusValue() < 1 ? "" : "(" + query.bonusValue() + "以上)")
                + (query.itemName().isEmpty() ? "" : " " + String.join("/", query.itemName()))
                + (query.category().isEmpty() ? "" : query.category());
    }

    /**
     * 构建拍卖查询指令的标准格式引导文案。
     *
     * @param command   指令名
     * @param extraLine 额外说明行，可为空
     * @return 引导文案
     */
    public String buildFilterIntroMsg(String command, String extraLine) {
        String bonusAliases = String.join(", ", BONUS_ALAIS_MAP.keySet());
        String itemAliases = String.join(", ", ITEM_ALAIS_MAP.keySet());
        StringBuilder builder = new StringBuilder();
        builder.append("查询格式: g#").append(command).append("#特效:值#稀有度#物品/位置, 举例如下: ")
                .append("\ng#").append(command).append("#Revitalize, 查询所有的回E武器")
                .append("\ng#").append(command).append("#回E, 查询所有的回E武器")
                .append("\ng#").append(command).append("#回E:15, 查询15以上回E武器")
                .append("\ng#").append(command).append("#回E#橙, 查询所有橙色回E武器")
                .append("\ng#").append(command).append("#回E##副手, 查询所有回E副手")
                .append("\ng#").append(command).append("#emp##kod, 查询所有Empower的Kodachi")
                .append("\ng#").append(command).append("###EOD头, 查询所有EOD头")
                .append("\ng#").append(command).append("#:22##EOD头, 查询特效在22以上的EOD头");
        if (StringUtils.hasText(extraLine)) {
            builder.append('\n').append(extraLine);
        }
        builder.append("\n\n支持的特效别名如下: \n").append(bonusAliases).append(", 穿甲, 破甲")
                .append("\n支持的物品别名如下, 全名时左起字母匹配可模糊查询: \n").append(itemAliases).append(", 日本刀");
        return builder.toString();
    }

    /**
     * 构建特效过滤条件列表。
     *
     * @param msg 特效名或别名
     * @return 命中的特效标准名列表
     */
    private List<String> buildBonusCondition(String msg) {
        if (!StringUtils.hasText(msg)) {
            return List.of();
        }
        String bonusParam = normalize(msg);
        for (Map.Entry<String, String> entry : BONUS_ALAIS_MAP.entrySet()) {
            if (normalize(entry.getKey()).equals(bonusParam)) {
                return List.of(entry.getValue());
            }
        }
        if ("穿甲".equals(msg.trim()) || "破甲".equals(msg.trim())) {
            return List.of(BONUS_PUNCTURE, BONUS_PENETRATE);
        }
        List<String> resultList = new ArrayList<>();
        for (String bonus : BONUS_LIST) {
            if (normalize(bonus).startsWith(bonusParam)) {
                resultList.add(bonus);
            }
        }
        if (resultList.isEmpty()) {
            throw new BizException("未识别的特效");
        }
        return resultList;
    }

    /**
     * 解析特效阈值。
     *
     * @param bonusArray 按冒号拆分的特效段
     * @return 阈值整数，未传返回 0
     */
    private int parseBonusValue(String[] bonusArray) {
        if (bonusArray.length <= 1) {
            return 0;
        }
        if (!NumberUtils.isInt(bonusArray[1])) {
            throw new BizException("特效数值必须为数字");
        }
        return Integer.parseInt(bonusArray[1]);
    }

    /**
     * 解析武器槽位条件。
     *
     * @param msg 物品/位置参数
     * @return 槽位标准名，未命中返回空串
     */
    private String buildCategoryCondition(String msg) {
        if (!StringUtils.hasText(msg)) {
            return "";
        }
        String trimmed = msg.trim();
        if (CATEGORY_ALAIS_MAP.containsKey(trimmed)) {
            return CATEGORY_ALAIS_MAP.get(trimmed);
        }
        String upper = trimmed.toUpperCase();
        if ("PRIMARY".equals(upper) || "SECONDARY".equals(upper) || "MELEE".equals(upper)) {
            return CharacterUtils.capitalFirstLetter(trimmed);
        }
        return "";
    }

    /**
     * 解析稀有度条件。
     *
     * @param msg 稀有度参数
     * @return 稀有度标准名
     */
    private String buildRarityCondition(String msg) {
        if (!StringUtils.hasText(msg)) {
            return "";
        }
        String trimmed = msg.trim();
        if (RARITYT_ALAIS_MAP.containsKey(trimmed)) {
            return RARITYT_ALAIS_MAP.get(trimmed);
        }
        String upper = trimmed.toUpperCase();
        if ("RED".equals(upper) || "ORANGE".equals(upper) || "YELLOW".equals(upper)) {
            return CharacterUtils.capitalFirstLetter(trimmed);
        }
        throw new BizException("未识别的稀有度");
    }

    /**
     * 展开套装别名为该套装全部部位。
     *
     * @param itemName 别名映射到的物品名或套装基名
     * @return 物品全名列表
     */
    private List<String> expandItemName(String itemName) {
        if (ITEM_LIST.contains(itemName)) {
            return List.of(itemName);
        }
        List<String> setItems = ITEM_LIST.stream()
                .filter(name -> name.startsWith(itemName + " "))
                .toList();
        return setItems.isEmpty() ? List.of(itemName) : setItems;
    }

    /**
     * 匹配武器别名并校验是否落在模型收录集合中。
     *
     * @param normalized       标准化输入
     * @param validWeaponNames 合法武器全名集合
     * @return 命中的武器全名，未命中别名返回 null
     */
    private static String matchWeaponAlias(String normalized, Collection<String> validWeaponNames) {
        for (Map.Entry<String, String> entry : ITEM_ALAIS_MAP.entrySet()) {
            if (normalize(entry.getKey()).equals(normalized)) {
                String mapped = entry.getValue();
                if (validWeaponNames.contains(mapped)) {
                    return mapped;
                }
                throw new BizException("模型仅覆盖武器，暂不支持: " + mapped);
            }
        }
        return null;
    }

    /**
     * 格式化候选提示列表。
     *
     * @param candidates 候选列表
     * @return 逗号分隔文本
     */
    private static String formatCandidates(List<String> candidates) {
        if (candidates.size() <= MAX_CANDIDATE_PREVIEW) {
            return String.join(", ", candidates);
        }
        return String.join(", ", candidates.subList(0, MAX_CANDIDATE_PREVIEW)) + " 等" + candidates.size() + "项";
    }

    /**
     * 标准化匹配键（去空格并转大写）。
     *
     * @param text 原文本
     * @return 标准化文本
     */
    private static String normalize(String text) {
        return text.trim().toUpperCase().replace(" ", "");
    }

    /**
     * 将通用拍卖筛选条件应用到指定表的 MyBatis-Plus 链式查询包装器上，
     * 供 {@code torn_auction} 与 {@code torn_auction_ongoing} 共同复用，避免重复拼接条件。
     *
     * @param wrapper 链式查询包装器
     * @param query   筛选条件，为 null 时不追加条件
     * @param columns 目标表的列访问器集合
     * @param <T>     实体类型
     */
    public static <T> void applyFilter(LambdaQueryChainWrapper<T> wrapper,
                                       AuctionFilterQuery query,
                                       AuctionFilterColumns<T> columns) {
        if (query == null) {
            return;
        }
        List<String> bonus = query.bonus();
        int bonusValue = query.bonusValue();
        wrapper.and(!bonus.isEmpty() || bonusValue > 0, w -> w.or(
                                b1 -> b1.in(!bonus.isEmpty(), columns.bonus1Title(), bonus)
                                        .and(bonusValue > 0, v1 -> v1.ge(columns.bonus1Value(), bonusValue)))
                        .or(b2 -> b2.in(!bonus.isEmpty(), columns.bonus2Title(), bonus)
                                .and(bonusValue > 0, v2 -> v2.ge(columns.bonus2Value(), bonusValue))))
                .in(!query.itemName().isEmpty(), columns.itemName(), query.itemName())
                .eq(StringUtils.hasText(query.rarity()), columns.itemRarity(), query.rarity())
                .eq(StringUtils.hasText(query.category()), columns.weaponCategory(), query.category());
    }

    /**
     * 拍卖筛选条件对应的目标表列访问器集合。
     *
     * @param bonus1Title    加成1名称列
     * @param bonus1Value    加成1数值列
     * @param bonus2Title    加成2名称列
     * @param bonus2Value    加成2数值列
     * @param itemName       物品名称列
     * @param itemRarity     物品稀有度列
     * @param weaponCategory 武器槽位列
     * @param <T>            实体类型
     */
    public record AuctionFilterColumns<T>(SFunction<T, String> bonus1Title,
                                          SFunction<T, Integer> bonus1Value,
                                          SFunction<T, String> bonus2Title,
                                          SFunction<T, Integer> bonus2Value,
                                          SFunction<T, String> itemName,
                                          SFunction<T, String> itemRarity,
                                          SFunction<T, String> weaponCategory) {
    }

    /**
     * 拍卖筛选条件值对象。
     *
     * @param bonus      特效标准名列表
     * @param bonusValue 特效数值下限，0表示不限
     * @param itemName   物品标准名列表
     * @param rarity     稀有度标准名（Red/Orange/Yellow或空串）
     * @param category   武器槽位标准名（Primary/Secondary/Melee或空串）
     */
    public record AuctionFilterQuery(
            List<String> bonus,
            int bonusValue,
            List<String> itemName,
            String rarity,
            String category) {
        /**
         * 返回稀有度中文前缀。
         *
         * @return 红/橙/黄或空串
         */
        public String rarityLabel() {
            return switch (rarity) {
                case "Red" -> "红";
                case "Orange" -> "橙";
                case "Yellow" -> "黄";
                default -> "";
            };
        }
    }
}
