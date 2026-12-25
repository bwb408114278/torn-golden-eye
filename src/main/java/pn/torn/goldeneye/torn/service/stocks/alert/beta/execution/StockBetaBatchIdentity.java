package pn.torn.goldeneye.torn.service.stocks.alert.beta.execution;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import pn.torn.goldeneye.constants.torn.enums.stocks.portfolio.StockLedgerTypeEnum;
import pn.torn.goldeneye.repository.model.torn.stocks.portfolio.TornStockVirtualBatchDO;
import pn.torn.goldeneye.torn.service.stocks.alert.beta.config.StockBetaRuleDefinition;
import pn.torn.goldeneye.torn.service.stocks.alert.portfolio.StockPortfolioService;

/**
 * β批次业务身份写入器 - β建仓、换仓与切流首单的唯一身份写入点。
 * <p>
 * β批次的账本类型、组合编码、主策略与规则版本在此一次性冻结;公共成交组装器
 * ({@code StockVirtualBatchAssembler})只补成交事实,不得覆盖为旧版默认值。
 *
 * @author Bai
 * @version 1.10.0
 * @since 2026.12.25
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class StockBetaBatchIdentity {
    /**
     * 写入β批次冻结业务身份。
     *
     * @param batch 批次DO
     */
    public static void applyBetaIdentity(TornStockVirtualBatchDO batch) {
        batch.setLedgerType(StockLedgerTypeEnum.FORMAL.getCode());
        batch.setPortfolioCode(StockPortfolioService.VIP_BETA_PORTFOLIO_CODE);
        batch.setPrimaryStrategy(StockBetaRuleDefinition.PRIMARY_STRATEGY);
        batch.setBuyRuleVersion(StockBetaRuleDefinition.RULE_VERSION);
        batch.setSellRuleVersion(StockBetaRuleDefinition.SELL_RULE_VERSION);
        batch.setAllocationRuleVersion(StockBetaRuleDefinition.ALLOCATION_RULE_VERSION);
        batch.setMessageRuleVersion(StockBetaRuleDefinition.MESSAGE_RULE_VERSION);
    }
}
