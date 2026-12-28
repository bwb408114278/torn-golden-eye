package pn.torn.goldeneye.repository.model.torn.stocks.beta;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import pn.torn.goldeneye.configuration.db.JsonbTypeHandler;
import pn.torn.goldeneye.repository.model.BaseDO;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * VIP股票β策略决策持久化对象。
 * <p>
 * 一行对应一次按小时收盘bar做出的β建仓、换仓或持有决策，保存决策时点的
 * 候选排名快照、当前持仓与目标持仓评分对比以及执行消费状态。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Data
@EqualsAndHashCode(callSuper = false)
@TableName(value = "torn_stock_beta_decision", autoResultMap = true)
public class TornStockBetaDecisionDO extends BaseDO {
    /**
     * 主键ID。
     */
    private Long id;
    /**
     * 所属组合编码（VIP_BETA）。
     */
    private String portfolioCode;
    /**
     * β策略规则版本。
     */
    private String ruleVersion;
    /**
     * 股票池版本。
     */
    private String stockUniverseVersion;
    /**
     * 决策bar开始时间（小时收盘bar的起点，分钟为45）。
     */
    private LocalDateTime decisionBarStartTime;
    /**
     * 执行bar开始时间（决策bar之后紧邻的下一根bar起点）。
     */
    private LocalDateTime executionBarStartTime;
    /**
     * 决策类型编码（建仓/换仓/持有等）。
     */
    private String decisionType;
    /**
     * 当前持仓批次ID，空仓时为空。
     */
    private Long currentBatchId;
    /**
     * 当前持仓股票ID，空仓时为空。
     */
    private Integer currentStocksId;
    /**
     * 当前持仓股票的OU评分，空仓时为空。
     */
    private BigDecimal currentOuScore;
    /**
     * 本次决策选中股票ID，无目标时为空。
     */
    private Integer selectedStocksId;
    /**
     * 本次决策选中股票的OU评分，无目标时为空。
     */
    private BigDecimal selectedOuScore;
    /**
     * 选中股票与当前持仓（或基准）的OU评分差。
     */
    private BigDecimal scoreGap;
    /**
     * 本次决策使用的换仓阈值增量。
     */
    private BigDecimal thresholdDelta;
    /**
     * 本次决策参与排名的有效股票数量。
     */
    private Integer validStockCount;
    /**
     * 信号参考价（决策bar的收盘价）。
     */
    private BigDecimal signalReferencePrice;
    /**
     * 决策时点的候选股票排名快照（JSON文本）。
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String rankingSnapshotJson;
    /**
     * 执行状态（PENDING待执行/EXECUTED已执行/FAILED执行失败）。
     */
    private String executionStatus;
    /**
     * 决策执行生成或关联的换仓批次ID。
     */
    private Long rebalanceBatchId;
    /**
     * 执行失败原因摘要。
     */
    private String failureReason;
}
