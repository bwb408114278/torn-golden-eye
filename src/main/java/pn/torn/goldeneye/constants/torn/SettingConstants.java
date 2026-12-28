package pn.torn.goldeneye.constants.torn;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * 配置常量
 *
 * @author Bai
 * @version 1.10.0
 * @since 2025.09.17
 */
@NoArgsConstructor(access = AccessLevel.NONE)
public class SettingConstants {
    /**
     * 银行利率
     */
    public static final String KEY_BANK_RATE = "BANK_RATE";
    /**
     * PT价值
     */
    public static final String KEY_POINT_VALUE = "POINT_VALUE";
    /**
     * VIP时长提醒
     */
    public static final String KEY_VIP_NOTICE = "VIP_NOTICE";

    /**
     * 机器人ID
     */
    public static final String KEY_BOT_ID = "BOT_ID";
    /**
     * 飞书当前拍卖表格ID
     */
    public static final String LARK_AUCTION_TABLE_ID = "LARK_AUCTION_TABLE_ID";
    /**
     * 飞书当前拍卖表格行数
     */
    public static final String LARK_AUCTION_TABLE_ROWS_COUNT = "LARK_AUCTION_TABLE_ROWS_COUNT";

    /**
     * 配置Key - 用户数据读取时间
     */
    public static final String KEY_KEY_DATA_LOAD = "KEY_LOAD_DATE";
    /**
     * 配置Key - 基础数据读取时间
     */
    public static final String KEY_BASE_DATA_LOAD = "BASE_DATA_LOAD_DATE";
    /**
     * 配置Key - 帮派数据读取时间
     */
    public static final String KEY_FACTION_DATA_LOAD = "FACTION_DATA_LOAD_DATE";
    /**
     * 配置Key - 帮派物资读取时间
     */
    public static final String KEY_FACTION_ARMORY_LOAD = "FACTION_ARMORY_LOAD_DATE";
    /**
     * 配置Key - 新闻记录读取时间
     */
    public static final String KEY_FACTION_NEWS_LOAD = "NEWS_LOAD_DATE";
    /**
     * 配置Key - 拍卖记录读取时间
     */
    public static final String KEY_AUCTION_LOAD = "AUCTION_LOAD_DATE";
    /**
     * 配置Key - 当前在拍挂单内部滚动短ID游标
     */
    public static final String KEY_AUCTION_ONGOING_SHORT_ID = "AUCTION_ONGOING_SHORT_ID_CURSOR";
    /**
     * 配置Key - 收取物品读取时间
     */
    public static final String KEY_ITEM_RECEIVE_LOG_LOAD = "ITEM_RECEIVE_LOG_LOAD";

    /**
     * 配置Key - OC成功率读取时间
     */
    public static final String KEY_USER_DATA_LOAD = "USER_DATA_LOAD_DATE";
    /**
     * 配置Key - OC收益读取时间
     */
    public static final String KEY_OC_BENEFIT_LOAD = "OC_BENEFIT_LOAD_TIME";
    /**
     * 配置Key - OC读取时间
     */
    public static final String KEY_OC_LOAD = "OC_LOAD_TIME";
    /**
     * 配置Key - 股票读取时间
     */
    public static final String KEY_RW_LOAD = "RW_LOAD_TIME";
    /**
     * 股票特征读取时间
     */
    public static final String KEY_STOCK_FEATURE_LOAD = "STOCK_FEATURE_CALC_TIME";
    /**
     * 活跃度帮派列表刷新时间
     */
    public static final String KEY_ACTIVITY_FACTION_LOAD = "ACTIVITY_FACTION_LOAD_DATE";
    /**
     * VIP股票组合轮次处理总开关
     */
    public static final String KEY_VIP_STOCK_ALERT_ENABLED = "VIP_STOCK_ALERT_ENABLED";
    /**
     * VIP股票新买入批次开关(紧急回滚时关闭此项即可停止新买入;缺失配置按false处理)
     */
    public static final String KEY_VIP_STOCK_NEW_ENTRY_ENABLED = "VIP_STOCK_NEW_ENTRY_ENABLED";
    /**
     * VIP股票正式买卖消息开关
     */
    public static final String KEY_VIP_STOCK_FORMAL_NOTICE_ENABLED = "VIP_STOCK_FORMAL_NOTICE_ENABLED";
    /**
     * VIP股票每日摘要开关
     */
    public static final String KEY_VIP_STOCK_DAILY_SUMMARY_ENABLED = "VIP_STOCK_DAILY_SUMMARY_ENABLED";
    /**
     * VIP股票年度结算与年度报告开关(缺失配置按false处理)
     * <p>
     * 只控制年度结算调度入口;年度报告消息不受{@link #KEY_VIP_STOCK_FORMAL_NOTICE_ENABLED}约束。
     */
    public static final String KEY_VIP_STOCK_ANNUAL_SETTLEMENT_ENABLED = "VIP_STOCK_ANNUAL_SETTLEMENT_ENABLED";
    /**
     * VIP股票规则模式(OFF/SHADOW/PROVISIONAL/FORMAL)
     */
    public static final String KEY_VIP_STOCK_RULE_MODE = "VIP_STOCK_RULE_MODE";
    /**
     * VIP股票α影子组合开关(仅控制VIP_ALPHA_SHADOW多槽相位分散影子运行;缺失配置按false处理)
     * <p>
     * 独立于{@link #KEY_VIP_STOCK_NEW_ENTRY_ENABLED}:影子运行不触真钱、不向成员投递任何通知。
     */
    public static final String KEY_VIP_STOCK_ALPHA_SHADOW_ENABLED = "VIP_STOCK_ALPHA_SHADOW_ENABLED";
    /**
     * VIP股票β策略总开关(缺失配置按false处理)
     */
    public static final String KEY_VIP_STOCK_BETA_ENABLED = "VIP_STOCK_BETA_ENABLED";
    /**
     * VIP股票α切换β的退役时点(格式yyyy-MM-dd HH:mm:ss,默认2027-01-01 08:00:00)
     */
    public static final String KEY_VIP_STOCK_BETA_CUTOVER_TIME = "VIP_STOCK_BETA_CUTOVER_TIME";
    /**
     * VIP股票α策略退役标记(缺失配置按false处理)
     */
    public static final String KEY_VIP_STOCK_ALPHA_RETIRED = "VIP_STOCK_ALPHA_RETIRED";
}
