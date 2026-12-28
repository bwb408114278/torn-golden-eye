package pn.torn.goldeneye.constants.bot;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Bot指令
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.08.04
 */
@NoArgsConstructor(access = AccessLevel.NONE)
public class BotCommands {
    // ====================OC相关====================
    /**
     * OC校准
     */
    public static final String OC_CHECK = "OC校准";
    /**
     * OC查询
     */
    public static final String OC_QUERY = "OC查询";
    /**
     * OC替补
     */
    public static final String OC_FREE = "OC替补";
    /**
     * OC成功率
     */
    public static final String OC_PASS_RATE = "OC成功率";
    /**
     * OC收益
     */
    public static final String OC_BENEFIT = "OC收益";
    /**
     * OC收益榜
     */
    public static final String OC_BENEFIT_RANK = "OC收益榜";
    /**
     * OC空转榜
     */
    public static final String OC_IDLE_RANK = "OC空转榜";
    /**
     * OC欧皇榜
     */
    public static final String OC_LUCKY_RANK = "OC欧皇榜";
    /**
     * OC非酋榜
     */
    public static final String OC_UNLUCKY_RANK = "OC非酋榜";
    /**
     * OC新队
     */
    public static final String OC_NEW_TEAM = "OC新队";
    /**
     * OC推荐
     */
    public static final String OC_RECOMMEND = "OC推荐";
    /**
     * OC分配
     */
    public static final String OC_ASSIGN = "OC分配";
    /**
     * OC大锅饭开启
     */
    public static final String OC_REASSIGN_OPEN = "OC大锅饭开启";
    /**
     * OC大锅饭添加
     */
    public static final String OC_REASSIGN_ADD = "OC大锅饭添加";
    /**
     * OC大锅饭名单
     */
    public static final String OC_REASSIGN_LIST = "OC大锅饭名单";

    // ====================帮派物资相关====================
    /**
     * 帮派物品记录
     */
    public static final String ITEM_USED = "帮派物品记录";
    /**
     * 帮派取钱记录
     */
    public static final String GIVE_FUNDS = "帮派取钱记录";
    /**
     * 帮派战斗记录
     */
    public static final String FACTION_ATTACK = "帮派战斗记录";
    /**
     * 小红毁灭者
     */
    public static final String FACTION_ITEM_USED = "物资毁灭者";
    /**
     * 牛马取钱榜
     */
    public static final String FACTION_GIVE_FUNDS = "牛马取钱榜";

    // ====================其他功能相关====================
    /**
     * Stock分红购买
     */
    public static final String STOCK_DIVIDEND_CALC = "Stock分红购买";
    /**
     * Stock分红追加
     */
    public static final String STOCK_DIVIDEND_BUY = "Stock分红追加";
    /**
     * Stock分红-屏蔽股票子指令
     */
    public static final String STOCK_DIVIDEND_BLOCK = "屏蔽";
    /**
     * Stock分红-取消屏蔽股票子指令
     */
    public static final String STOCK_DIVIDEND_UNBLOCK = "取消屏蔽";
    /**
     * 战力提升
     */
    public static final String BS_IMPROVE = "战力增长";
    /**
     * RW真赛等级
     */
    public static final String RW_SIGN = "RW真赛登记";
    /**
     * RW真赛结束
     */
    public static final String RW_END = "RW真赛结束";
    /**
     * RW攻击频率
     */
    public static final String RW_ATTACK_PERIOD = "RW攻击频率";
    /**
     * RW对冲窗口
     */
    public static final String RW_STAT_WINDOW = "RW对冲窗口";
    /**
     * RW集合时间
     */
    public static final String RW_GATHERING_TIME = "RW集合时间";
    /**
     * RW解散时间
     */
    public static final String RW_DISBAND_TIME = "RW解散时间";
    /**
     * RW战神
     */
    public static final String RW_GOD = "RW战神";
    /**
     * RW磁铁头
     */
    public static final String RW_BIG_HEAD = "RW磁铁头";
    /**
     * RW消耗
     */
    public static final String RW_EXPEND = "RW消耗";
    /**
     * RW上传
     */
    public static final String RW_UPLOAD = "RW上传";
    /**
     * RW神医榜
     */
    public static final String RW_REVIVE_RANK = "RW神医榜";
    /**
     * RW贡献榜
     */
    public static final String RW_CONTRIBUTION = "RW贡献榜";
    /**
     * 拍卖历史
     */
    public static final String AUCTION_HISTORY = "拍卖历史";
    /**
     * 当前拍卖
     */
    public static final String AUCTION_CURRENT = "当前拍卖";
    /**
     * 武器估价
     */
    public static final String WEAPON_VALUATION = "武器估价";
    /**
     * 师父排名
     */
    public static final String MASTER_QUEUE = "师父排队";

    // ====================管理功能相关====================
    /**
     * 当前任务
     */
    public static final String CURRENT_TASK = "当前任务";
    /**
     * 当前任务
     */
    public static final String REFRESH_CACHE = "刷新缓存";
    /**
     * 手册
     */
    public static final String DOC = "手册";
    /**
     * 手册
     */
    public static final String MANAGE_DOC = "管理手册";
    /**
     * 停止聊天
     */
    public static final String BLOCK_CHAT = "停止聊天";
    /**
     * 开始聊天
     */
    public static final String CANCEL_BLOCK_CHAT = "开始聊天";
    /**
     * 拍卖记录
     */
    public static final String AUCTION_SYNC = "拍卖记录同步";
    /**
     * 当前拍卖同步
     */
    public static final String AUCTION_CURRENT_SYNC = "当前拍卖同步";
    /**
     * 计算Stock特征值
     */
    public static final String STOCK_FEATURE_SYNC = "计算Stock特征值";
    /**
     * 同步TornsyStock数据
     */
    public static final String TORNSY_STOCK_HISTORY_SYNC = "同步TornsyStock数据";
    /**
     * 重建Stock派生数据
     */
    public static final String DERIVED_STOCK_DATA_REBUILD = "重建Stock派生数据";
    /**
     * 预填Stockα日线
     */
    public static final String ALPHA_STOCK_DAILY_PREFILL = "预填Stockα日线";
    /**
     * 绑Key
     */
    public static final String BIND_KEY = "绑Key";

    // ====================VIP功能相关====================/
    /**
     * 提醒设置
     */
    public static final String VIP_NOTICE_SET = "提醒设置";
    /**
     * 提醒取消
     */
    public static final String VIP_NOTICE_CANCEL = "提醒取消";
    /**
     * 提醒暂停
     */
    public static final String VIP_NOTICE_PAUSE = "提醒暂停";
    /**
     * 提醒恢复
     */
    public static final String VIP_NOTICE_RESUME = "提醒恢复";
    /**
     * Stock分析
     */
    public static final String VIP_STOCK_RECOMMEND = "Stock分析";
    /**
     * 股票β策略订阅
     */
    public static final String STOCK_BETA_SUBSCRIBE = "Stock订阅";
    /**
     * 股票β策略退订
     */
    public static final String STOCK_BETA_UNSUBSCRIBE = "Stock退订";

    // ====================活跃度热力图====================
    /**
     * 活跃度热力图查询
     */
    public static final String ACTIVITY_HEATMAP = "活跃度";
    /**
     * 活跃度帮派对比
     */
    public static final String ACTIVITY_COMPARE = "活跃度对比";

    // ====================PC赛车相关====================
    /**
     * PC赛车榜单查询
     */
    public static final String PC_RACE_RESULT = "PC结果";
    /**
     * PC赛车个人成绩查询
     */
    public static final String PC_RACE_SCORE = "PC成绩";
}
