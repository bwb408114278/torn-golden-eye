# Torn 物品交易提醒 · 技术方案

> 版本：v1.3  
> 建立日期：2026-10-28  
> 状态：待实施  
> 应用版本锚点：1.9.5  
> 风险等级：L3（收益计算、第三方接入、Schema、定时入口与通知幂等）  
> 业务基线：`.ai/knowledge/items/item_price_alert_business_baseline.md` v1.3  
> 研究证据：`.ai/knowledge/items/item_price_festival_research.md`

修订记录：v1.0（2026-10-28）建立日频接入、W3B 报价、单物品计算、Schema、通知幂等和 HTML 表格的逐文件实施方案；v1.1（2026-10-29）同步稳健简洁文案、显示别名和全量有效信号组装约束；v1.2（2026-11-02）增加短窗事件与跨季节恢复双轨评估和差异化收益展示；v1.3（2026-11-03）统一含年份的具体交易日期展示。实施后须回写实际文件、测试证据和验收状态，不得保留与实现不一致的旧类名或旧口径。

---

## 0. 当前结论与实施门禁

### 0.1 推荐实施方案

在现有每日物品同步链路中增加独立物品提醒域，复用历史快照、物品缓存、VIP 群 Bot 和 HTML/Playwright 表格组件；新增 W3B 非市场实时报价、单物品规则、深度价格与双通道收益计算。

首版形成以下闭环：

```text
每日物品快照落库
  → 一次加载历史趋势与启用规则
  → 生成节日/异常候选
  → 仅对候选调用 W3B 详细报价
  → 保存脱敏报价快照
  → 计算非市场指导价和双通道收益
  → 按事件+动作分组
  → HTML 二层表头图片 + 文本总结
  → 物品通知审计防重
  → VIP 群
```

不新增平行定时任务，不修改股票通知链，不修改通用 HTML 渲染器，不引入新依赖。

### 0.2 实施前必须确认

| 编号 | 待确认项 | 未确认时的实现边界 |
|---|---|---|
| Q1 | Item Market 实时盘口来源、字段和时效 | 市场列显示“暂无盘口”；不得新增返回 Bazaar 价格的 ItemMarket 假实现 |
| Q2 | TornW3B Key 的安全配置 | 可使用匿名公共只读接口开发；Key 只从环境变量读取，不写入数据库或文档 |

Q1 是市场通道正式上线门禁，不妨碍完成非市场链路和纯计算测试。首批囤货规则已确定为 Q=1、R=2%、报价有效 180 秒，不得在实施中擅自改成 0 阈值。

### 0.3 本轮方案不包含

- 自动交易、自动接受报价或操作 Torn 账号；
- 跨通道套利、用户实际持仓成本、个性化总资产收益；
- 全物品无差别实时盘口采集；
- 类型级年度 Energy Drink 策略、糖节/圣诞正式囤货；
- 通用规则引擎、通用通知中台、通用状态机框架；
- 对现有物品趋势预测、股票通知和 OC 表格的无关改造。

## 1. 现状事实与最小接入点

### 1.1 现有生产链

```text
TornBaseDataService.spiderBaseData()
  → spiderItems()
      → TornApi 获取物品
      → 主表批量写入
      → TornItemsManager.refreshCache()
      → TornItemHistoryManager.saveItemHistory(resp)
      → TornItemTrendManager.sendTrendMsg()
```

每日任务复用 `base-data-reload`，业务日期复用 `DateTimeUtils.getTornLocalDate()`。本功能在 `saveItemHistory(resp)` 后增加一次物品提醒调用，保证当天历史快照已经落库。

### 1.2 可直接复用

| 能力 | 现有实现 | 本方案用法 |
|---|---|---|
| 物品元数据与缓存 | `TornItemsManager.getMap()/getList()` | 获取名称、类型，不重复请求 Torn 物品 API |
| 历史七截面查询 | `TornItemHistoryDAO.queryItemComparison(...)` | 仅用于异常候选，一次加载异常监控池；节日收益另用窄窗口查询 |
| 现有 64 物品池 | `TornItemTrendManager` 三组 ID | 增加只读访问方法，作为异常候选池，不复制 ID 清单 |
| VIP 群 | `projectProperty.vipGroupId` | 与现有物品趋势一致 |
| 文本+图片消息 | `TextQqMsg`、`ImageQqMsg`、`GroupMsgHttpBuilder`、`Bot` | 同一条请求发送总结和表格图片 |
| HTML 表格 | `TableDocument/TableRow/TableCell`、`TableImageRenderer` | 新 Assembler 组装真正二层表头 |
| 表格主题 | `TableThemeEnum` + CSS | 新增物品提醒主题，不改渲染器 |
| 第三方 RestClient | `StockHistoryBackfillConfig` 的专用客户端模式 | 新建 W3B 专用客户端，与 Torn Key 池隔离 |

### 1.3 现有边界

1. `torn_item_history` 日频均价含跨通道信息，不能作为实时盘口。
2. `queryItemComparison()` 可能返回 null 字段，所有使用方必须先判空，禁止自动拆包前直接计算。
3. `market_price <= 0` 必须按缺失处理。
4. 历史表只有主键索引；新增异常过滤查询需要普通复合索引，不直接上唯一索引。
5. 当前历史写入是应用层先查后插，唯一索引会改变重试和并发失败语义，本方案不纳入。
6. 新增提醒失败不得触发整个基础数据任务重试；必须在新入口边界记录并隔离失败。
7. `StockNoticeBotSender` 只支持文本且绑定股票审计，不复用或改造；物品域使用自己的轻量通知审计。
8. HTML 组件已支持 `rowSpan/colSpan`，不需要扩展底层模型。

## 2. 目标包规划

新增代码按物品提醒职责拆分，不向现有 `TornItemTrendManager` 堆积规则，也不把全部模型放入已有高文件数根包。

```text
pn.torn.goldeneye
├── torn
│   ├── service/item/alert                         # 日频编排入口，1 个文件
│   │   ├── ItemPriceAlertService.java
│   │   ├── quote                                  # W3B 适配与快照，3 个文件
│   │   │   ├── W3bItemQuoteClient.java
│   │   │   ├── W3bItemQuoteConfig.java
│   │   │   └── ItemQuoteService.java
│   │   ├── strategy                               # 候选、深度价格、收益，6 个文件
│   │   │   ├── ItemSignalEvaluator.java
│   │   │   ├── FestivalItemSignalEvaluator.java
│   │   │   ├── SeasonalRecoveryEvaluator.java
│   │   │   ├── ItemAnomalyEvaluator.java
│   │   │   ├── ItemDepthPriceCalculator.java
│   │   │   └── ItemTradeReturnCalculator.java
│   │   └── notice                                 # 表格与可靠投递，2 个文件
│   │       ├── ItemAlertDocumentAssembler.java
│   │       └── ItemAlertNoticeService.java
│   └── model/torn/items/alert                     # 领域模型，按内聚性继续拆分
│       ├── ItemAlertAction.java
│       ├── ItemEvidenceLevel.java
│       ├── ItemFestival.java
│       ├── ItemStrategyFamily.java
│       ├── ItemTradeChannel.java
│       ├── ItemAlertSignal.java
│       ├── ItemAlertEventBO.java
│       ├── ItemAlertTableBO.java
│       ├── ItemPriceRange.java
│       ├── ItemTradeEstimate.java
│       └── quote                                  # 报价模型，4 个文件
│           ├── W3bItemQuoteBook.java
│           ├── W3bItemListing.java
│           ├── W3bTraderQuote.java
│           └── ItemQuoteBundle.java
└── repository
    ├── model/torn/itemalert                       # 6 个持久化/查询模型
    │   ├── TornSettingItemAlertRuleDO.java
    │   ├── TornItemQuoteSnapshotDO.java
    │   ├── TornItemNoticeAuditDO.java
    │   ├── ItemNoiseStatsDO.java
    │   ├── ItemEventMetricDO.java
    │   └── ItemRecoveryMetricDO.java
    ├── mapper/torn/itemalert                      # 3 个 Mapper
    └── dao/torn/itemalert                         # 3 个 DAO
```

包文件数均低于 12。`quote` 子包按外部报价契约拆分，`strategy` 容纳三个真实生产评估器和两个纯计算器；不为未来策略再建空包。

### 2.1 设计模式使用边界

- **策略模式**：`ItemSignalEvaluator` 由 `FestivalItemSignalEvaluator`、`SeasonalRecoveryEvaluator` 和 `ItemAnomalyEvaluator` 三个真实实现组成，由 `ItemPriceAlertService` 显式调用，不建设自动发现框架。
- **适配器模式**：`W3bItemQuoteClient` 隔离第三方字段、限流和错误语义，业务层不直接处理 W3B JSON。
- **值对象**：价格区间、收益估算、信号和报价使用 record，约束空值和量纲。
- **纯函数计算器**：深度价格和收益计算不依赖 Spring、数据库或第三方，便于少量聚焦测试覆盖。

不引入泛型仓储、通用策略注册中心或未来通道空实现。

## 3. 核心领域模型

### 3.1 枚举

| 类型 | 值 | 真实业务含义 |
|---|---|---|
| `ItemTradeChannel` | `MARKET`、`NON_MARKET` | Item Market 扣 5% 销售费；Bazaar/直接交易不扣该费用 |
| `ItemAlertAction` | `STOCK_UP`、`CLEAR`、`TAKE_PROFIT`、`ANOMALY` | 囤货、清货、止盈、异常 |
| `ItemEvidenceLevel` | `A`、`B`、`C` | 双年复现、观察、异常证据 |
| `ItemStrategyFamily` | `EVENT_SHORT`、`SEASONAL_RECOVERY` | 短窗事件与跨季节恢复，决定窗口、评估器和收益展示 |
| `ItemFestival` | `VALENTINE`、`ST_PATRICK`、`OKTOBERFEST`、`TOURISM`、`ENERGY`、`HALLOWEEN`、`CANDY_DAY`、`CHRISTMAS` | 固定节日日期和窗口计算 |

`ItemFestival` 负责每年起止日期和 Torn 日窗口偏移；物品规则只保存 `festival_code`，避免每条规则重复节日起止日期。

### 3.2 主要 record

| 模型 | 字段与约束 |
|---|---|
| `ItemPriceRange` | `low`、`high`；均为 BigDecimal，非负且 `low <= high`；单值允许上下限相同 |
| `ItemTradeEstimate` | `channel`、`currentPrice`、`buyRange`、`buyCeiling`、`conservativeSellPrice`、`targetSellRange`、`buyWindowStart`、`buyWindowEnd`、`plannedExitDate`、`holdingDays`、`unitNetProfit`、`netReturnRate`、`annualizedReturnRate`、`historicalMaxDrawdown`、`available`、`unavailableReason`；价格均带通道归属；恢复策略的持仓和收益为当前预估值，历史最大回撤取已完成完整周期的最差值，仅作风险证据 |
| `ItemAlertSignal` | `itemId`、`festivalCode`、`strategyFamily`、`action`、`evidenceLevel`、`referencePrice`、`circulationChangePct`、`quoteTime`、`nonMarketEstimate`、`marketEstimate`、`summaryCode`、`validUntil` |
| `ItemQuoteBundle` | `itemId`、`quoteBook`、`fastExitPrice`、`quoteGeneratedAt`、`marketUnavailableReason`；不携带伪造的市场报价，市场缺失必须有原因 |
| `ItemAlertTableBO` | `eventCode`、`strategyFamily`、`action`、`title`、`rows`、`quoteTime`、`footNotes`；同一事件内按策略和动作分表 |
| `ItemAlertEventBO` | `eventCode`、`title`、`summary`、`tables`、`noticeDate`、`payloadHash`；同一节日全部动作表和总结组成一份群消息 |

金额、价格、费率使用 BigDecimal；Torn 金额最终显示为整数，百分比显示两位小数。净利润不得使用 float/double。非整数指数的年化只在最终展示计算时使用数学函数，不反用于净利润。

## 4. 报价接入与预算

### 4.1 W3B 官方契约

- OpenAPI：`https://weav3r.dev/openapi-spec.json`，版本 1.0.0。
- Base URL：`https://weav3r.dev/api`。
- `GET /marketplace`：全物品汇总，每天本流程最多一次。
- `GET /marketplace/{itemId}`：Bazaar 详细挂牌，包含价格、数量、内容更新和检查时间。
- `GET /marketplace/{itemId}/traders`：近期活跃公开交易员收购参考。
- 公共读缓存通常 30～180 秒；单品公开簿约 60 秒。
- 匿名完整单品 10/min、1000/day/IP；注册 Key 25/min，日 IP 上限不变。
- 401、429、5xx、超时和 JSON 字段缺失必须转化为明确的报价不可用结果；429 不在本轮内立即重试。
- 交易员响应中如有 `sponsored=1`，不得用于有机保守退出价。
- 单元测试不得真实调用 W3B；上线前只读 smoke 另行记录。

### 4.2 调用预算

1. 每次日频任务先取启用规则和异常候选池，未命中候选不得请求详细接口。
2. 同一物品同一运行周期只查询一次挂牌和一次交易员，结果在内存复用。
3. 每轮详细请求数设置本地预算：匿名默认 10，配置 Key 后可调至 25；达到预算后的候选标记报价不可用，不硬闯 429。
4. 汇总接口不可用时，保留历史异常观察，但不生成新的实时交易建议。
5. 快照只保存监控物品和候选物品，不保存全量卖家身份。
6. 不在循环中访问数据库；规则、历史、通知审计均批量加载。

### 4.3 配置

`application.yml` 增加：

```yaml
w3b:
  base-url: https://weav3r.dev/api
  api-key: ${W3B_API_KEY:}
  connect-timeout-seconds: 3
  read-timeout-seconds: 5
  max-detail-requests-per-run: 10
```

`W3bItemQuoteConfig` 使用独立 `RestClient`，参考 `StockHistoryBackfillConfig` 设置连接/读取超时和 JSON Accept 头。Key 优先使用 `X-API-Key`，不得拼入 URL 日志；空 Key 走匿名调用。Key 注册后只修改环境变量和请求预算，不改代码。

## 5. 计算与信号流程

### 5.1 总编排

`ItemPriceAlertService.sendDailyAlertsSafely()`：

1. 非生产或功能开关关闭时直接返回。
2. 批量查询启用规则，合并异常候选物品 ID；空集合直接返回。
3. 对异常监控池调用一次 `queryItemComparison(...)`，并调用稳定物品过滤；按当前活动节日批量查询短窗和恢复窗口指标，不按物品循环查询。
4. 三个评估器分别生成候选，不互相复制规则；短窗完整收益样本、恢复周期样本与当前进行中窗口严格分开。
5. 对候选按策略、动作优先级和 itemId 稳定排序，受请求预算控制获取 W3B 报价。
6. 批量保存脱敏报价快照。
7. 计算指导价格和保守收益并过滤不合格信号，目标卖区仅用于退出指导。
8. 先按 `festivalCode + strategyFamily + action` 组成多个分表，再按 `festivalCode + tornDate` 汇总为一个 `ItemAlertEventBO`，每个节日每天最多一条群消息。
9. 由通知服务完成审计、逐表 HTML 渲染、同请求文本+多图发送和结果回写。

`sendDailyAlertsSafely()` 捕获并记录本域异常，不向 `spiderBaseData()` 抛出；内部 `sendDailyAlerts()` 保持正常业务异常语义，便于测试定位。日志只包含 itemId、event、动作和错误类型，不包含 Key、URL 查询密钥或完整第三方响应。

### 5.2 深度买入价格

`ItemDepthPriceCalculator` 输入有效挂牌、测算数量 Q 和报价有效时长：

1. 排除非正价格、非正数量、过期和无效挂牌。
2. 按单价升序、数量降序稳定排序。
3. 逐档累计数量，计算 `B(Q)=Σ(price×filledQty)/Q`。
4. 输出首件最低价、主力挂牌区间、Q 件均价和可用数量。
5. 可用数量小于 Q 时返回“盘口不足”，不得用部分均价替代完整 Q 件成本。
6. Q=1 时仍执行相同路径，避免单独维护另一套首件算法。

### 5.3 买入上限与双通道收益

设独立退出估值基准 `P估值`、保守收益率 `r保守`、规则最低净收益率 R。非市场 `P估值=bazaar_average`，市场使用未来 Item Market 自身基准，均不得取本次 `B(Q)`：

- `S保守=P估值×(1+r保守)`。
- 非市场买入上限：`S保守/(1+R)`。
- 市场买入上限：`0.95×S保守/(1+R)`。
- 短窗年化持仓天数：`D=max(1,节日结束日−当前Torn日)`；跨季节恢复使用规则定义的预计退出日减当前 Torn 日，历史回放使用实际入场日至实际退出日。

`ItemTradeReturnCalculator` 只计算用于主表展示的保守情景；目标卖区只作退出指导，不隐式生成第二套收益：

- 市场：`unitProfit=0.95×S保守−B`，`netRate=0.95×S保守/B−1`。
- 非市场：`unitProfit=S保守−B`，`netRate=S保守/B−1`。
- 年化：`pow(1+netRate,365/D)−1`，D>0。
- 保守情景不达标时返回不可提醒，目标卖区上沿不得反推放宽门槛。
- 输入缺失、B<=0、R<0、D<=0、价格区间反转或不可计算时返回不可用，不生成 NaN/Infinity 文案。
- 市场买/卖只能使用 Item Market 价格，非市场买/卖只能使用 W3B/直接交易价格；禁止跨通道拼价。

市场通道只有真实 Item Market 报价时才进入同一计算器；`marketEstimate=null` 时表格显示“暂无盘口”，不参与排序。

### 5.4 节日评估器

1. 根据 `ItemFestival` 和 Torn 日判断当前处于节前、活动中、退出或过期窗口。
2. A 级才允许正式囤货/清货；B 级只产生观察消息，C 级不走节日评估器。
3. 逐物品读取规则，不读取同类型其他物品规则补全。
4. 囤货的未来退出估值只使用已完成历史窗口：基线为节前第 10 天至前 3 天正价格中位数，退出价为节日结束日正价格；`r保守=min(完整窗口收益率)`，`S保守=当前通道独立估值基准×(1+r保守)`，目标卖区使用历史最小至最大收益率。独立基准不得取 `B(Q)`。
5. 当前交易员收购参考只用于清货/止盈的当前快速退出，不得作为节前囤货的未来保守卖价。
6. 清货/止盈的当前挂卖区间为同通道最低有效卖出挂牌价至平均挂牌价；快速退出价和挂卖区间分别独立。交易员不足仅快速退出降级，有效挂牌仍可生成挂卖指导。Keg of Beer 使用独立的消耗期抛压风险窗，禁止套用净消耗上涨。
7. 2026 万圣节完整窗口未结案前只证明同期方向，不将中期结果写成全年恢复或完整收益样本。
8. 无 W3B 报价时，A 级规则也只能降级观察，不输出精确实时价格。

### 5.5 跨季节恢复评估器

`SeasonalRecoveryEvaluator` 只处理 `SEASONAL_RECOVERY` 规则，与短窗节日评估器独立：

1. 规则通过 `entry_anchor/entry_offset_days` 和 `exit_festival_code/exit_anchor/exit_offset_days` 明确入场、退出及样本锚点，不允许从事后最低点反推固定买点，也不在代码中硬编码物品日期。
2. 批量读取每个物品的已完成恢复周期，计算历史单周期净收益、实际持仓、年化、最大回撤和恢复天数，作为证据保存在 `ItemRecoveryMetricDO`；未完成恢复样本单独列出，不按成功样本外推。
3. A 级要求至少两个独立完整周期且入场、退出和回撤满足单物品门槛；只有一个完整周期时保持 B 观察。红牛 2025 年末至 2026 饮料节前仅作为 B 级样本。
4. 短窗证据等级不跨策略继承。同一物品可同时保留短窗清货 A 和恢复囤货 B，两条信号使用各自规则、报价和失效条件。
5. 实时买入仍使用同通道深度报价和独立退出估值；退出估值来自该物品已完成恢复周期在目标需求窗口的保守价格，不取本次买入均价。
6. 生产恢复信号展示预计持仓、当前保守单次收益和预估年化；`historicalMaxDrawdown` 取已完成完整周期的最差回撤，只作历史风险证据。历史实际持仓和实际收益不得覆盖当前预估值。短窗表不突出数学年化，恢复策略达到目标需求窗口后退出，不因短期年化较高而无限延长持仓。

### 5.6 异常评估器

候选池为“现有趋势 64 物品 ∪ 启用规则物品”再交集稳定物品集合，并同时满足：

- 正价格历史观测不少于 200 条；
- 中位单日绝对涨跌幅不超过 8%；
- 当前 Torn 日相对 7 天前最近快照的价格绝对涨跌幅达到初始候选阈值 20%；
- W3B 至少 3 条未过期有效挂牌，按价格升序取前 5 条计算数量加权均价，其相对**同一个 7 天前最近快照**同向偏离达到初始确认阈值 5%；
- 日频属于当前 Torn 日且实时挂牌年龄不超过 180 秒。

20%/5% 是 `ItemAnomalyEvaluator` 中命名的初始常量，需通过历史回放后才能开启正式推送；零价、null、毛刺和不足 3 条挂牌直接排除。只有日频异动时仅记录观察。异常只输出 `ANOMALY`，不计算收益、不生成追涨抄底动作，不自动写“版本更新”。

### 5.7 通知幂等

每个 `festivalCode + tornDate` 形成唯一 `noticeKey`，同一节日的全部动作分表共用一次投递：

1. 先冻结摘要、全部动作分表和事件 BO 的 payloadHash。
2. 插入带冻结 `payload_json` 和 payloadHash 的 PENDING 审计；唯一冲突且状态 SENT/PENDING 时不重复发送，FAILED 只允许按原冻结内容重试。
3. 事务提交后渲染并调用 Bot，数据库事务不包含第三方请求。
4. NapCat 成功必须满足 HTTP 2xx、body 非空、`retcode=0`、`status=ok`。
5. 成功更新 SENT，失败更新 FAILED 并记录不含敏感信息的错误摘要。
6. 采用每日 at-most-once 防重，PENDING 不在同轮自动重试，避免“发送成功但状态未回写”导致重复群消息。

首版不做股票式五分钟租约和多次重试；现有基础数据任务重试时由唯一审计阻止重复发送。

## 6. 数据库与 SQL 变更

### 6.1 `torn_setting_item_alert_rule`

| 字段 | 类型与约束 | 用途 |
|---|---|---|
| `id` | BIGINT PK | 主键 |
| `festival_code` | VARCHAR(32) NOT NULL | 节日代码 |
| `item_id` | INT NOT NULL | 单物品 ID |
| `strategy_family` | VARCHAR(32) NOT NULL | EVENT_SHORT/SEASONAL_RECOVERY，决定独立窗口和收益展示 |
| `strategy_code` | VARCHAR(32) NOT NULL | 节前清货/节前买入活动退出/供给观察/消耗期抛压清货/跨季节恢复 |
| `entry_anchor` | VARCHAR(32) NOT NULL | FESTIVAL_START/FESTIVAL_END，样本入场的节日锚点 |
| `entry_offset_days` | INT NOT NULL DEFAULT 0 | 相对入场锚点的天数偏移 |
| `exit_festival_code` | VARCHAR(32) NULL | 目标需求节日；NULL 表示与 festival_code 相同，恢复策略必须指定下一次出现的节日 |
| `exit_anchor` | VARCHAR(32) NOT NULL | FESTIVAL_START/FESTIVAL_END，样本退出的节日锚点 |
| `exit_offset_days` | INT NOT NULL DEFAULT 0 | 相对退出锚点的天数偏移，例如饮料节 START−1 |
| `evidence_level` | VARCHAR(1) NOT NULL | A/B 证据等级 |
| `min_net_rate` | NUMERIC(10,4) NOT NULL | 单物品最低净收益率 |
| `standard_quantity` | INT NOT NULL | 标准测算数量，必须大于 0 |
| `quote_ttl_seconds` | INT NOT NULL | 报价有效时长 |
| `hold_days_min/max` | INT NOT NULL | 预计持仓范围 |
| `enabled` | BOOLEAN NOT NULL DEFAULT false | 是否正式启用 |
| `deleted/create_time/update_time` | 项目标准字段 | 逻辑删除和审计 |

唯一索引：`(festival_code,item_id,strategy_family,strategy_code)`；查询索引：`enabled,deleted`。物品名称不冗余，使用 `TornItemsManager`。同一物品允许存在不同策略族的独立规则，证据等级分别配置。

Mapper 以规则锚点解析每个样本周期：先定位入场节日，再选择严格晚于入场日的目标退出节日。红牛观察样本可配置为 `festival_code=CHRISTMAS、entry_anchor=FESTIVAL_END、entry_offset=0、exit_festival_code=ENERGY、exit_anchor=FESTIVAL_START、exit_offset=-1`，对应 2025-12-31 至 2026-10-13；配置只表达研究样本，不等于启用规则。

### 6.2 `torn_item_quote_snapshot`

保存脱敏后的必要报价：

- `id`、`item_id`、`channel`、`quote_kind`、`price`、`quantity`；
- `source_generated_at`、`quote_updated_at`、`payload_json`；
- `deleted/create_time/update_time`。

`payload_json` 只包含价格、数量、时间和来源类型，不包含 `player_id/player_name`、API Key 或完整原始响应。索引：`(item_id,channel,create_time)`；本版只写和按物品时间查询，不建设通用历史分析接口。

### 6.3 `torn_item_notice_audit`

- `id`、`notice_key`、`festival_code`、`notice_date`；
- `payload_hash`、`payload_json`、`status`、`error_message`、`sent_time`；
- `deleted/create_time/update_time`。

`notice_key` 唯一；`notice_date` 使用 Torn 业务日期。正文和图片 BO 在发送前冻结为 hash 对应内容，失败重试不得重新拼成另一份内容。

### 6.4 历史过滤 SQL

`TornItemHistoryMapper.xml` 新增 `queryStableItemIds`：

1. 只读 `deleted=0` 且 `market_price>0` 的指定物品历史。
2. 防御性排除 `2026-03-31` 研究异常日。
3. 使用 `LAG(market_price) OVER (PARTITION BY item_id ORDER BY reg_date,id)` 计算相邻正价格日涨跌。
4. 按 itemId 分组，返回观测数不少于 200 且中位绝对日涨幅不超过 8% 的物品。
5. 空 ID 列表在 DAO 层直接返回空集合，禁止生成 `IN ()`。

同时新增 `queryEventWindowMetrics`：同一活动节日按物品批量返回当前及已完成窗口的基线价格/存量、退出日价格/存量、收益率和存量变化率。基线固定为节前第 10 天至前 3 天的正价格/正存量中位数；当前窗口和完整窗口以 `completed` 标志区分，进行中窗口不得进入保守收益样本。返回模型为 `ItemEventMetricDO`，当前快照日期不是本 Torn 日时正式信号阻断。

恢复策略另用 `queryRecoveryWindowMetrics`，按规则定义的入场/退出锚点批量返回各完整周期的实际买卖日价格、持仓天数、区间最低价、最大回撤、恢复天数和 `completed` 标志，返回 `ItemRecoveryMetricDO`。不得通过选择历史最低价构造样本，也不得把未完成周期计入保守收益。

新增普通索引 `idx_torn_item_history_item_date(item_id,reg_date)`，不改变写入约束。不得在本功能迁移中重复执行历史去重脚本。

### 6.5 Liquibase 文件

新增：

`src/main/resources/db/changelog/1.0.1-2.0.0/1.9.5/item-price-alert.yaml`

包含三张表、必要索引和字段 remarks。`db.changelog-master.yaml` 仅追加该文件 include。规则种子不随应用启动自动启用；首批三个万圣囤货规则使用 Q=1、R=0.02、quote_ttl_seconds=180、hold_days=1～10，经回放后通过受审计配置脚本启用。

首批规则物品 ID 已核实：Love Juice=870、Green Stout=873、Keg of Beer=815、Crocozade=987、Damp Valley=986、Munster=530、Red Cow=532、Goose Juice=985、Taurine Elite=533、X-MASS=555、Feathery Hotel Coupon=367。糖节/圣诞观察规则默认 disabled。

## 7. 逐文件改动清单

### 7.1 修改现有生产文件

| 文件 | 具体修改 |
|---|---|
| `torn/service/data/TornBaseDataService.java` | 注入 `ItemPriceAlertService`；在 `saveItemHistory(resp)` 后、现有趋势播报前调用 `sendDailyAlertsSafely()`；不增加 Torn API 调用和新调度 |
| `torn/manager/torn/TornItemTrendManager.java` | 增加只读 `getMonitoredItemIds()`，按原三组顺序返回去重后的不可变列表；原预测和发送逻辑不变 |
| `repository/mapper/torn/TornItemHistoryMapper.java` | 新增 `queryStableItemIds(...)`、`queryEventWindowMetrics(...)`、`queryRecoveryWindowMetrics(...)` 方法签名 |
| `repository/dao/torn/TornItemHistoryDAO.java` | 为三个新查询增加空列表保护和批量调用；不改现有 `queryItemComparison()` |
| `src/main/resources/mapper/torn/TornItemHistoryMapper.xml` | 新增历史稳定过滤、单物品事件窗口和恢复周期 SQL，不修改原七截面查询 |
| `utils/image/document/TableThemeEnum.java` | 注册 `ITEM_ALERT` 主题及对应 CSS 资源，不改主题解析失败语义 |
| `src/main/resources/application.yml` | 增加 W3B 地址、环境变量 Key、超时和每轮预算，不写入真实 Key |
| `db/changelog/db.changelog-master.yaml` | 追加 `item-price-alert.yaml` include |
| `pom.xml` | 不变；不新增依赖 |

### 7.2 新增生产文件

| 文件 | 具体职责 |
|---|---|
| `ItemPriceAlertService.java` | 日频总编排、异常隔离、候选并集、分组和调用预算，不写收益公式 |
| `quote/W3bItemQuoteConfig.java` | W3B 专用 RestClient、超时和只读配置 |
| `quote/W3bItemQuoteClient.java` | 三个公开 GET、字段映射、401/429/5xx/超时降级；不持久化、不组装群消息 |
| `quote/ItemQuoteService.java` | 同轮报价复用、请求预算、脱敏快照批量保存，不重复请求 |
| `strategy/ItemSignalEvaluator.java` | 定义候选评估输入/输出，仅三个生产实现 |
| `strategy/FestivalItemSignalEvaluator.java` | 单物品短窗节日窗口、证据等级、保守退出和失效判断 |
| `strategy/SeasonalRecoveryEvaluator.java` | 单物品恢复周期、实际持仓、最大回撤、目标需求窗口和独立证据等级 |
| `strategy/ItemAnomalyEvaluator.java` | 稳定池、日频异动与 W3B 二次确认，不计算交易收益 |
| `strategy/ItemDepthPriceCalculator.java` | 有效挂牌过滤、逐档深度、区间和盘口不足 |
| `strategy/ItemTradeReturnCalculator.java` | 买入上限、市场/非市场净利润、净率和理论年化 |
| `notice/ItemAlertDocumentAssembler.java` | 文本总结和 `TableDocument` 二层表头；缺失值显示“暂无盘口/观察” |
| `notice/ItemAlertNoticeService.java` | 通知审计、HTML 渲染、文本+图片同条发送、NapCat 成败判定与状态回写 |
| `torn/model/torn/items/alert/*` | §3 的枚举和值对象，不包含持久化 DO，不包含业务魔法值 |
| `torn/model/torn/items/alert/quote/*` | W3B 挂牌、交易员和报价包模型，明确时间和可空语义 |
| `repository/model/torn/itemalert/*` | 三个表 DO、`ItemNoiseStatsDO`、`ItemEventMetricDO` 和 `ItemRecoveryMetricDO`，字段 Javadoc 与 DDL/查询语义一致 |
| `repository/mapper/torn/itemalert/*` | 三个 BaseMapper，无复制 SQL |
| `repository/dao/torn/itemalert/*` | 规则批量读取、快照批量写入、审计唯一键与状态操作 |
| `resources/table-image/item-alert-table.css` | 物品提醒列宽、二层表头、正负收益颜色、长物品名换行；复用 `table-base.css` |
| `resources/db/changelog/1.0.1-2.0.0/1.9.5/item-price-alert.yaml` | 三表、索引、remarks，不包含历史修数 |

新增/修改 Java 文件使用 CRLF；类头使用实施时实际应用版本和日期。Javadoc 写真实业务约束，例如“市场卖出收入扣除 5% 后才是可分配净收入”，禁止写“因为某文档/B-XX 要求所以……”。

## 8. HTML 与群消息设计

### 8.1 组装方式

`ItemAlertDocumentAssembler` 直接生成两行 `TableRow`：

- 囤货第一行：固定字段表头 `rowSpan=2`；非市场指导价格组 `colSpan=5`、非市场保守收益组 `colSpan=3`、市场指导价格组 `colSpan=5`、市场保守收益组 `colSpan=3`。
- 囤货第二行：各通道自己的“当前价 / 买入区间 / 买入上限 / 保守卖价 / 目标卖区”和“单件净利润 / 净收益率 / 理论年化”独立子表头；主表不展示未标明口径的目标收益。
- 短窗事件的理论年化列使用弱化样式，不参与排序；跨季节恢复使用独立表，保留预估年化并增加历史最大回撤列，预计持仓不得复用短窗节日结束日。
- 清货/止盈表各通道指导价格组改为 `colSpan=3`，子列为“当前价 / 快速退出价 / 当前挂卖区间”，快速退出与挂卖不得共用一个字段；表头跨度必须按实际动作列数生成。
- 数据行不合并任何数据单元格；价格、存量、买区、买入上限、卖区、持仓分别独立列。
- 二层表头的分组合并只用于表头，不把多个指标塞入一个数据格。

固定列：物品、存量变化、买入起止日期、计划卖出日期、预计持仓天数；清货表展示清货起止日期。所有日期包含年份，天数只作辅助。不同物品报价时间不一致时增加独立报价时间列。指导价和收益均放在各自通道列组，Item Market 接入后不得复用非市场价格列。

清货/止盈表减少买入列；异常表只保留物品、当前参考价、存量变化、7 日变化、实时确认、证据和说明，不填充收益列。

### 8.2 渲染与发送

```text
ItemAlertTableBO
  → ItemAlertDocumentAssembler
  → TableDocument(ITEM_ALERT)
  → TableImageRenderer.render(...)
  → ImageQqMsg.fromBase64(...)
  + TextQqMsg(summary)
  → GroupMsgHttpBuilder(vipGroupId)
  → Bot.sendRequest(...)
```

同一事件每个“策略族＋动作”只生成一个分表和一张图，但所有分表图片与该事件总结放入**同一个** `GroupMsgHttpBuilder`，只调用 Bot 一次。内容过宽时按策略和动作拆表，不缩小到不可读字体，不把多个指标重新合并列，也不拆成多条群消息。

### 8.3 文案与显示名组装

`ItemAlertDocumentAssembler` 的文字总结采用稳健简洁语气，直接给出动作和禁忌，不使用过度口语化表达。显示别名只留在展示层：30E 可在总结中合并指代 Taurine Elite 与 X-MASS，5N酒对应 Green Stout，啤酒桶对应 Keg of Beer，节日统一称“酒节”。别名不得进入规则匹配、报价查询、收益计算或通知键。

Assembler 输入必须包含本轮全部有效信号，不能沿用视觉稿中的代表物品子集。30E 合并称呼不产生合并行，两个物品仍分别生成表格行。`ItemAlertDocumentAssemblerTest` 增加一组轻量断言，验证别名只影响显示文本、30E 不合并数据行，以及输入的有效物品均出现在对应动作表。

### 8.4 视觉验收

使用真实 Chromium 集成测试生成 PNG，人工检查：

- 二层表头对齐，非市场/市场各三个子列不错位；
- 物品名换行不覆盖相邻列；
- 价格、存量和收益的正负号、单位清晰；
- “暂无盘口”不显示为 0；
- 文本总结与表格在同一条群消息中，摘要位于图片前。

## 9. 测试方案（收敛为 6 个新测试类）

| 测试 | 主要证据 | 用例边界 |
|---|---|---|
| `ItemAlertPricingTest` | 同时覆盖深度和收益两个纯计算器 | 2×90/3×100 在 Q=4 时 VWAP=95、Q=6 盘口不足；P估值=100/r=10% 下 B=90 通过、B=108 不通过；B=100/S=110/D=10 的双通道收益与年化、180 秒边界和非法输入；不做全组合矩阵 |
| `ItemAlertStrategyTest` | 三个评估器的主要业务分支 | 同类型相反机制、B 级只观察、窗口失效、保守退出失败、毛刺/缺历史排除；7 天前=100/当前=120 时实时 126 确认、98 排除；同一物品短窗清货 A 与恢复囤货 B 不互相继承，单周期恢复不升级，历史实际持仓与当前预计持仓分离并展示历史最差回撤 |
| `W3bItemQuoteClientTest` | 第三方成功与主要失败契约 | Mock RestClient：挂牌+交易员成功映射、sponsored 排除、429/401 降级；不真实调用外部服务 |
| `ItemAlertNoticeServiceTest` | 分组、审计和 Bot 接线 | 同节日多物品、两种策略族和多动作仅调用 Bot 一次、文本+多图同请求、SENT/PENDING 防重、FAILED 仅按冻结内容重试、NapCat 非 0 失败 |
| `ItemAlertDocumentAssemblerTest` | 表格结构、文案和缺失语义 | 两行表头 span、数据单元格不合并、双通道指导价/存量/收益各自独立列、快速退出与挂卖分离、暂无盘口、异常不填收益；短窗年化弱化、恢复表预计持仓与历史最大回撤、买卖及清货窗口均显示含年份日期；别名仅影响展示、30E 不合并行、全部有效物品均入表 |
| `TornItemHistoryMapperTest` | 真实 PostgreSQL 行为 | @Rollback 构造正价格/零价/毛刺/不足 200 条和完整/进行中窗口，验证稳定 ID、事件中位基线、恢复周期实际持仓与最大回撤、完整样本标志与空集合 |

修改既有 `TornBaseDataServiceTest` 仅增加一项接线断言：历史保存后调用新提醒，且不增加 Torn API 调用；新增提醒异常不影响既有趋势播报。

真实验证：

1. 新 Liquibase 在空库升级和重复启动均可执行；三表、索引、remarks 与 DO 一致。
2. 运行现有 HTML Chromium 集成测试并新增物品主题实际 PNG 验收；未设置集成开关时不得声称图片测试已执行。
3. 上线前用匿名或注册用户 Key 做少量只读 W3B smoke，记录字段和时效，不发送 VIP 消息。
4. 使用只读历史回放确认异常 20%/5% 初始阈值后才开启异常推送；不为了命中已知包装纸案例反向调参。

明确不做：getter/setter、私有实现、框架行为、逐物品复制测试、全类型组合测试、为覆盖率新增重复 Service 测试、与本功能无关的全量历史治理。

## 10. 验收与 Review 标准

| 编号 | 必须提交的证据 |
|---|---|
| T1 | `spiderItems()` 在历史保存后调用新提醒，无新平行调度和额外 Torn 物品 API |
| T2 | 同一 item_type 的不同物品可生成相反动作，规则只按 itemId 命中 |
| T3 | Taurine Elite、X-MASS 不走万圣产出规则，金卡按净消耗规则 |
| T4 | 日频 market_price 只用于历史参考，实时非市场价格来自 W3B，无混合均价反推 |
| T5 | Q 件买入使用逐档 VWAP，盘口不足、过期报价和报价超预算均降级 |
| T6 | 买入上限使用独立 P估值和预计退出窗口保守卖价，不与 B(Q) 自引用；当前交易员价不冒充未来退出，保守不达标时目标高收益也不能发正式囤货 |
| T7 | 市场扣 5%、非市场不扣，同通道价格绑定；短窗 D=节日结束日−当前Torn日，恢复生产信号按目标退出节日计算预计持仓，历史样本使用实际持仓，两套口径不混用 |
| T8 | 缺 Item Market 盘口时市场列显示不可用，不存在 Bazaar 冒充市场的实现 |
| T9 | B 级不生成正式囤货；异常须同时满足稳定历史、7 日 20%、至少 3 条挂牌和实时 5% 确认；糖节/圣诞不自动启用 |
| T10 | 同节日的多物品和多动作分表只调用 Bot 一次，文本+多图同请求，基础任务重试不重复播报 |
| T11 | HTML 二层表头通过结构测试和真实 PNG 验收；双通道指导价与收益各自独立，数据单元格不合并 |
| T12 | W3B 失败、超时、401、429 不影响基础数据任务，不输出 Key 或完整敏感响应 |
| T13 | 三表迁移、普通历史索引和真实 Mapper 过滤通过；未重复执行历史去重 |
| T14 | 通知审计唯一键、PENDING/SENT/FAILED 状态和 NapCat 成败判定符合 §5.7 |
| T15 | 功能、测试、注释均收敛；无重复算法、无大量逐物品测试、无“因为文档要求”注释 |
| T16 | 短窗与恢复策略的窗口、证据等级和年化展示独立；同一物品短窗清货 A 不得继承为恢复囤货 A |
| T17 | 恢复策略通过规则锚点确定样本，不挑事后最低点，单完整周期只观察；历史实际持仓/最差回撤与当前预估值分离，未完成周期不计入保守收益 |
| T18 | 研究结果和生产表格的买入、卖出、清货窗口均显示含年份的具体日期，不仅显示相对节日偏移或持仓天数 |

P0（Key 泄露、伪造市场价格、错误费用导致大规模误导、生产不可用）和 P1（单物品规则错配、重复群消息、主链路失败、收益公式错误）必须阻断。P2/P3 只记录，不借此扩大首版范围。

## 11. 实施顺序

1. **纯模型与计算**：枚举、record、深度价格、收益计算及 `ItemAlertPricingTest`。
2. **Schema 与历史过滤**：三表、普通索引、Mapper/DAO 和真实数据库测试；先确认迁移方案再实施。
3. **W3B 适配**：专用 RestClient、三个只读接口、脱敏快照和成功/失败契约测试。
4. **策略与编排**：三个评估器、日频入口、调用预算、市场缺失降级；恢复规则在单物品回放通过前只装配不启用。
5. **通知与 HTML**：Assembler、主题 CSS、审计、Bot 成败判定和真实图片验收。
6. **规则启用前验收**：历史只读回放和少量第三方 smoke；Item Market 缺口 Q1 未闭环前保持市场降级，最后才启用正式规则。

每一步只修改本方案列出的文件；若必须新增包、依赖、表或生产入口，先返回方案评审，不在开发中自行扩张。

## 12. 完成与停止条件

完成条件：

- B-01～B-28 与 T1～T18 有对应实现和证据；
- 编译/静态检查通过，6 个新测试类和直接相关既有测试通过；
- Schema、真实 SQL、第三方成功/失败契约、通知幂等和 HTML 图片按风险完成验证；
- Item Market 缺口 Q1 未闭环时市场保持明确降级，没有伪造默认值；
- 无未解决 P0/P1，无新增敏感数据、可用性或重复通知风险。

停止条件：

- 达到以上验收后，不再增加跨通道套利、全物品盘口采集、通用框架、额外回测或无关重构。
- 若实施中发现必须改变现有历史写入、股票通知链或通用渲染器，立即暂停并回到方案评审。
