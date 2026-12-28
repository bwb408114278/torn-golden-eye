package pn.torn.goldeneye.repository.dao.torn.stocks.beta;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Repository;
import pn.torn.goldeneye.repository.mapper.torn.stocks.beta.TornStockBetaDecisionMapper;
import pn.torn.goldeneye.repository.model.torn.stocks.beta.TornStockBetaDecisionDO;

import java.time.LocalDateTime;

/**
 * VIP股票β策略决策持久层。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@Repository
public class TornStockBetaDecisionDAO
        extends ServiceImpl<TornStockBetaDecisionMapper, TornStockBetaDecisionDO> {
    /**
     * 按组合编码与决策bar开始时间查询未删除决策，用于决策幂等复用。
     *
     * @param portfolioCode        组合编码
     * @param decisionBarStartTime 决策bar开始时间
     * @return 决策记录；不存在时返回null
     */
    public TornStockBetaDecisionDO selectByPortfolioAndDecisionBar(String portfolioCode,
                                                                  LocalDateTime decisionBarStartTime) {
        return baseMapper.selectByPortfolioAndDecisionBar(portfolioCode, decisionBarStartTime);
    }

    /**
     * 查询组合最新一条待执行决策。
     *
     * @param portfolioCode 组合编码
     * @return 最新待执行决策；不存在时返回null
     */
    public TornStockBetaDecisionDO selectLatestPendingByPortfolio(String portfolioCode) {
        return baseMapper.selectLatestPendingByPortfolio(portfolioCode);
    }

    /**
     * 将待执行决策标记为已执行并记录关联批次。
     *
     * @param id               决策主键ID
     * @param rebalanceBatchId 执行生成或关联的换仓批次ID
     * @return 受影响行数；0表示记录不存在或已不处于待执行状态
     */
    public int markExecuted(Long id, Long rebalanceBatchId) {
        return baseMapper.markExecuted(id, rebalanceBatchId);
    }

    /**
     * 将待执行决策标记为执行失败并记录失败原因。
     *
     * @param id            决策主键ID
     * @param failureReason 失败原因摘要
     * @return 受影响行数；0表示记录不存在或已不处于待执行状态
     */
    public int markFailed(Long id, String failureReason) {
        return baseMapper.markFailed(id, failureReason);
    }
}
