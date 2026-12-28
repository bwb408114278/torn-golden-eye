package pn.torn.goldeneye.napcat.strategy.auction;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;
import pn.torn.goldeneye.base.exception.BizException;
import pn.torn.goldeneye.constants.bot.BotCommands;
import pn.torn.goldeneye.constants.torn.TornAuctionConstants;
import pn.torn.goldeneye.constants.torn.TornConstants;
import pn.torn.goldeneye.napcat.receive.msg.QqRecMsgSender;
import pn.torn.goldeneye.napcat.send.msg.param.ImageQqMsg;
import pn.torn.goldeneye.napcat.send.msg.param.QqMsgParam;
import pn.torn.goldeneye.napcat.send.msg.param.TextQqMsg;
import pn.torn.goldeneye.napcat.strategy.base.SmthMsgStrategy;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionDAO;
import pn.torn.goldeneye.repository.dao.torn.TornAuctionOngoingDAO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionDO;
import pn.torn.goldeneye.repository.model.torn.TornAuctionOngoingDO;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationBonusInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationInput;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationModel;
import pn.torn.goldeneye.torn.model.torn.auction.valuation.WeaponValuationResult;
import pn.torn.goldeneye.torn.service.auction.AuctionQueryParamResolver;
import pn.torn.goldeneye.torn.service.auction.image.AuctionTableDocumentAssembler;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationEngine;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationFormatter;
import pn.torn.goldeneye.torn.service.auction.valuation.WeaponValuationModelLoader;
import pn.torn.goldeneye.utils.DateTimeUtils;
import pn.torn.goldeneye.utils.NumberUtils;
import pn.torn.goldeneye.utils.image.document.TableDocument;
import pn.torn.goldeneye.utils.image.render.TableImageRenderer;

import java.math.BigDecimal;
import java.util.*;

/**
 * 武器估价策略实现类
 *
 * <p>支持两种输入形态：
 * 1) 内部滚动短ID直查：{@code g#武器估价#105}；
 * 2) 井号分隔手工输入：{@code g#武器估价#武器#伤害#命中#特效1:值[#特效2:值]}。
 * 输出采用图文混发：文本展示模型参考价与强度，图片附带本地历史库同类成交前10条参考。</p>
 *
 * @author Bai
 * @version 1.9.10
 * @since 2026.12.08
 */
@Component
@RequiredArgsConstructor
public class WeaponValuationStrategyImpl extends SmthMsgStrategy {
    /**
     * 附带历史同类成交参考最大条数
     */
    private static final int HISTORY_REFERENCE_LIMIT = 10;

    /**
     * 白板武器拦截提示文案
     */
    private static final String WHITEBOARD_REJECT_MSG =
            "白板武器无法上架拍卖行，请至少填写 1 个特效，例: g#" + BotCommands.WEAPON_VALUATION + "#arma#70#65#spec:15";

    private final WeaponValuationModelLoader modelLoader;
    private final WeaponValuationEngine valuationEngine;
    private final WeaponValuationFormatter valuationFormatter;
    private final AuctionQueryParamResolver paramResolver;
    private final TornAuctionOngoingDAO ongoingDao;
    private final TornAuctionDAO auctionDao;
    private final AuctionTableDocumentAssembler tableAssembler;
    private final TableImageRenderer tableImageRenderer;

    @Override
    public String getCommand() {
        return BotCommands.WEAPON_VALUATION;
    }

    @Override
    public String getCommandDescription() {
        return "武器估价与近期同类成交参考";
    }

    @Override
    public List<? extends QqMsgParam<?>> handle(long groupId, QqRecMsgSender sender, String msg) {
        if (!StringUtils.hasText(msg)) {
            return super.buildTextMsg(buildFormatIntroMsg());
        }
        WeaponValuationModel model = modelLoader.getModel()
                .orElseThrow(() -> new BizException("武器估值模型未就绪，暂不可用"));

        String trimmed = msg.trim();
        ResolvedRequest resolved = resolveRequest(trimmed, model);
        Optional<WeaponValuationResult> evaluated = valuationEngine.evaluate(resolved.input(), model);
        if (evaluated.isEmpty()) {
            return super.buildTextMsg("暂无法为 " + resolved.input().itemName()
                    + " 估价（型号、面板或包含的特效未被模型收录）");
        }

        WeaponValuationResult result = evaluated.get();
        String text = valuationFormatter.formatValuationText(resolved.input(), result, resolved.extraContext());
        return buildMixedReply(text, resolved.input());
    }

    /**
     * 按纯参数形态解析为估价输入（短ID直查或手工面板输入）。
     *
     * @param msg   已去除首尾空白的参数文本
     * @param model 已加载的估值模型
     * @return 解析后的估价请求
     */
    private ResolvedRequest resolveRequest(String msg, WeaponValuationModel model) {
        String[] parts = msg.split("#", -1);
        if (parts.length == 1 && NumberUtils.isInt(parts[0].trim())) {
            return resolveByShortId(Integer.parseInt(parts[0].trim()));
        }
        if (parts.length == 3) {
            throw new BizException(WHITEBOARD_REJECT_MSG);
        }
        if (parts.length < 4 || parts.length > 5) {
            throw new BizException("参数格式有误，示例: g#" + BotCommands.WEAPON_VALUATION
                    + "#arma#70#65#spec:15#ass:70 或 g#" + BotCommands.WEAPON_VALUATION + "#编号");
        }
        return resolveByManualParams(parts, model);
    }

    /**
     * 按当前在拍表的内部滚动短ID解析估价请求。
     *
     * @param shortId 内部滚动短编号
     * @return 解析后的估价请求
     */
    private ResolvedRequest resolveByShortId(int shortId) {
        if (shortId <= 0) {
            throw new BizException("在拍编号必须为正整数");
        }
        TornAuctionOngoingDO ongoing = ongoingDao.queryByShortId(shortId);
        if (ongoing == null) {
            throw new BizException("未找到编号 #" + shortId + " 的在拍挂单，请先发送 g#"
                    + BotCommands.AUCTION_CURRENT + " 查看最新编号");
        }
        if (!TornConstants.ITEM_TYPE_WEAPON.equals(ongoing.getItemType())) {
            throw new BizException("#" + shortId + " " + ongoing.getItemName() + " 不是武器，模型仅支持武器估价");
        }
        WeaponValuationInput input = paramResolver.toValuationInput(ongoing);
        if (input.bonuses().isEmpty()) {
            throw new BizException("#" + shortId + " " + ongoing.getItemName() + " 无武器特效，暂不支持估价");
        }
        return new ResolvedRequest(input, buildOngoingContext(ongoing));
    }

    /**
     * 按井号分隔的手工面板参数解析估价请求。
     *
     * @param parts 拆段后的参数数组（长度 4..5）
     * @param model 已加载的估值模型
     * @return 解析后的估价请求
     */
    private ResolvedRequest resolveByManualParams(String[] parts, WeaponValuationModel model) {
        String weaponName = paramResolver.resolveSingleWeaponName(parts[0], model.modelsByName().keySet());
        BigDecimal damage = parsePositiveDecimal(parts[1], "伤害");
        BigDecimal accuracy = parsePositiveDecimal(parts[2], "命中");
        List<WeaponValuationBonusInput> bonuses = parseManualBonuses(parts);
        if (bonuses.isEmpty()) {
            throw new BizException(WHITEBOARD_REJECT_MSG);
        }
        WeaponValuationInput input = new WeaponValuationInput(
                weaponName, TornConstants.ITEM_TYPE_WEAPON, damage, accuracy, bonuses);
        return new ResolvedRequest(input, null);
    }

    /**
     * 解析手工输入中的 1~2 条 {@code 特效:数值} 参数。
     *
     * @param parts 参数数组
     * @return 解析后的特效列表
     */
    private List<WeaponValuationBonusInput> parseManualBonuses(String[] parts) {
        List<WeaponValuationBonusInput> bonuses = new ArrayList<>(2);
        Set<String> seenTypes = HashSet.newHashSet(2);
        for (int index = 3; index < parts.length; index++) {
            if (!StringUtils.hasText(parts[index])) {
                continue;
            }
            WeaponValuationBonusInput bonus = parseSingleBonus(parts[index]);
            if (!seenTypes.add(bonus.type())) {
                throw new BizException("不能重复填写相同特效: " + bonus.type());
            }
            bonuses.add(bonus);
        }
        return bonuses;
    }

    /**
     * 解析单条 {@code 特效:数值} 文本。
     *
     * @param raw 原始特效参数
     * @return 特效输入对象
     */
    private WeaponValuationBonusInput parseSingleBonus(String raw) {
        String[] pair = raw.trim().split(":");
        if (pair.length != 2 || !StringUtils.hasText(pair[0]) || !NumberUtils.isInt(pair[1].trim())) {
            throw new BizException("特效格式应为 特效:数值，例如 spec:15 或 回E:16");
        }
        int value = Integer.parseInt(pair[1].trim());
        if (value <= 0) {
            throw new BizException("特效数值必须大于0");
        }
        String bonusType = paramResolver.resolveSingleBonusName(pair[0]);
        return new WeaponValuationBonusInput(bonusType, value);
    }

    /**
     * 解析伤害或命中正数值。
     *
     * @param raw   原始数字文本
     * @param label 字段中文名
     * @return 正数 BigDecimal
     */
    private static BigDecimal parsePositiveDecimal(String raw, String label) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(label + "不能为空");
        }
        try {
            BigDecimal value = new BigDecimal(raw.trim());
            if (value.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException(label + "必须大于0");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new BizException(label + "必须为有效数字");
        }
    }

    /**
     * 拼装来自在拍编号查询的附加实时上下文。
     *
     * @param ongoing 在拍挂单记录
     * @return 附加文本
     */
    private static String buildOngoingContext(TornAuctionOngoingDO ongoing) {
        long price = ongoing.getPrice() == null ? 0L : ongoing.getPrice();
        int bids = ongoing.getBids() == null ? 0 : ongoing.getBids();
        String statusText;
        if (TornAuctionOngoingDO.STATUS_ENDED.equals(ongoing.getStatus())) {
            statusText = "已截标（宽限期保留）";
        } else {
            String pageText = ongoing.getPageNo() == null ? "?" : String.valueOf(ongoing.getPageNo());
            statusText = "拍卖中，第" + pageText + "页";
        }
        String endText = ongoing.getEndTime() == null ? "—" : DateTimeUtils.convertToString(ongoing.getEndTime());
        return "在拍编号 #" + ongoing.getShortId() + "，状态：" + statusText + "\n"
                + "当前出价 " + NumberUtils.formatCompactNumber(price)
                + "（" + NumberUtils.addDelimiters(price) + "）竞拍次数（" + bids + " 次）\n"
                + "截止日期 " + endText;
    }

    /**
     * 组装图文混发回复：文本为模型估价，存在本地历史同类成交时附带前10条参考表图片。
     *
     * @param valuationText 估价文本
     * @param input         估值入参
     * @return 文本或图文混发消息列表
     */
    private List<QqMsgParam<?>> buildMixedReply(String valuationText, WeaponValuationInput input) {
        HistoryReference reference = queryHistoryReference(input);
        if (CollectionUtils.isEmpty(reference.records())) {
            return List.of(new TextQqMsg(valuationText + "\n暂无可参考的成交历史"));
        }
        String footer = "本地历史库同类成交参考（前 " + reference.records().size() + " 条，按成交时间倒序）";
        TableDocument document = tableAssembler.buildHistoryDocument(reference.title(), reference.records(), footer);
        String base64 = tableImageRenderer.render(document);
        return List.of(new TextQqMsg(valuationText), ImageQqMsg.fromBase64(base64));
    }

    /**
     * 查询本地历史成交库中同型号同特效的前 10 条成交记录作为参考范围。
     *
     * @param input 估值入参
     * @return 历史参考标题与记录列表
     */
    private HistoryReference queryHistoryReference(WeaponValuationInput input) {
        List<WeaponValuationBonusInput> bonuses = input.bonuses();
        if (bonuses.isEmpty()) {
            return new HistoryReference("", List.of());
        }
        if (bonuses.size() == 1) {
            String bonus = bonuses.getFirst().type();
            List<TornAuctionDO> records = auctionDao.queryRecentByWeaponAndBonus(
                    input.itemName(), bonus, HISTORY_REFERENCE_LIMIT);
            return new HistoryReference(input.itemName() + " · " + bonus + " 近期成交参考", records);
        }
        String first = bonuses.get(0).type();
        String second = bonuses.get(1).type();
        List<TornAuctionDO> dualRecords = auctionDao.queryRecentByWeaponAndDualBonus(
                input.itemName(), first, second, HISTORY_REFERENCE_LIMIT);
        if (!dualRecords.isEmpty()) {
            return new HistoryReference(input.itemName() + " · " + first + "+" + second + " 近期成交参考", dualRecords);
        }
        List<TornAuctionDO> fallbackRecords = auctionDao.queryRecentByWeaponAndBonus(
                input.itemName(), first, HISTORY_REFERENCE_LIMIT);
        return new HistoryReference(input.itemName() + " · " + first + " 近期成交参考(双特效无历史)",
                fallbackRecords);
    }

    /**
     * 构建格式引导消息。
     *
     * @return 引导文案
     */
    private static String buildFormatIntroMsg() {
        String weaponAliases = String.join(", ", TornAuctionConstants.WEAPON_ALIAS_MAP.keySet());
        String bonusAliases = String.join(", ", TornAuctionConstants.BONUS_ALAIS_MAP.keySet());
        return "武器估价格式:\n"
                + "1) 手工输入: g#" + BotCommands.WEAPON_VALUATION + "#武器#伤害#命中#特效1:值[#特效2:值]\n"
                + "   例: g#" + BotCommands.WEAPON_VALUATION + "#arma#70#65#spec:15#ass:70\n"
                + "   例: g#" + BotCommands.WEAPON_VALUATION + "#阿玛#75.2#58.1#回E:16\n"
                + "2) 在拍编号直查: g#" + BotCommands.WEAPON_VALUATION + "#编号\n"
                + "   例: g#" + BotCommands.WEAPON_VALUATION + "#105 (编号见 g#" + BotCommands.AUCTION_CURRENT + ")\n\n"
                + "支持的武器别名如下(全名支持左起字母模糊匹配):\n" + weaponAliases + "\n"
                + "支持的特效别名如下(全名支持左起字母模糊匹配):\n" + bonusAliases;
    }

    /**
     * 解析完成的估价请求。
     *
     * @param input        估值入参
     * @param extraContext 附加在拍上下文，可为 null
     */
    private record ResolvedRequest(
            WeaponValuationInput input,
            String extraContext) {
    }

    /**
     * 本地历史成交参考结果。
     *
     * @param title   参考表格标题
     * @param records 参考成交记录
     */
    private record HistoryReference(
            String title,
            List<TornAuctionDO> records) {
    }
}
