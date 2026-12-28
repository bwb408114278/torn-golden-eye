# OC 推荐收益混算与机会成本排序 技术实施方案

## 1. 文档信息

- **文档类型：** 长期技术实施方案、开发与 Review 验收基线
- **适用项目：** Golden-Eye
- **适用版本：** 1.9.x（分支 `feat-oc`）
- **关联业务文档：** `.ai/knowledge/oc/oc_recommend_mixing_baseline.md`（长期业务基线；结论编号 C-A..C-L，撤销清单 R1–R26）
- **适用功能：** `OC推荐`（`OcRecommendStrategyImpl`）、`OC分配`（`TornOcAssignService`）
- **设计状态：** v1.10 核心标记与推荐标尺解耦及同/跨队核心大众分层修正已实施并完成聚焦单测；待技术专家 Review
- **风险等级：** L3（收益与金额口径、成员资源占用、共享 DO 被就地改写、配置缺省回退）
- **维护职责：** AI 技术专家维护本文；开发人员只按本文改代码、数据与测试，不自行调整口径

### 修订记录

| 版本 | 日期 | 变更 |
|---|---|---|
| v1.0 | 2026-10-22 | 初版 |
| v1.1 | 2026-10-23 | 代码精读后修订：修正 MeasuredOcYieldEstimator 聚合键（oc_id → oc_name+rank+faction_id）及链式人天还原方式；修正被锁死人天范围（progress>0 成员）；补充 findRecrutList 归一化逻辑改造；补充全帮派稀缺度数据加载；从推荐/分配主链路删除 isReassign 传递；修订 OcRecommendBadgeResolver 门槛方案（选方案B）；补充 OcYieldEstimatorRegistry @Order 约束 |
| v1.3 | 2026-10-25 | **钱只做排序内核、不再对外展示**（业务依据 C-M6~C-M9 / 基线 v2.5）：§6.1 人天常量 4.5→6.0，§6.2 硬门槛改为可信度加权（MEASURED_PRIOR_ATTEMPTS=10）+ 新增 OcYieldContext（时间基准与岗位编制）与岗位数兜底，§7.1 增加百分制换算（OcRecommendRating），§8.6/8.7 徽章与理由改为纯百分制、移除金额 |
| v1.4 | 2026-10-26 | **成功率准入口径收紧**（业务依据基线 v2.6 / C-D7）：撤销「矩阵无记录按能力未知可填」，改为「岗位有要求时必须有实测记录且达标」，口径收敛到 `OcSlotEligibility#eligible`；§8.1 候选构建说明同步更新 |
| v1.2 | 2026-10-25 | **排序层改为「单位人天产出 × 开动紧迫度」**（§7 全面改写，业务依据 C-M1~C-M5 / 基线 v2.4）：替代概率与被锁死人天退出评分、占用成本常量删除、评分恒非负且不做正负过滤、理由追加单位人天产出；OcOpportunityCost/Ranker 更名为 OcRecommendScore/Ranker，新增 OcRecommendStartUrgency；徽章门槛按货币量级重标 |
| v1.5 | 2026-10-26 | **评分层拆分为独立方案**：个人 × 岗位的边际价值（ΔV）改用 DAG 求值并按帮派增量排序，队级「单位人天产出」降为无图 OC 的回退口径。口径、替补标尺、结局奖励表与验收用例见 `.ai/knowledge/oc/oc_position_marginal_value_design.md`（v0.1）。本文 §7 的排序键在接入后由新方案取代 |
| v1.6 | 2026-10-27 | **DAG个人×岗位方案实施**：§7改为最高胜任等级分组、R6跨OC、同OC ΔV；展示分与完整顺序单调不减；补rewardValue、缺奖励回退、分配后基准队伍与Lock Stock链初始化。业务基线v2.8、评分方案v0.7同步 |
| v1.7 | 2026-10-29 | **真实时间与DAG补位排序实施**：§7改为有效层级锚点、真实readyTime、核心8h容差、新队2.5h、同时间ΔV和同ocId选坑；展示分按业务优先级且允许并列；分配推进时间进入下一人候选OC；原三用户与6帮真实回放同步。业务基线v2.9、评分方案v0.8同步 |
| v1.8 | 2026-10-31 | **大锅饭候选分层实施**：推荐与分配在严格准入后、DAG计算前调用 `getRotationOcNames`；有可填大锅饭候选时排除其他OC，无候选才下探。推荐遇非大锅饭baseline且存在大锅饭候选时清除baseline；当前大锅饭及下探保留baseline。shimri回放转为7级WoO/BftP。业务基线v2.10、评分方案v0.9同步 |
| v1.9 | 2026-11-03 | **同队真实换岗实施**：推荐在存在同队候选时复制并腾空baseline槽位，使保持与移动共用DAG基准；Ranker先判断是否存在严格更优同队候选，没有则全部过滤，有则保留备选。新增 `buildPositionChangeReason` 与“队内换岗”INFO徽章，跨队readyTime及分配不变。Simon生产入口不再反向推荐。业务基线v2.11、评分方案v0.10同步 |
| v1.10 | 2026-12-04 | **核心标记与推荐标尺解耦实施**：新增 `1.9.7/oc-slot-benchmark.yaml` 为 `torn_setting_oc_slot` 增加 `is_core` 与 `benchmark_pass_rate` 并按整5分档初始化67岗；`TornSettingOcSlotDO.overridePassRate` 仅覆写准入门槛并保留通用属性；`OcFlowSubstitutePolicy` 与 `OcRecommendRanker` 改为严格读显式字段，主推荐同OC核心优先、负边际同/跨OC均大众优先且禁用核心8h容差。业务基线v2.12、评分方案v0.11同步 |

> 本文回答「改哪些文件、改成什么样、怎么验证」。业务口径一律以业务基线为准，本文不重新定义口径；出现冲突时以业务基线为准，并同步修订本文。v1.9 起，候选池先执行大锅饭分层，同队换岗按原岗腾空的真实移动判优，再按真实时间和DAG补位排序；此前实施步骤只作历史记录。

---

## 2. 目标、边界与不做事项

### 2.1 本轮可验收目标

| 编号 | 目标 | 验收方式 |
|---|---|---|
| T1 | 有可填大锅饭岗位时只看大锅饭，没有才下探 | 大锅饭与已停转低级队同时可填时仅返回大锅饭；大锅饭无OC/无空位/能力不足时允许名单外OC进入推荐与分配 |
| T2 | 成功率矩阵无记录或实测不足的成员不再被错误放行 | 构造有门槛岗位但成员无记录/低于门槛，推荐结果不包含该岗位；全部无合格岗位时按C-D7返回空 |
| T3 | 现有队伍排序统一为「真实readyTime + 有效层级 + DAG ΔV」，两种分钱模式共用同一套规则 | 同一份快照下 `EQUAL` 与 `COEFFICIENT` 帮派的候选相对顺序不因评分公式分叉；长期人天只作诊断 |
| T4 | 把「`ready_time` 为空」识别为 **新队** 这一正常状态，而不是异常或已停转 | 对 `readyTime == null` 的招募中OC执行推荐：正常返回，新队位于明确等待2小时与3小时之间；已停转队优先于新队 |
| T5 | 同分结果可复现 | 同一快照连续两次推荐得到完全相同的顺序 |
| T6 | 纯道具奖励的 OC 不被判为 0 产出 | `Ship Happens` / `Window of Opportunity` 的度量值 > 0 |

### 2.2 改动范围：代码层最小化，不收缩需求

最小改动约束的是**每个改动点的代码形态**，不是可以少算几条口径。能改一行不改一段，能加一个分支不新建一套体系，能不新建类就不新建；口径需求一条不减。下表逐条给出最小代码改法及其改动量。

| 缺陷 | 最小代码改法 | 改动量 |
|---|---|---|
| D1 `readyTime` 为空 | 这是**新队**的常态：无人加入时 Torn 不返回预计开动时间，不是异常。新增 `OcPhaseEnum` 三态（新队 / 未开动 / 停转）+ 一个解析方法，替换三处 `getReadyTime().minusDays(1)` 直调；新队不做「减一天」补偿 | 新增 2 个类型 + 3 处调用点各 1 行 |
| D2 注释 99 与代码 95 不一致 | 只改注释文案，不动逻辑 | 1 行 |
| D3 无 OC 级去重 | **不改**。同一 OC 的多个空位各自独立进入推荐，保留「一个 OC 可占满 Top-N」的旧行为——多人同时抢同一岗位时，抢位失败后同队的第二个岗位仍值得加入，不该让用户再请求一次指令（业务基线 C-L1 / 5.11） | 0 行 |
| D4 无确定性 tie-break | 现有比较器尾部追加两个 `thenComparing` | 2 行 |
| D5 `checkIsReassignRecommended` 忽略帮派 override 与 rank | 不改判断逻辑，只改 Javadoc 并收窄调用方（不再作为准入闸门） | 0 行代码 |
| D6 系数缺行静默返回 0 | `return ZERO` 改成一条 warn 日志 + `return ONE` | 2 行 |
| D8 两套并行推荐引擎 | 本轮只改 `OC推荐` / `OC分配` 这一套 | 不动 |
| D9 重复的 `OcPreparationTimeCalculator` | 与本轮无关 | 不动 |
| D10 推荐理由靠中文串解析 | **保持理由文案逐字不变**，只用枚举收敛阈值来源，不碰 `OcRecommendBadgeResolver` 与既有断言 | 同类内重构 |
| D11 名单外 OC 无 `income` 历史 | 由度量层的映射策略承接，不加数据、不加表 | 新增 1 个策略实现 |
| D12 `expected_reward` 有 2 个 0 | 纯数据修数；映射值改由该字段驱动，见 §9.1 | 0 行代码 |
| D13 ending 不可观测 | 与收益度量无关 | 不动 |
| D16 名单行与开关行不一致 | 已由数据修复（本地库补 9356 开关行）。代码侧保留一处只读自检：名单与开关不一致时打 WARN，避免同类缺口再次被当成计算结论 | 约 10 行，见 §9.3 |

### 2.3 明确不做

- 初版R6不新增表、字段或索引；v1.6仅增加DAG `reward_value` 幂等列与缺失链配置，不建替补标尺表，不做无关Schema变更
- 不引入新依赖（不使用新的数学或缓存库）
- 不重写 `OcRecommendStrategyImpl` 指令层与其消息渲染
- 不改 `OcRecommendBadgeResolver` 与理由文案格式
- 不做「等下一次刷新」的期权定价（业务基线 5.9 明确不做）
- 不新建第二套推荐引擎，不合并现有两套
- 不改写 `torn_setting_oc_reassign_oc` / `_faction` 的任何数据（配置是否开启由运营决定，代码只负责把不一致暴露出来）

---

## 3. 现状基线（已核验）

### 3.1 生产调用链

```text
OcRecommendStrategyImpl.handle                 // 指令入口，含 refreshOc(1)
  → TornOcRecommendService.recommendOcForUser(user, topN, joinedOc)   // 单人推荐
  → TornOcRecommendService.queryCurrentOcStatus(...)                 // 当前岗位状态
  → TornOcRecommendManager.calcRecommendScore / buildRecommendReason  // 评分与理由

TornOcAssignService.allocateGlobally(...)      // 多人批量分配（另一入口）
  → findCandidatesForUser → calcRecommendScore
```

### 3.2 现有评分：两套互不可比的量纲

`TornOcRecommendManager` L143-190 存在两个分支，**时间权重在两支里是反的**：

| 分支 | 公式 | 时间权重 |
|---|---|---|
| 非大锅饭（L155-167） | `(成功率分 × 权重档 × 0.1 + rank × 10) × 0.8 + 时间分 × 0.2` | 20% |
| 大锅饭（L172-190） | `(系数 × 4 + 成功率分 × 权重档 × 0.1 + rank) × 0.2 + 时间分 × 0.8` | **80%** |

两支把「等级 ×10」「系数 ×4」「权重档 ×0.1」硬拼在同一个加式里，系数与 rank 的换算比例是人为约定，**没有任何共同的物理量纲**。结果：

- 名单内与名单外的分数不可比，只能靠 `isReassign` 二选一分支；
- 权重无法从业务目标反推，改一个常数就改变全部相对顺序；
- 大锅饭帮派里时间压倒一切（80%），等级只占 `rank × 0.2`（rank 10 贡献 2 分，而时间分 0-100）。

### 3.3 五个必修阻断点

| # | 位置 | 现象 | 违反 |
|---|---|---|---|
| B1 | `TornOcRecommendService` L79-81、L160-168 | `shouldSkipOc` 用 `getRotationOcNames` 过滤候选 OC，名单外 OC 永不进入候选池 | R2 |
| B2 | `TornOcAssignService` L188-191 | 同上，批量分配时名单外 OC 被 `continue` | R2 |
| B3 | `TornOcRecommendService` L69-72 | 成员根本没有成功率记录时直接 `return List.of()`；L181-183 再对单个岗位做一次 `matchedData == null` 跳过 | R10 |
| B4 | `TornOcRecommendService` L153 / L259 / L262 | `getReadyTime().minusDays(1)` 未判空，招募中 OC 的 `ready_time` 可为空 | T4 |
| B5 | `TornOcAssignService` L166 / L219-236 | 就地把共享 `TornFactionOcDO.readyTime` 改写后 `plusDays(1)` 再回滚，异常路径会污染同一请求内的其它读取 | 稳定性 |

---

## 4. 目标架构

### 4.1 四层切分

```text
① 候选生成   现有查询（招募中 OC + 空位 + 成员成功率）保持不变
② 度量       OcYieldEstimator 把「一个 OC / 一条链」折算成 期望净产出 与 期望人天
③ 排序       OcOpportunityCostRanker 用机会成本给候选排序，并按确定性决胜
④ 输出       OcRecommendationVO 扩展字段，指令层渲染不变
```

②③ 是纯函数，不碰数据库、不读系统时间以外的外部状态（时间由调用方传入 `now`），可脱离 Spring 单测。

### 4.2 包规划

`service/faction/oc/recommend` 现有 2 个文件，直接塞入度量与排序会让职责混在一起；按既有工程习惯（`service/faction/oc` 下已按 `chain` / `matching` / `search` / `timeline` 等职责分子包）新增两个子包：

```text
torn/service/faction/oc/recommend/
├── TornOcRecommendService.java            （修改，留在原包）
├── TornOcAssignService.java               （修改，留在原包）
├── metric/                                 （新增子包：把 OC 折算成收益与人天）
│   ├── OcYieldEstimate.java
│   ├── OcYieldEstimator.java
│   ├── MeasuredOcYieldEstimator.java
│   ├── MappedOcYieldEstimator.java
│   ├── OcYieldEstimatorRegistry.java
│   ├── OcYieldContext.java                 （v1.3：时间基准 + 每队岗位编制）
│   └── OcChainValueReducer.java
└── rank/                                   （子包：推荐评分与排序）
    ├── OcRecommendScore.java
    ├── OcRecommendRating.java              （v1.3：货币量纲 → 百分制）
    ├── OcScarcityEstimator.java
    ├── OcRecommendRanker.java
    ├── OcRecommendStartUrgency.java
    ├── OcRecommendTimeSupport.java
    └── OcRecommendTunings.java

torn/model/faction/crime/recommend/         （已存在，新增模型后 8 个文件）
├── OcRecommendCandidate.java               （新增 record）
├── OcYieldSourceEnum.java                  （新增 enum）
├── OcRecommendOutcomeEnum.java             （新增 enum）
├── OcPhaseEnum.java                        （新增 enum）
└── ...（既有 OcRecommendationVO / OcSlotDictBO / OcRecommendTableBO）
```

拆包规则：单个包超过 10 个文件时按职责再拆（当前两个新子包分别为 6 和 5，不再拆）。

### 4.3 设计模式与泛型落点

| 手法 | 落点 | 解决的具体问题 |
|---|---|---|
| 策略模式 | `OcYieldEstimator` + `Measured` / `Mapped` 两实现 | 名单内有实测、名单外只有映射；用同一接口让上层不再区分「在不在名单」 |
| 注册表 + Spring 注入 | `OcYieldEstimatorRegistry` 注入 `List<OcYieldEstimator>` | 以后新增估算来源只加实现类，不改调用方 |
| 泛型归约 | `OcChainValueReducer<T>` | 链聚合对「实测链」与「配置链」两种输入结构是同一算法，用 `Function<T, …>` 抽取差异，避免写两遍 |
| 组合比较器 | `OcRecommendRanker` | 排序键 + 决胜键按顺序组合，决胜规则集中一处，不再散落在两处 `.reversed()` |
| 不可变 record | `OcYieldEstimate` / `OcRecommendScore` / `OcYieldContext` / `OcRecommendCandidate` | 排序过程中不再改写 DO（消除 B5 一类副作用）；上下文承载一次请求内的只读事实 |
| 纯函数换算 | `OcRecommendRating` | 货币量纲只做排序，对外统一换算成百分制，展示口径收敛在一处 |

---

## 5. 领域模型（新增）

全部放在 `torn/model/faction/crime/recommend/`，不可变 record / enum，组件写 `@param`。

| 文件 | 形态 | 内容 |
|---|---|---|
| `OcYieldEstimate` | record | `BigDecimal expectedNetReward`（期望净产出）、`BigDecimal expectedMemberDays`（期望占用总人天）、`OcYieldSourceEnum source`；方法 `netPerMemberDay()` = 前者除以后者，人天为 0 时返回 `BigDecimal.ZERO` |
| `OcYieldSourceEnum` | enum | `MEASURED`（实测 UPH）、`MAPPED`（等级映射）、`CHAIN_MAPPED`（链映射，含前置人天） |
| `OcRecommendOutcomeEnum` | enum | `IRREPLACEABLE`（替代概率≈0）、`SCARCE`、`SUBSTITUTABLE`、`UNKNOWN`，用于对外解释，**不参与排序** |
| `OcPhaseEnum` | enum | `NEW_TEAM`（无人加入，无 `readyTime`）、`NOT_STARTED`（`readyTime > now`）、`PAUSED`（`readyTime <= now`） |
| `OcRecommendCandidate` | record | `TornFactionOcDO oc`、`TornFactionOcSlotDO slot`、`TornSettingOcSlotDO requirement`、`Integer passRate`、`OcYieldEstimate estimate`、`OcRecommendScore score`、`BigDecimal marginalValue`（可空；null表示不参与锚点和ΔV决胜，按时间/层级/空位推荐） |

`OcRecommendScore` / `OcRecommendRating` / `OcScarcityEstimator` 属排序层，放 `recommend/rank` 包；
`OcYieldContext` 属度量层，放 `recommend/metric` 包。

---

## 6. 度量层实现（`recommend/metric`）

### 6.1 统一公式

```text
期望净产出 = (reward_money + Σ按 '#' 拆分的 reward_items_value) × Π(链上各步成功率) − 预期道具成本
期望人天   = (链上各步 团队人数 × 6.0 天) 之和
团队人数   = 目录配置 required_members > 该队实际岗位数 > 1
量纲       = 期望净产出 / 期望人天        （元 / 人天）
```

**v1.3 修正**：单岗位期望占用天数由 4.5 改为 **6.0**（实测中位数，基线 C-M6）；团队人数由
`max(1, required_members)` 改为 `OcYieldContext.teamSize`，配置缺失时退到 `torn_faction_oc_slot`
的实际岗位数（基线 C-M7）。旧口径在 1~6 级 OC 上把人数当成 1，使低级队人天低估 3~6 倍。
`OcRecommendTunings.MEMBER_DAYS_PER_SLOT` 是分母的唯一来源。

- 奖励必须用 `reward_money + Σitems`，`reward_items_value` 是 `#` 分隔串，**空串要当 0**（T6）。
- 链上各步成功率取自成员在该岗位的成功率不是本层职责；本层使用 **OC 级成功率**：已有实测取实测，无实测取 `torn_setting_oc` 映射。
- 每步都乘成功率，等价于「奖励只在叶子成功时结算」；分母是全部尝试步数的人天，不做额外转化率折算（实测转化率仅用于校准映射值，见业务基线 4.8）。

### 6.2 策略选择

```java
public interface OcYieldEstimator {
    boolean supports(OcYieldSourceEnum source);

    OcYieldEstimate estimate(TornFactionOcDO oc, OcYieldContext context);
}
`

`OcYieldContext`（v1.3 新增）承载一次批量估算内共享的只读事实：`snapshotTime` 与按
「OC名称+等级」索引的 `teamSizeByOc`。估算器因此保持无状态、不读系统时间、不逐个查库；
岗位编制在 `estimateAll` 里用 `ocSlotDao.queryListByOcId` 查一次，同名多实例取最大值而不是求和。``

| 实现 | `supports` | 数据来源 |
|---|---|---|
| `MeasuredOcYieldEstimator` | `MEASURED` | `torn_faction_oc_income`：按 `(oc_name, rank, faction_id)` 跨历史实例聚合，不按当前活跃 oc_id 查询（同名 OC 每次招募产生新 oc_id，活跃实例无历史记录）；链式 OC 各步独立聚合后由 OcChainValueReducer 归约（单步聚合无法覆盖其他步骤的人天）；`final_income` 是链级净收益快照，不当个人份额 |
| `MappedOcYieldEstimator` | `MAPPED` / `CHAIN_MAPPED` | `torn_setting_oc.expected_reward` + `torn_setting_oc.required_members` + `torn_setting_oc_chain` |

`OcYieldEstimatorRegistry` 负责把两种来源合成唯一量纲；**判定只看有没有历史实例**，不看是否在大锅饭名单：

```text
该 OC (oc_name, rank, faction_id) 在 torn_faction_oc_income 中尝试次数 n = 0  → 直接取 MAPPED / CHAIN_MAPPED
否则                                                                       → 实测 × n/(n+10) + 映射 × 10/(n+10)
```

**v1.3 修正**：v1.2 及之前是「成功样本数 ≥ 3 走纯实测，否则整体退回映射」的硬门槛
（`MIN_MEASURED_SAMPLES`）。它有两个毛病：6 次成功的样本标准误约 ±28% 却被当成真值顶到最前面；
恰好差一次样本的 OC 又整段退回偏差 −37%~+39% 的等级阶梯。改为可信度加权（基线 C-M8），
权重常量 `OcRecommendTunings.MEASURED_PRIOR_ATTEMPTS = 10`：509 次尝试约 98% 取实测，
11 次尝试约 52% 取实测。人天取实测分支的值（含链折算），与映射分支同一量纲。

两个实现类保留 `@Order`（`MeasuredOcYieldEstimator` 优先），`supports` 仍用于映射侧的实现查找。

### 6.3 链聚合（泛型归约）

```java
public final class OcChainValueReducer<T> {
    public OcYieldEstimate reduce(List<T> steps,
                                 Function<T, OcYieldEstimate> valueOf,
                                 Function<T, Integer> stepIndex);
}
```

归约规则（两条，集中在这一个类里，不许在调用方重复）：

1. **奖励只取叶子**：`expectedNetReward` 等于 `stepIndex` 最大的那一步的奖励，前置步骤不累加；
2. **人天累加全部步骤**：`expectedMemberDays` 等于所有步骤人天之和。

这样「实测链」（输入是 `TornFactionOcDO` 列表）与「配置链」（输入是 `torn_setting_oc_chain` 行列表）复用同一归约，差异只在传入的 `Function`。

### 6.4 数据来源表

| 需要的事实 | 来源 | 说明 |
|---|---|---|
| 奖励（现金 + 道具） | `torn_faction_oc.reward_money` / `reward_items_value` | 对名单内外**全部** OC 都有值 |
| 实测链级收益 | `torn_faction_oc_income` | 仅覆盖大锅饭池；`final_income` 是链级快照，不能当个人份额 |
| 映射收益 | `torn_setting_oc.expected_reward` | 口径 B（成功时奖励 × 成功率），本轮先修数据（§9.1） |
| 链结构 | `torn_setting_oc_chain`（`parent_oc_name/rank` → `child_oc_name/rank`，`sequence_no`） | 读取 `enabled = 1 and deleted = 0` |
| 岗位人数 | `torn_setting_oc.required_members` | |
| 单岗位期望占用天数 | `OcRecommendTunings.MEMBER_DAYS_PER_SLOT`，默认 6.0 | 实测占用（create_time→ready_time）中位数 5.0~6.6 天（基线 C-M6） |
| 每支队的团队人数 | `OcYieldContext.teamSize`：目录配置 > 实际岗位数 > 1 | 1~6 级 `required_members` 整体缺失，必须用岗位数兜底（基线 C-M7） |

---

## 7. 排序层实现（`recommend/rank`）

### 7.1 有效层级、真实时间与DAG排序（v1.7）

```text
tier(c)   = rank(c) + (核心岗 ? 1 : 0)
Rcore     = 存在“核心岗且 ΔV >= 0”候选的最高 tier
Rpositive = 存在“任意岗位且 ΔV >= 0”候选的最高 tier
锚点 R    = Rcore；不存在则 Rpositive；仍不存在则最高可填 tier

候选分组：
  主推荐 = tier <= R 且 ΔV >= 0
  后置   = tier <= R 且 ΔV < 0
  高层级后置 = tier > R
  无图/缺奖励/缺链值 = ΔV null，不参与锚点和ΔV决胜，仍按时间/层级/空位推荐
```

- 固定标尺仍按具体 `slot_code`：r7/8核心+5、大众+10，r9原门槛，上限85；r10未定义时为null。
- `ΔV = 本人替换标尺后的分结局期望收益 − 标尺替补期望收益`，用于锚点、同时间同rank同岗位类型的跨OC决胜和同ocId选坑。
- 同一ocId只按ΔV选坑，ΔV相同则业务并列；同名不同ocId不混用队内规则。
- R6 `单位人天产出 × 开动紧迫度` 只保留在 `OcRecommendScore` 作为诊断，不再参与现有队伍跨OC比较。

#### 7.1.1 成对比较与展示分

```text
不同ocId：
  同rank核心/大众不同 → 核心readyTime减8h后比较
  其他候选 → 真实readyTime升序；已停转按实际停转先后，停得久者优先
  新队null → now + 150分钟（位于明确2h与3h之间）
  时间相同 → tier降序
  tier相同且rank/核心类型相同 → ΔV降序
  仍相同 → 剩余空位数升序
  最后 → ocId / slotId稳定输出
```

- 使用稳定选择排序执行成对规则，避免把条件规则直接交给依赖传递性的 `Comparator`；候选规模为真实回放最大88ms/次。
- baseline与最终列表共用同一成对比较；有进度只看当前队、无进度可跨队。v1.9起同队先判断是否有严格更优候选，没有则当前最佳，有则保留其他同队备选。
- 批量分配使用OC副本携带推进后的readyTime，并在每次分配后递减剩余空位，下一个人的时间与空位决胜都使用最新状态。
- 展示分使用 `OcRecommendRating.ratingOfOrder(priority)`：`max(1,100-priority)`，priority从0开始；业务并列同分。
- R6对数分仅作诊断。徽章与理由仍不出现金额，`expectedNetPerMemberDay` 只供回放诊断。

### 7.2 替代概率（v1.2：仅用于稀缺度分档）

> v1.9.x 曾把该值乘进收益项，实测在本帮派恒为 1（rank 7 平均 76.9 人达标 vs 空位 1~6），
> 把收益整体抹成 0，因此移出评分；下面的口径与实现保持不变，只改用途。

```text
eligible = count(torn_faction_oc_user 中 该帮派、该 oc_name、该 position、pass_rate ≥ 岗位要求)
demand   = 该 OC 当前剩余空位数（含本 slot）
替代概率 = min(1, max(0, eligible − 我是否在 eligible 里 ? 1 : 0) / demand)
```

三个必须注意的实现细节：

1. **`faction_id` 兜底**：`torn_faction_oc_user.faction_id` 既有 0（全局默认）也有具体帮派。查询按 `(0, factionId)` 取并集，同一个 `(oc_name, rank, position)` 有帮派行时优先帮派行，否则用 0 行。
2. **与配置表的连接键不同名**：`torn_faction_oc_user.position` 是短码（如 `Assassin`），`torn_faction_oc_slot.position` 是全码（如 `Assassin#1`）。前者连 `torn_setting_oc_slot.slot_short_code`，后者连 `slot_code`。
3. **样本缺失返回 `null`**：该 `(oc_name, rank, slot)` 在矩阵里一条记录都没有时返回 `null`，由 §7.1 按中性处理。**不得**返回 0（会被当成「无人可替代」的错误高分），也**不得**为了平滑去套用其它岗位的比例。

替代概率每次推荐实时计算，不存在任何持久化的能力画像。

### 7.3 被锁死人天（v1.2：移出评分，仅保留口径说明）

> 该项是「别人已经等了多久」的沉没时间，不封顶、随观察时刻自己变大，且与等级无关；
> 曾导致等得久的低等级队压过马上开动的高等级队（基线 C-M4 / R27）。**不再参与排序**。
> 需要表达释放收益时使用稳定量「剩余空位 × 24h」，并在 Q17 全帮流转专题中统一建模。

```text
被锁死人天 = Σ（该 OC progress > 0 的成员 max(0, now − join_time) 天）
```

数据来自 `torn_faction_oc_slot.join_time` 与 `progress`，不需要估算。口径：

- **只统计 `progress > 0` 的成员**：`progress = 0` 的空转成员可自由换队不损失进度（业务基线 C-E7），不计入被锁死；`progress > 0` 的成员换队需重来，属于真实锁死；
- OC 状态必须是招募中（尚未进入执行）；
- 新队（`readyTime` 为空，即 `OcPhaseEnum.NEW_TEAM`）——无人有进度，该项为 0，这正是「新队不如停转队优先」的来源；
- 停转队（`readyTime` 早于 `now`）若存在有进度成员，该项自然最大。

### 7.4 比较器与决胜

```text
① 锚点分组：主推荐 → 负ΔV后置 → 高层级后置
② 同ocId：ΔV降序，相同则业务并列
③ 不同ocId：真实readyTime（同rank核心先减8h容差；新队取2.5h）
④ 时间相同：有效层级tier降序
⑤ tier相同且rank/核心类型相同：ΔV降序，V1不直接跨OC决胜
⑥ 剩余空位数升序
⑦ ocId / slotId仅作稳定输出
```

排序后只做一件事：

- **大锅饭候选分层（v1.8）**：严格成功率准入后、DAG计算前调用 `getRotationOcNames`。存在可填大锅饭候选时只保留这些候选；为空时才保留全部下探候选，推荐与分配一致。
- **同队真实移动（v1.9）**：存在同队候选时，`TornOcRecommendService` 复制baseline槽位并清空 `userId/passRate`，原岗由标尺替补接管；共享DO不改写。保持与换岗相对同一基准计算ΔV，同ocId不比较readyTime。
- **基线过滤**：跨队仍只输出严格优于当前岗位的候选。同队没有任何严格更优候选时全部过滤，由指令层输出“当前加入岗位已是最佳选择”；存在更优候选时，其余同队空位继续作为备选。
  存在大锅饭候选且baseline为非大锅饭时清除baseline，允许未开动成员直接跳入大锅饭；当前大锅饭及下探场景仍保留baseline。
- **不做正负过滤**：DAG负ΔV与高等级不胜任候选不因符号直接删除；严格准入无岗位或同队当前岗最佳时可以为空。
- **理由**：跨队继续调用 `buildRecommendReason` 展示真实等待；同队调用 `buildPositionChangeReason` 输出“队内换岗”，`OcRecommendBadgeResolver` 映射INFO色。

**不做 OC 级去重**（业务基线 C-L1 / 5.11）：同一 OC 的每个空位各占一行，允许一个 OC 占满 Top-N。同队多岗位是抢位失败后的备选梯度，`emptyCountMap` 保留为经济决胜键。

---

## 8. 接入改造（逐文件）

### 8.1 `torn/service/faction/oc/recommend/TornOcRecommendService.java`（324 行）

**前置加载**：在方法入口处一次性加载全帮派 `torn_faction_oc_user`（`ocUserDao.queryByFactionId(factionId)`），供 `OcOpportunityCostRanker` 计算替代概率时在内存中过滤，不为每个候选岗位单独查库。

| 位置 | 改动 |
|---|---|
| L53-57 入口 | 新增一次性加载：`List<TornFactionOcUserDO> factionOcData = ocUserDao.queryByFactionId(user.getFactionId())`，向后传入排序器 |
| L69-72 | 删除「成员无成功率记录即 `return List.of()`」早退。`userOcData` 允许为空列表，交由度量层退回映射值 |
| 历史名单过滤 | 早期曾删除 `shouldSkipOc` 与 `isReassign` 传递；v1.8按C-N6在严格准入后重新引入大锅饭候选分层，但不恢复旧 `isReassign` 评分分叉 |
| 候选构建（原 L173-189 `collectSlotsScore`） | **v1.4 修订**：口径收敛到 `OcSlotEligibility#eligible`——岗位有成功率要求时，成员必须有同一（OC、等级、岗位）的实测成功率且 ≥ 要求；矩阵无记录即不可填（撤销「能力未知按可填」）。候选构建处只保留 `eligibility == null \|\| !eligibility.eligible()` 的跳过 |
| L85-101 排序段 | 改为构造 `List<OcRecommendCandidate>` 交给 `OcOpportunityCostRanker.rank(candidates, currentBaseline, emptyCountMap, factionOcData, now)`；本地拼接的 `recommendComparator` 删除，`emptyCountMap` 保留并作为第 ④ 决胜键传入 |
| L143-155 `calculateCurrentScore` | 用新方法计算当前岗位的机会成本作为基线；`readyTime` 判空后再决定是否做「减一天」口径 |
| `findRecrutList` 内两处 `getReadyTime().minusDays(1)` | 这两处是**候选池归一化**——用户已在该 OC 时，其加入行为已将 readyTime 推出 +1 天，放入候选池前需归一化扣除，使比较公平。改法与评分调用点一致：先用 `OcRecommendTimeSupport.resolvePhase(oc, now)` 判断阶段，`NOT_STARTED`/`PAUSED` 时做 `-1 day`，`NEW_TEAM` 不减（新队 readyTime 为 null，也不存在用户已加入的情形，防御性保护） |
| L153 / L259 / L262（评分调用点） | 三处直调 `getReadyTime().minusDays(1)` 同样改为 `OcRecommendTimeSupport.resolvePhase(oc, now)`；「减一天」补偿只对 `NOT_STARTED` / `PAUSED` 生效 |
| L112-120 `queryCurrentOcStatus` | 逻辑不变，仅跟随 L138 的基线口径变化 |
| 类头 `@version` | 递增 |

`OcRecommendTimeSupport` 放在 `recommend/rank` 包内（final 类 + 私有构造），推荐与分配两个入口共用，避免同一套阶段判断写三遍。判定顺序固定：`readyTime` 为 `null` → `NEW_TEAM`；`readyTime` 晚于 `now` → `NOT_STARTED`；否则 → `PAUSED`。

### 8.2 `torn/service/faction/oc/recommend/TornOcAssignService.java`（298 行）

| 位置 | 改动 |
|---|---|
| 历史名单过滤 | 早期曾删除名单过滤及 `isReassign` 传递；v1.8在每人严格准入后重新按大锅饭候选分层，无候选才下探 |
| L198-203 | 保留 `setting == null`、成功率不达标、已分配的跳过；`matchedData == null` 不再跳过，改由映射值承接 |
| L206 | 评分改为机会成本口径，复用 `OcOpportunityCostRanker` 的候选构建与比较器；入口处一次性加载全帮派 `torn_faction_oc_user` 传入排序器，与推荐路径保持一致 |
| L166 | 删除就地的 `bestMatch.oc().setReadyTime(...plusDays(1))`。分配过程中把「预期开动时间」放进局部 `Map<Long, LocalDateTime> plannedReadyMap`，只在该方法内使用，不改共享 DO（B5） |
| L219-236 `buildOriginTimeMap` | 同上，不再 `oc.setReadyTime(targetTime)`，改为返回 `origin → planned` 两个 Map |
| L169-173 | 回滚逻辑随之上移为「不写入即无需回滚」，整段删除 |

### 8.3 `torn/manager/faction/crime/recommend/TornOcRecommendManager.java`（287 行）

| 位置 | 改动 |
|---|---|
| L143-190 `calcRecommendScore` 两个重载 + 私有实现 | **整体删除**。两套量纲是本次要消除的对象；调用方全部改走 `OcOpportunityCostRanker` |
| L270-279 `calcPassRateScore` | 保留私有，仅被理由文案使用；不再进入评分 |
| L284-286 `calcPriorityScore` | 保留私有，同上 |
| L227-265 `calculateTimeScore` | 保留，仅用于理由文案的「X 小时内停转」；L229 注释「新队 99 分」改为「新队按 95 分，低于 2 小时内停转队」（D2） |
| L114-138 `checkIsReassignRecommended` | 保留，Javadoc 改写为「判断该帮派是否大锅饭、且该成员是否达到名单内任一岗位要求；**仅用于展示与分钱口径判断，不参与推荐准入**」 |
| L195-222 `buildRecommendReason` | 输出文案保持不变；把散落的 `75 / 70 / 24h / 6h` 阈值收进 `OcRecommendOutcomeEnum` 的静态映射，方法体只做拼接 |

### 8.4 `torn/manager/setting/TornSettingOcReassignManager.java`

| 位置 | 改动 |
|---|---|
| `getRotationOcNames` | 名单派生实现不变。v1.8起推荐与分配在严格准入后调用：存在可填大锅饭候选时只保留这些候选，无候选才下探；不改变DAG与排序公式 |

删除或改动该方法会牵连 `TornOcIncomeService` L339、`TornOcBatchIncomeService` L95、`TornOcIncomeTransactionWorker` L215 与 `OcBenefitRankStrategyImpl`，属于分钱口径，本轮不动。

### 8.5 `torn/manager/setting/TornSettingOcCoefficientManager.java`

| 位置 | 改动 |
|---|---|
| L59 缺行分支 | 由 `return BigDecimal.ZERO` 改为：`log.warn` 打出 `ocName / slotCode / passRate / factionId` 后 `return BigDecimal.ONE` |

理由（真实需求）：系数为 0 会让有效工时归零，帮派分不出这个 OC 的收入且没有任何迹象；兜底为 1 至少保持「按工分分配」的既有语义，同时用告警把缺配置暴露到日志里。

### 8.6 `torn/model/faction/crime/recommend/OcRecommendationVO.java`（57 行）

保留现有构造器与全部字段（`reason` 文案不变，指令层无需改动），新增字段并新增一个构造器：

| 字段 | 类型 | 含义 |
|---|---|---|
| `recommendScore` | `BigDecimal` | **v1.6 起为完整排序的百分制展示分（1~100）**；与最终顺序单调不减，整数四舍五入允许同分 |
| `expectedNetPerMemberDay` | `BigDecimal` | 单位人天产出 V（货币单位），仅供内部诊断与回放日志，**不对外展示** |
| `substituteCount` | `Integer` | 除我之外可填人数；`null` 表示未知（仅展示） |
| `outcome` | `OcRecommendOutcomeEnum` | 稀缺度分档，仅用于解释 |

v1.2 删除了 `opportunityCost` 字段（与 `recommendScore` 同源，保留会造成两套口径）。
v1.3 把 `recommendScore` 的语义从货币量纲改为百分制（基线 C-M9 / R33），并保留
`expectedNetPerMemberDay` 作为内部诊断字段——金额不再出现在任何用户可见文本里。

`OcRecommendBadgeResolver` 的门槛改为百分制：

| 门槛（百分制） | 展示值 | 色调 |
|---|---|---|
| ≥ 60 | `评分 72` | SUCCESS（绿） |
| 35 ~ 59 | `评分 45` | INFO（蓝） |
| < 35 | `评分 21` | NEUTRAL（灰） |

评分徽章文本变为 `评分 72`（整数、无单位）；理由徽章只剩「停转时间」与「成功率档位」，
`单位人天 3.72M` 一节已删除（基线 C-M5 修订 / R33）。

### 8.7 `torn/service/faction/oc/image/OcRecommendBadgeResolver.java`（103 行）

| 位置 | 改动 |
|---|---|
| 评分文本 | v1.3：改为 `评分 + 整数`（`SCORE_PREFIX` / `SCORE_SCALE = 0`），不再除以 100 万、不带单位 |
| 评分着色 | v1.3：门槛改为 `60 / 35`（百分制），60 以上绿、35 至 59 信息蓝、35 以下中性灰 |
| 理由词表 | v1.3：删除「单位人天 X M」前缀映射（理由不再产出该段） |
| 测试 `OcRecommendBadgeResolverTest` | 同步更新为百分制文本与色调断言，并断言不出现金额单位 |

---

## 9. 数据与配置

### 9.1 `torn_setting_oc.expected_reward` 修数

映射值改由该字段驱动，因此必须先修掉两个 0 与系统性低估。口径固定为业务基线 4.10 的**口径 B**（成功时奖励 × 成功率）：

```sql
-- 幂等：只更新这两个 OC，且只在当前值明显偏低时更新
update torn_setting_oc set expected_reward = 128100000, update_time = now()
 where deleted = 0 and oc_name = 'Ship Happens'
   and (expected_reward is null or expected_reward < 128100000);

update torn_setting_oc set expected_reward = 148600000, update_time = now()
 where deleted = 0 and oc_name = 'Cleared for Takeoff'
   and (expected_reward is null or expected_reward < 148600000);
```

按工程约定放到 `db/pending/` 并在实施时由用户执行；不写进 Liquibase changelog（数据修数不进 Schema 变更集）。

### 9.2 新增常量（`OcRecommendTunings`）

| 常量 | 默认值 | 来源 |
|---|---|---|
| `MEMBER_DAYS_PER_SLOT` | `6.0` | v1.3 改为实测占用中位数：3 级 6.56 / 4 级 5.57 / 5 级 5.00 / 6 级 5.78 / 7 级 6.02 / 8 级 5.69 / 9 级 6.02 / 10 级 6.53，合计取 6.0（旧值 4.5 系统性低估约 25%，基线 C-M6） |
| `MEASURED_PRIOR_ATTEMPTS` | `10` | v1.3 新增：可信度加权权重（伪尝试次数），取代 `MIN_MEASURED_SAMPLES = 3` 的硬门槛（基线 C-M8） |
| `RATING_BASE_VALUE` / `RATING_FULL_VALUE` | `0.5M / 12M` | 仅用于R6诊断分；最终展示分由 `ratingOfOrder` 按业务优先级生成，业务并列同分 |

五个值都以 `public static final` 常量集中在一个 `final` 类里，不引入 `@ConfigurationProperties`：当前没有按帮派差异化调整的需求，新增配置管道只会增加装配复杂度。每个常量行末必须注释标注数据来源（实测窗口与口径），避免后续维护时被误改。

v1.3 已删除 `DEFAULT_DAILY_WAIT_COST`、`OCCUPANCY_COST_FACTOR`（随机会成本口径移除）与 `MIN_MEASURED_SAMPLES`（被可信度加权取代）。

### 9.3 配置一致性校验（D16）

`torn_setting_oc_reassign_oc`（名单）与 `torn_setting_oc_reassign_faction`（开关）是两张表，分别决定不同的事：名单决定**收益算哪些 OC**，开关决定该帮派**是否进入大锅饭结算与展示**。两者不一致时不会报错，只会静默地生效一半。2026-10-22 已出现一次实例：PTA 的开关行在本地库缺失，导致分析时把「本地缺配置」误判成「名单从未生效」；缺口已由数据补齐，本节的自检用于防止同类问题再次被当成计算结论。

在 `TornSettingOcReassignManager.warmUpCache()` 末尾追加一次只读校验：取 `getOcList()` 里出现的 factionId 集合，减去 `enabledFactionIds()`，差集非空则对每个 factionId 打一条 WARN（含该帮派名单行数）。不改数据、不阻断启动、不影响既有缓存语义。

同一次校验顺带覆盖反向情况：开关已启用但名单为空——此时 `TornOcBatchIncomeService` 会在入口直接跳过，该帮派收益永远不动。

### 9.4 Schema 边界（v1.7）

本轮真实时间排序不新增DDL。既有 `reward_value`（`IF NOT EXISTS`）和 `LOCK_HOSTILE` 缺失链配置保持不变；固定标尺复用 `torn_setting_oc_slot`，不建替补表。生产已手工加列，迁移必须兼容两种执行顺序。

---

## 10. 实施顺序

| 步 | 内容 | 完成判据 |
|---|---|---|
| 1 | 新增 `model/.../recommend` 下的 record 与 enum | 编译通过，无调用方 |
| 2 | 新增 `recommend/metric` 六个文件 + `OcYieldEstimatorTest` | 纯领域测试通过；`Ship Happens` 走映射能算出 > 0 |
| 3 | 新增 `recommend/rank` 六个文件 + `OcRecommendRankerTest` | 排序、同队多岗位梯度、确定性决胜、`null` 替代概率、百分制换算五条用例通过 |
| 4 | 接入 `TornOcRecommendService` / `TornOcAssignService` / `TornOcRecommendManager` | T1–T6 全部满足；`TornOcRecommendServiceTest` / `TornOcAssignServiceTest` / `TornOcRecommendManagerTest` 通过 |
| 5 | 更新 `OcRecommendBadgeResolver` 着色门槛 + `OcRecommendBadgeResolverTest` 同步更新 | 低机会成本 OC 徽章 NEUTRAL，高机会成本 OC 徽章 SUCCESS |
| 6 | 系数兜底 + `expected_reward` 修数 | 缺行告警可观测；映射量级与业务基线 4.9 一致 |

每一步都可独立编译与回滚；第 2、3 步不触碰生产入口；第 5 步仅改渲染层不影响排序。

---

## 11. 测试方案（收敛）

### 11.1 聚焦测试（v1.7）

| 测试类 | 覆盖 |
|---|---|
| `OcYieldEstimatorTest` | ① 实测策略取 `income` 聚合值；② 映射策略在 `expected_reward` 缺失时退回等级表；③ 链归约：奖励只取叶子、人天累加全部步骤；④ 纯道具奖励不为 0；⑤ 配置缺岗位人数时按实际岗位数折算人天；⑥ 实测与映射按样本量加权（v1.3） |
| `OcRecommendRankerTest` | 全部控制变量场景：同rank/core时间、核心8h容差、跨rank、7核心=8大众、跨OC与同ocId ΔV、ΔV相同并列、末位/非末位空位、新队2~3h、分钟级与已停转、同名不同ocId；负ΔV/缺数据/baseline/展示分回归；当前岗最佳不推荐、存在更优换岗时保留备选 |
| `OcFlowValuatorTest` | 分结局加权、FAIL→GOOD_END、前置链值、缺奖励不可用、参与者归一化、固定标尺与85上限 |
| `OcFlowMarginServiceTest`（显式开关） | 真实DO/Graph/Mapper读取，通用岗位表下3359579的33个候选及BTB/CP/StD/Hostile数值 |
| `OcOriginalUserReplayTest`（显式开关） | 原三名用户全类型OC、全空场景；记录v1.7新首选及其ΔV依据，不把旧R6顺序当验收目标 |
| `OcKingdeeReplayTest`（显式开关） | 加入前真实阵容、真实估算器和DAG；验证Ship `Hustler#1`因更早停转且ΔV为正而排前 |

聚焦测试不使用 Spring；真实数据库验证只在显式开关下运行，避免能力上涨导致普通CI误失败。

### 11.2 修改：3 个既有测试类

按「同一被测类只保留一个测试类」的既有约定，不新建 service 层测试：

| 测试类 | 追加的回归 |
|---|---|
| `TornOcRecommendServiceTest` | 大锅饭分层与下探、严格准入、新队、停转及baseline回归；同队换岗仅复制并腾空baseline槽位、共享DO不变、理由不写等待时间 |
| `TornOcAssignServiceTest` | 有大锅饭候选时排除名单外OC、能力不足时下探；共享DO不被改写；推进24h进入下一人排序；无合格岗位返回null |
| `TornOcRecommendManagerTest` | 既有跨队理由逐字不变；同队新增“队内换岗”且不包含停转/新队，配套徽章词表测试 |

### 11.3 明确不做的测试

- 不为新增 record 的 getter、`OcYieldSourceEnum` 的取值、`OcRecommendTunings` 的常量单独建测试；
- 不为每个缺陷（D1–D16）各建一条用例；缺陷通过上表三个服务的回归覆盖；
- 不做并发测试（推荐是只读路径，写路径未改动）；
- 链配置与DDL用真实只读SELECT/YAML解析验证幂等性；不把字符串存在断言当作数据库行为验证。

### 11.4 真实只读回放

用 2026-10 的快照做一次新旧对比，作为上线前的口径证据（只读，不写库）：

```text
对 6 个已开大锅饭的帮派 × 各自的 3 个活跃成员：
  新旧两套排序各取 Top-3
  记录：推荐集合差异数、命中的 OC 是否在名单内、机会成本 Top-1 的替代概率
```

判据：同一快照重复推荐必须可复现，停转队不能被挤出 Top-3；严格成功率准入导致的空结果单独统计；真实分配逐人重算且同一空位不重复、推进时间进入下一人排序。v1.7 另运行 `OcOriginalUserReplayTest` 核对原全空场景的变化，并保留Kingdee时间场景单测。

---

## 12. Review 门禁

### P0（阻断）

1. 存在可填大锅饭候选时，推荐或分配仍输出非大锅饭候选；或无大锅饭候选时无法向下探索；
2. 仍存在 `getReadyTime().minusDays(...)` 直接调用，或把 `readyTime == null` 当成异常分支而不是「新队」状态处理；
3. `torn_faction_oc_income.final_income` 被当作个人份额使用；
4. 系数缺行仍返回 `BigDecimal.ZERO`；
5. 出现按 `isReassign` 分叉的第二套公式；
6. 出现「评分不为正就不推荐」的过滤，或出现负分展示（v1.2 新增，基线 C-M1 / R28）；
7. 用户可见文本（理由、徽章、指令回复）里出现金额或「M/人天」等单位（v1.3 新增，基线 C-M9 / R33）；
8. 期望人天在 `required_members` 缺失时按 1 人计算，或使用 4.5 天/岗位之外的常量而未注明实测来源（v1.3 新增，基线 C-M6 / C-M7）。

### P1（默认阻断）

1. 替代概率被持久化（写入任何表或缓存）；
2. 剔除 `EQUAL` 帮派时跳过度量层（两种模式必须走同一条度量与排序）；
3. 分配流程仍然就地修改共享 `TornFactionOcDO`；
4. 理由文案发生变化而未同步 `OcRecommendBadgeResolver` 的测试。

### P2（不阻断，记录）

1. `OcRecommendTunings` 的常量取值缺少注释来源；
2. 新包内出现超过 10 个文件而未拆分子包；
3. 空位数为 0 的 OC 仍进入候选生成（性能项）。

---

## 13. 完成与停止条件

**完成**需同时满足：

1. 严格准入、名单外候选、纯道具非零、链式人天与同OC多空位行为不回归；
2. §11.1、§11.2 的聚焦测试通过，且全量测试无新增失败；
3. `OcFlowBacktestTest`、`OcFlowMarginServiceTest` 与 §11.4 的真实只读回放通过并归档；
4. `reward_value` 与 `LOCK_HOSTILE` 迁移在“已存在/缺失”两种状态下均幂等；
5. 缺图、缺奖励、缺链值均为null且不误当ΔV=0；候选仍按时间/层级/空位推荐，baseline与最终排序使用同一业务键。

**停止条件**（遇到即停并上报，不自行绕过）：

1. 回放把停转队挤出 Top-3，或出现无法解释的错配；
2. 映射值与业务基线 4.9 的实测值差异超过 20%；
3. 需要新增替补表、改分钱系数、巡检或OC新队规划器才能完成本次评分；
4. 为通过验收而合并短码坑位、按单OC单独调标尺、全池直接按ΔV排序或删除负ΔV候选。
