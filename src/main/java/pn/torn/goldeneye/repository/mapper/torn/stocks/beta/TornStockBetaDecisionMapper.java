package pn.torn.goldeneye.repository.mapper.torn.stocks.beta;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;

import java.time.LocalDateTime;

/**
 * VIP股票β策略决策数据库访问层。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Mapper
public interface TornStockBetaDecisionMapper extends BaseMapper<TornStockBetaDecisionDO> {
    /**
     * 按组合编码与决策bar开始时间查询未删除决策。
     *
     * @param portfolioCode        组合编码
     * @param decisionBarStartTime 决策bar开始时间
     * @return 决策记录；不存在时返回null
     */
    TornStockBetaDecisionDO selectByPortfolioAndDecisionBar(@Param("portfolioCode") String portfolioCode,
                                                            @Param("decisionBarStartTime")
                                                            LocalDateTime decisionBarStartTime);

    /**
     * 查询组合最新一条待执行决策。
     * <p>
     * 仅返回执行状态为PENDING且未删除的决策，按决策bar开始时间倒序取第一条。
     *
     * @param portfolioCode 组合编码
     * @return 最新待执行决策；不存在时返回null
     */
    TornStockBetaDecisionDO selectLatestPendingByPortfolio(@Param("portfolioCode") String portfolioCode);

    /**
     * 将待执行决策标记为已执行并记录关联批次。
     * <p>
     * 仅更新执行状态为PENDING且未删除的记录，已执行或已失败决策不会被重复改写。
     *
     * @param id               决策主键ID
     * @param rebalanceBatchId 执行生成或关联的换仓批次ID
     * @return 受影响行数；0表示记录不存在或已不处于待执行状态
     */
    int markExecuted(@Param("id") Long id, @Param("rebalanceBatchId") Long rebalanceBatchId);

    /**
     * 将待执行决策标记为执行失败并记录失败原因。
     * <p>
     * 仅更新执行状态为PENDING且未删除的记录，已执行或已失败决策不会被重复改写。
     *
     * @param id            决策主键ID
     * @param failureReason 失败原因摘要
     * @return 受影响行数；0表示记录不存在或已不处于待执行状态
     */
    int markFailed(@Param("id") Long id, @Param("failureReason") String failureReason);
}
