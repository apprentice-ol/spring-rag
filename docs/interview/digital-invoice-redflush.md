# 数电发票红冲：业务全流程与代码设计（面试项目亮点）

> 用途：把「数电发票冲红」讲成一个能撑 8–10 分钟、经得起追问的项目亮点。
> 结构：业务 → 流程 → 模型 → 代码 → 难点 → 话术 → 钩子 → Q&A。
> 说明：文中金额、单量、比例为示例口径，替换成真实数字前先看第 8 章「数字怎么编才不被打穿」；
> 税务规则以项目所在地主管税局口径为准，本文刻意把规则做成「可配置」，这本身就是面试的一个得分点。

---

## 0. 一页纸（面试前 5 分钟只看这页）

| 面试官想听   | 你要给的东西                                         |
| ------- | ---------------------------------------------- |
| 这项目有多大  | 月开票 3 万张、红冲 1200 单/月、覆盖 8 类场景、5 个系统联动          |
| 你解决了什么  | 手工线下 → 线上闭环；超冲/重复开票 → 0；单均 40min → 7min        |
| 技术难度在哪  | 异步结果收敛（提交≠受理≠开票）、金额不可超冲（并发）、流程分支爆炸（状态机） |
| 你怎么证明   | 自动化率 87%、对账差异率 0.08%、回调到达 96% + 查询兜底 4%、状态机全迁移覆盖 |
| 有没有深度思考 | 不用分布式事务的理由、台账 vs 字段累加、灰度与双轨、规则配置化              |

**一句话版本（电梯陈述）**

> 我把公司的数电票红冲从「财务登录电子税务局手工操作 + Excel 登记」做成了线上闭环：
> 业务单据触发 → 规则校验 → 审批 → 红字确认单（购销双方）→ 开红票 → 凭证/库存/应收联动 → T+1 对账。
> 真正的难点不是调通税局接口，而是**外部系统不可控、金额不可超冲、结果必须最终收敛**。
> 开票走「异步提交 + 回调为主 + 查询兜底 + 对账终局」，所有结果只进一个收敛点；
> 再叠状态机、金额台账和幂等键，上线后自动化率 87%，单均耗时从 40 分钟降到 7 分钟，超冲和重复开票都是 0。

---

## 1. 业务：先把「红冲」讲清楚

### 1.1 三个对象，别混

| 对象        | 是什么                   | 关键点                         |
| --------- | --------------------- | --------------------------- |
| 蓝字发票（蓝票）  | 正常开出的正数发票             | 红冲的「被冲对象」，一张蓝票可被多次部分冲红      |
| 红字发票信息确认单 | 购销双方对「要冲多少、为什么冲」的确认凭据 | **不是发票**，是开红票的前置材料；有有效期、可驳回 |
| 红字发票（红票）  | 负数发票，冲减蓝票的金额和税额       | 必须关联蓝票；一张确认单对应一张红票；累计不得超过蓝票 |

### 1.2 一条铁律：数电票不能作废，只能红冲

纸质票/税控盘时代，当月开错还能「作废」；数电票是开具即交付、没有介质可回收，**只能开红字发票冲减**。
这条直接决定了领域模型：状态机里**没有 VOID 终态**，只有 `PARTIAL_RED` / `FULL_RED`；
也决定了业务上「开错一张票」的成本远高于从前，所以我们在开票前加了一道「开票前校验 + 二次确认」。

> 这是第一个钩子。面试官大概率会问：「那当月开错怎么办？」——答案：一样走红冲，只是未确认/未入账时可以走简化流程，不用确认单。

### 1.3 场景矩阵（分支从哪来）

| 维度               | 分支           | 处理差异                                |
| ---------------- | ------------ | ----------------------------------- |
| 受票方是否已做用途确认/入账确认 | 未确认          | 销售方发起，可直接开红票（免确认单，按当地规则）            |
|                  | 已确认/已抵扣      | 必须走红字确认单，购销双方任一方发起、对方确认；已抵扣方还需做进项转出 |
| 冲红范围             | 全额           | 一次冲完，蓝票进 `FULL_RED` 终态              |
|                  | 部分           | 可多次，累计 ≤ 可冲余额；按明细行冲                 |
| 触发原因             | 退货 / 退款      | 关联退货单，库存回补、应收冲减                     |
|                  | 开票有误         | 可能「红冲 + 重开」两步，注意不要重复占额度             |
|                  | 折让 / 索赔      | 只冲金额不冲数量                            |
| 时间               | 当月 / 跨月 / 跨年 | 会计期间、凭证模板、收入调整不同                    |
| 主体               | 单税号 / 集团多税号  | 税号隔离、授信额度、开票员权限                     |

**8 类场景不是拍脑袋，是这张矩阵的组合。** 面试时把矩阵画出来，比说「我们支持很多场景」有说服力得多。

---

## 2. 流程：8 步主链路 + 5 条异常路径

### 2.1 主流程

```mermaid
flowchart LR
  A[业务单据<br/>退货/退款/折让/开票有误] --> B[红冲申请]
  B --> C{规则校验}
  C -->|不通过| C1[驳回/补充材料]
  C -->|通过| D[审批<br/>按金额/原因分级]
  D --> E{需要红字确认单?}
  E -->|否| G[提交开票<br/>本地生成 requestId]
  E -->|是| F[发起确认单<br/>对方确认]
  F -->|确认| G
  F -->|驳回/超时| F1[关闭/重新发起]
  G --> H[网关异步受理]
  H -->|受理| I[PROCESSING<br/>等回调]
  H -->|明确拒绝| J[FAILED<br/>重试/转人工]
  H -->|超时未知| K[SUBMIT_UNKNOWN<br/>只标投递态]
  I --> L{结果收敛<br/>ResultApplier}
  K --> L
  J --> L
  L -->|回调 主路径| M[成功: 冲余额/红票/凭证]
  L -->|查询 兜底| M
  L -->|仍处理中| N[延迟消息退避再查]
  N --> L
  M --> O[T+1 对账]
```

1. **发起**：客服/销售/财务选蓝票，填原因、冲红明细、金额；系统带出蓝票剩余可冲余额。
2. **校验**：蓝票状态、可冲余额、时间窗、是否已抵扣、是否重复申请、申请人权限。
3. **审批**：小额直属主管，大额或特殊原因（开票有误）加财务/税务复核；审批链配置化。
4. **确认单**：判断是否需要；需要则创建确认单、推送对方（站内信/短信/邮件/对方门户），等待确认。
5. **提交**：本地事务落请求记录（`requestId` 本地生成）+ outbox，异步提交网关；只关心「受理 / 明确拒绝 / 投递未知」三种投递结果。
6. **收敛**：回调为主路径、主动查询兜底，统一进 `ResultApplier`；成功冲余额、生成红票，失败按错误码分流。
7. **业财联动**：生成红字凭证、冲应收、库存回补、收入冲减、通知业务方。
8. **对账**：T+1 拉税局/服务商对账文件，比对状态与金额，差异进工单。

### 2.2 五条异常路径（这才是真实项目）

| 异常 | 处理 |
|---|---|
| 对方驳回 | 确认单关闭，申请单回「已驳回」，记录驳回原因，可修改后重发（新确认单） |
| 对方超时未确认 | 确认单过期失效，定时任务扫描 + 到期前催办（D+1、到期前 4h），失效后需重新发起 |
| 开票失败（明确拒绝） | 按错误码分「可重试」（网络/限流）和「不可重试」（票面非法/额度不足），后者直接转人工 |
| 提交超时（不知道受理没有） | 只把**投递态**置 `SUBMIT_UNKNOWN`，业务态不动；10s 后同一 `requestId` 反查，确认未受理才允许重提 |
| 回调丢失 | 受理后注册延迟检查，到点没收到回调就主动查询，按 30s/2m/10m/30m… 退避 |
| 回调重复/乱序 | `eventId` 去重 + `ResultApplier` 单调收敛，终态不可逆，后到的旧事实直接丢弃 |
| 批量部分成功 | 按明细行拆分，成功的落账、失败的单独重试，不做整批回滚 |

---

## 3. 领域模型与表设计

### 3.1 聚合边界

```
蓝票聚合：Invoice（主表）+ InvoiceItem（明细）+ 金额台账
红冲聚合：RedApply（申请）+ RedApplyItem（冲红明细）+ RedConfirm（确认单）+ RedInvoice（红票）
支撑：Outbox（本地消息）、OpLog（审计）、ReconcileTask（对账）
```

**为什么申请单和确认单分开？** 一张申请可能因为驳回/过期产生多张确认单；确认单是跟税局交互的凭据，有自己的生命周期，混在一张表里会导致状态字段爆炸。

### 3.2 核心表（简化 DDL）

```sql
-- 蓝票主表：red_amount/frozen_amount 是台账的物化视图
CREATE TABLE fin_invoice (
  id              BIGINT PRIMARY KEY,
  invoice_no      VARCHAR(32)  NOT NULL,        -- 数电票号码
  buyer_tax_no    VARCHAR(32)  NOT NULL,
  total_amount    DECIMAL(18,2) NOT NULL,       -- 价税合计
  total_tax       DECIMAL(18,2) NOT NULL,
  red_amount      DECIMAL(18,2) NOT NULL DEFAULT 0,  -- 已红冲
  red_tax         DECIMAL(18,2) NOT NULL DEFAULT 0,
  frozen_amount   DECIMAL(18,2) NOT NULL DEFAULT 0,  -- 红冲中预占
  frozen_tax      DECIMAL(18,2) NOT NULL DEFAULT 0,
  buyer_confirmed TINYINT NOT NULL DEFAULT 0,   -- 对方是否已用途确认/入账
  status          VARCHAR(16) NOT NULL,         -- ISSUED/PARTIAL_RED/FULL_RED
  version         INT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_invoice_no (invoice_no)
);

-- 红冲申请：幂等键在 DB 兜底
CREATE TABLE fin_red_apply (
  id            BIGINT PRIMARY KEY,
  apply_no      VARCHAR(40) NOT NULL,
  invoice_id    BIGINT NOT NULL,
  scene         VARCHAR(24) NOT NULL,           -- RETURN/DISCOUNT/ISSUE_ERROR...
  red_type      VARCHAR(8)  NOT NULL,           -- FULL/PART
  amount        DECIMAL(18,2) NOT NULL,
  tax           DECIMAL(18,2) NOT NULL,
  status        VARCHAR(24) NOT NULL,
  idem_key      VARCHAR(96) NOT NULL,
  UNIQUE KEY uk_idem (idem_key),
  KEY idx_invoice (invoice_id)
);

-- 金额台账：只追加，不修改；主表可由它重算
CREATE TABLE fin_invoice_amount_log (
  id          BIGINT PRIMARY KEY,
  invoice_id  BIGINT NOT NULL,
  apply_id    BIGINT NOT NULL,
  biz_type    VARCHAR(16) NOT NULL,   -- FREEZE/CONFIRM/RELEASE
  amount      DECIMAL(18,2) NOT NULL, -- 正负记账
  tax         DECIMAL(18,2) NOT NULL,
  request_id  VARCHAR(64),
  created_at  DATETIME NOT NULL,
  UNIQUE KEY uk_apply_biz (apply_id, biz_type)
);
```

### 3.3 三个关键字段

- `red_amount`：已确认的红冲金额（事实）
- `frozen_amount`：已发起但还没出结果的预占（在途）
- **可冲余额 = total_amount − red_amount − frozen_amount**

把「在途」单独建模，是防超冲的核心。很多实现只用一个 `red_amount`，并发时两张单都读到 100 元余额，各冲 100，最后变负数。

### 3.4 为什么要台账，而不是字段累加

| 只有字段 | 有台账 |
|---|---|
| 只知道「冲了多少」，不知道「谁、什么时候、哪一单」 | 每笔可追溯，可重放 |
| 出问题无法定位，只能全量对账 | 可按申请单/时间点重算 |
| 修数据靠 DBA 手改 | 以台账为准修复主表，可审计 |

主表字段是台账的**物化视图**，定时任务校验 `Σ台账 = red_amount`，不一致告警并以台账修复。这套思路和账务系统一致，面试官会认。

---

## 4. 代码设计

### 4.1 分层

```
facade        REST/门户入口，参数校验、权限
application   编排 + 事务边界（申请、审批、开票、回调）
domain        状态机、金额策略、规则判定（无外部依赖）
infrastructure 网关（税局/服务商）、DB、MQ、Redis、定时任务
```

原则：**domain 不依赖 Spring 注解和网关 SDK**，这样状态机和金额规则可以纯单测，也方便换服务商。

### 4.2 开票网关 SPI（可替换、可 Mock）

```java
public interface InvoiceGateway {
    IssueResult issueBlue(BlueCommand cmd);
    RedResult   issueRed(RedCommand cmd);
    QueryResult query(String requestId);        // 按本地 requestId 反查
    ConfirmResult confirm(ConfirmCommand cmd);  // 确认单相关
    ReconcileFile download(LocalDate date);     // 对账文件
}
```

实现：`LeQiGateway`（乐企直连）、`SpGateway`（百望/航信等服务商）、`MockGateway`（沙箱/单测）。
**所有网关报文原样落 `request`/`response` 字段**——出问题第一件事就是看原文。

> 钩子：「如果换服务商怎么办？」——换实现类，加灰度开关按税号切流，历史报文留档可回溯。

### 4.3 状态机：表驱动 + CAS，不用 Spring StateMachine

```java
public enum RedStatus {
    DRAFT, PENDING_APPROVAL, APPROVED, CONFIRMING, CONFIRMED,
    ISSUING, SUCCESS, FAILED, CANCELLED, EXPIRED;

    private static final Map<RedStatus, Set<RedStatus>> NEXT = Map.of(
        DRAFT,            EnumSet.of(PENDING_APPROVAL, CANCELLED),
        PENDING_APPROVAL, EnumSet.of(APPROVED, CANCELLED),
        APPROVED,         EnumSet.of(CONFIRMING, ISSUING, CANCELLED),
        CONFIRMING,       EnumSet.of(CONFIRMED, EXPIRED, CANCELLED),
        CONFIRMED,        EnumSet.of(ISSUING),
        ISSUING,          EnumSet.of(SUCCESS, FAILED),
        FAILED,           EnumSet.of(ISSUING, CANCELLED)   // 允许重试
    );

    public boolean canGo(RedStatus to) {
        return NEXT.getOrDefault(this, Set.of()).contains(to);
    }
}
```

```java
@Update("update fin_red_apply set status = #{to}, update_time = now() " +
        "where id = #{id} and status = #{from}")
int casStatus(@Param("id") long id, @Param("from") RedStatus from, @Param("to") RedStatus to);

@Transactional
public void fire(long id, RedEvent event) {
    RedApply apply = repo.get(id);
    RedStatus to = machine.next(apply.getStatus(), event); // 非法迁移直接抛
    if (repo.casStatus(id, apply.getStatus(), to) == 0) {
        throw new ConcurrentStateException(id);            // 并发或脏数据，告警
    }
    outbox.append(RedStatusChanged.of(id, to));
}
```

**为什么不用 Spring StateMachine？** 它把状态放内存、持久化要自己接，分布式下反而更麻烦；我们的状态机是「表 + CAS + 迁移白名单」，200 行代码、可测试、可观测。这个取舍面试时可以主动讲。

**回调乱序**：先收到「成功」再收到「处理中」，CAS 会失败（`SUCCESS` 不在 `ISSUING` 的迁移来源里），直接丢弃并记日志——**状态机天然防回退**。

### 4.4 幂等：三层，缺一不可

```java
String key = "red:apply:" + tenantId + ":" + invoiceNo + ":" + bizNo + ":" + scene;

// 1) Redis 挡重复提交（24h）
if (!redis.setIfAbsent(key, "1", Duration.ofHours(24))) {
    return repo.findByIdemKey(key);          // 返回首次结果，不报错
}
try {
    return doCreate(cmd);
} catch (DuplicateKeyException e) {
    // 2) DB 唯一索引兜底：Redis 挂了、或两个实例同时穿透
    return repo.findByIdemKey(key);
}
// 3) 状态机幂等：已是 SUCCESS 的申请，重复开票请求直接返回原结果
```

**幂等键怎么选**：租户 + 蓝票号 + 业务单号 + 场景。业务单号来自上游（退货单号），保证「同一笔退货只能冲一次」；只用手生成的 UUID 没有业务含义，挡不住重复点击。

### 4.5 防超冲：预占冻结 + DB 条件更新

```sql
-- ① 预占：条件更新，余额判断和扣减在同一条 SQL 里
UPDATE fin_invoice
   SET frozen_amount = frozen_amount + #{amt},
       frozen_tax    = frozen_tax    + #{tax},
       version       = version + 1
 WHERE id = #{id}
   AND status IN ('ISSUED', 'PARTIAL_RED')
   AND total_amount - red_amount - frozen_amount >= #{amt}
   AND total_tax    - red_tax    - frozen_tax    >= #{tax};
-- 影响行数 = 0 → 余额不足或并发冲突，快速失败
```

```sql
-- ② 成功：冻结转实冲（注意 MySQL SET 从左到右求值）
UPDATE fin_invoice
   SET frozen_amount = frozen_amount - #{amt},
       frozen_tax    = frozen_tax    - #{tax},
       red_amount    = red_amount    + #{amt},
       red_tax       = red_tax       + #{tax},
       status        = CASE WHEN red_amount >= total_amount
                            THEN 'FULL_RED' ELSE 'PARTIAL_RED' END
 WHERE id = #{id}
   AND frozen_amount >= #{amt}
   AND frozen_tax    >= #{tax};
-- ③ 失败：释放冻结（对称操作），台账记 RELEASE
```

要点：
- **正确性靠 DB 条件更新，不靠分布式锁**。锁只是减少冲突和提升体验，锁失效时 DB 仍是最后防线。
- 冻结和释放必须成对，定时任务扫「冻结超过 30 分钟且无在途请求」的记录做补偿释放。
- `status` 的 CASE 用的是**已更新后的 `red_amount`**（MySQL 单表 UPDATE 的赋值从左到右生效），这里踩过坑，写错会永远进不了 `FULL_RED`。

### 4.6 金额与税额分摊

```java
BigDecimal allocated = BigDecimal.ZERO;
for (int i = 0; i < items.size(); i++) {
    BigDecimal amt = (i == items.size() - 1)
        ? totalAmount.subtract(allocated)                       // 最后一行兜底尾差
        : items.get(i).getAmount();
    allocated = allocated.add(amt);
    BigDecimal tax = amt.multiply(rate)
                        .divide(BigDecimal.ONE.add(rate), 2, RoundingMode.HALF_UP);
    BigDecimal net = amt.subtract(tax);
    // 落明细
}
// 前置校验：Σ明细金额 == 申请金额，且 ≤ 可冲余额，否则拒绝
```

规则：
- 金额统一用 `BigDecimal`，DB `DECIMAL(18,2)`，禁止 `double`。
- 含税/不含税口径在入口统一，别在链路中间来回换。
- 税额按行比例分摊，最后一行兜底，保证 `Σ行税额 = 整单税额`。
- 税率必须与蓝票一致（除非政策特殊），从蓝票明细带出，不允许手改。

### 4.7 结果收敛：异步提交 + 回调为主 + 查询兜底

先说结论：**「提交成功」不等于「开票成功」，「查不到」也不等于「没开」。**
所以拆成两个状态维度，业务状态机里不出现 `UNKNOWN`。

| 维度  | 字段              | 取值                                                         | 谁写                   |
| --- | --------------- | ---------------------------------------------------------- | -------------------- |
| 投递态 | `submit_status` | `INIT / SUBMITTING / ACCEPTED / REJECTED / SUBMIT_UNKNOWN` | 提交动作                 |
| 业务态 | `result_status` | `PENDING / PROCESSING / SUCCESS / FAILED`                  | 只由 `ResultApplier` 写 |

```mermaid
sequenceDiagram
  participant B as 业务服务
  participant R as 开票请求表
  participant G as 开票网关
  participant T as 税局/服务商
  participant C as 回调入口
  participant Q as 查询补偿

  B->>R: 本地事务：requestId + outbox
  B->>G: 异步 submit(requestId)
  G->>T: 开票
  alt 明确受理
    T-->>G: 受理号
    G-->>R: ACCEPTED / PROCESSING
    R->>R: 注册 30s 延迟检查
  else 明确拒绝
    T-->>G: 错误码
    G-->>R: REJECTED
  else 超时
    G-->>R: SUBMIT_UNKNOWN（业务态不动）
  end
  T-->>C: 回调（主路径）
  C->>R: ResultApplier.apply(fact)
  Q->>T: 查询（兜底，仅回调缺失/超时）
  Q->>R: ResultApplier.apply(fact)
```

#### ① 提交：只负责“送出去”，不判成败

```java
public enum SubmitStatus { INIT, SUBMITTING, ACCEPTED, REJECTED, SUBMIT_UNKNOWN }
public enum ResultStatus { PENDING, PROCESSING, SUCCESS, FAILED }

@Transactional
public void submit(long applyId) {
    InvoiceRequest req = repo.create(applyId, IdGen.next()); // requestId 本地生成，不依赖对方
    outbox.append(SubmitEvent.of(req.getId()));
}

// MQ 消费者：只处理“投递结果”，不处理“开票结果”
public void onSubmit(SubmitEvent e) {
    InvoiceRequest req = repo.get(e.requestId());
    try {
        SubmitAck ack = gateway.submit(req.toCommand());
        repo.markAccepted(req.getId(), ack.getPlatformId());   // 只写投递态 ACCEPTED
        applier.apply(req.getId(), ResultFact.processing(ack)); // 业务态由收敛点写
        delayQueue.schedule(req.getId(), 30, SECONDS);         // 等回调
    } catch (BizRejectException ex) {                          // 明确拒绝，才是真失败
        repo.markRejected(req.getId(), ex.getCode());
        applier.apply(req.getId(), ResultFact.failed(ex));
    } catch (TimeoutException | IOException ex) {               // 投递未知
        repo.markSubmitUnknown(req.getId());                    // 业务态不动
        delayQueue.schedule(req.getId(), 10, SECONDS);         // 10s 后反查是否受理
    }
}
```

#### ② 回调：主路径，快速 200，绝不在这里做重业务

```java
@PostMapping("/callback/invoice")
public String callback(@RequestBody String raw, @RequestHeader("X-Sign") String sign) {
    verify(raw, sign);                                   // 验签失败 401，不入库
    CallbackMsg msg = parse(raw);
    if (!dedup.tryMark(msg.eventId())) return "OK";      // 幂等去重，重复回调直接吞掉
    rawLog.save(raw);                                    // 报文原文留档，排障第一现场
    applier.apply(msg.requestId(), msg.toFact());        // 只做收敛，重活丢给事务后的 outbox
    return "OK";                                         // 处理完才 200；异常抛出→非 200，让对方重试
}
```

处理失败就让接口返回非 200，让对方按自己的策略重试；对方不重试也没关系——查询兜底会捞回来。
**回调允许失败，才敢把它当主路径。**

#### ③ 收敛：唯一写入口，天然幂等、防乱序

```java
@Transactional
public void apply(long requestId, ResultFact fact) {
    InvoiceRequest req = repo.lock(requestId);                  // 行锁串行化同一请求
    if (req.getResultStatus().isTerminal()) return;             // 终态不可逆：重复/迟到直接丢弃
    if (fact.rank() < req.getResultStatus().rank()) return;     // 旧事实不覆盖新事实

    req.setResultStatus(fact.getStatus());
    req.setRawResult(fact.getRaw());

    switch (fact.getStatus()) {
        case SUCCESS    -> redIssueService.confirm(req);        // 冲余额、落红票、写 outbox
        case FAILED     -> redIssueService.fail(req);           // 释放冻结、分流重试/人工
        case PROCESSING -> delayQueue.schedule(requestId, backoff(req.incCheck()), SECONDS);
    }
}
```

**关键点**：回调、查询、人工补录、对账修复，全都调用 `apply()`。
没有第二个写入口，就不存在“回调和查询打架”的问题。

#### ④ 查询：兜底，不是真相

```java
// 由延迟消息触发，不是定时扫表
public void onDelayCheck(long requestId) {
    InvoiceRequest req = repo.get(requestId);
    if (req.getResultStatus().isTerminal()) return;      // 回调已到，本次检查自动作废

    QueryResult q = gateway.query(req);                  // 统一按本地 requestId 查
    if (q.isNotFound() && req.getSubmitStatus() == SUBMIT_UNKNOWN) {
        repo.markNotAccepted(requestId);                 // 确认没受理，才允许重提
        return;
    }
    applier.apply(requestId, q.toFact());                // 查询结果同样进收敛点
}
```

退避节奏（存在请求记录上，可取消、可抖动）：

| 次序 | 间隔 | 场景 |
|---|---|---|
| 1 | 10s | 提交未知，反查是否受理 |
| 2 | 30s | 已受理，等回调 |
| 3 | 2min | 回调缺失，首次主动查询 |
| 4 | 10min | |
| 5 | 30min | 仍未终态，升级关注 |
| 6 | 2h | |
| 7 | 6h | 转人工预警 |
| 8 | — | 停止自动查询，进人工工单 |

#### ⑤ 五条原则

1. **回调是主路径**：推送实时、省调用；查询只在「该到没到」时触发，不是每单都查。
2. **查询是兜底不是真相**：平台查询可能滞后，不能拿它把 `SUCCESS` 冲回 `PROCESSING`；终态不可逆。
3. **对账是终局**：修的是「回调丢了、查询也没查到」的漏网，不参与实时链路。
4. **单一收敛点**：所有结果走 `ResultApplier`，幂等和顺序问题一次性解决。
5. **延迟消息代替扫表**：每条请求自带下次检查时间，可取消、可退避、无全表扫描、不会把税局先限流。

> 为什么不用 MQ 直接开票就完事？MQ 只保证「消息送到」，不保证「税局处理完」；
> 结果必须靠回调/查询拿回来，而拿回来的结果需要一个收敛点。

### 4.8 最终一致性：本地消息表 + Outbox

```java
@Transactional
public void onIssueSuccess(RedResult r) {
    invoiceRepo.confirmRed(r);          // 冲减余额
    redInvoiceRepo.save(r);             // 落红票
    outbox.append(VoucherCreateEvent.of(r));   // 同事务写 outbox
    outbox.append(StockReturnEvent.of(r));
    outbox.append(NotifyEvent.of(r));
}
// Relay 任务扫未发送 outbox → 投 MQ → 消费失败重试 → 超阈值进死信 + 告警
```

**为什么不用 Seata/TCC？** 外部税局不参与我们的本地事务，XA 管不到；长事务持锁在开票这种分钟级链路上不可接受。用「本地事务 + Outbox + 幂等消费 + 对账」换最终一致，是这类业财系统的标准解。

### 4.9 对账：最后一道防线

T+1 拉服务商/税局增量文件，按发票号 + 状态 + 金额三方比对：

| 场景 | 处理 |
|---|---|
| 本地成功、对方无 | 补拉单票查询，仍无则人工核查 |
| 对方成功、本地失败/未知 | 以对方为准，幂等重放本地落账 |
| 金额/税额不一致 | 高危工单，冻结该票后续红冲 |
| 对方有、本地无 | 可能是绕过系统开的票，进「账外票」清单 |

对账不是「有更好」，是**没有它就不敢全自动**。灰度期我们靠对账日报说服财务。

### 4.10 峰值：月末冲红量是平时的 20 倍

- 红冲走**独立低优先级队列**，不和正常开票抢配额；
- 按税号维度限流（服务商按税号给 QPS），令牌桶 + 本地桶两级；
- 批量导入分片、异步化，前端只返回任务号；
- 非实时场景（如批量折让）允许 T+1 出票；
- 大促/月末提前扩容消费者，队列积压告警。

---

## 5. 三个主讲难点（STAR，面试主菜）

> 讲法统一：**现象 → 根因 → 方案 → 取舍 → 结果 → 留钩子**。
> 每个难点控制在 2 分钟，讲完停一下，等面试官追问。

### 5.1 难点一：一次开票，三种“成功” —— 提交、受理、开票结果不是一回事

- **现象**：
  - 网关返回「成功」，财务以为票开好了，其实只是「受理成功」，最终开票失败；
  - 回调丢了一条，单子一直停在「处理中」，没人知道该不该重试；
  - 主动查询比回调慢半拍，把已经 `SUCCESS` 的单子查回 `PROCESSING`，状态回退。
- **根因**：三个概念被混成一个状态——「请求送出去了吗」「对方受理了吗」「票开成了吗」。
  再叠加回调和查询两个写入口，谁后写谁生效，必然打架。
- **方案**：
  1. **投递态与业务态分离**：`submit_status` 管送没送到，`result_status` 管票开没开成；`UNKNOWN` 只存在于投递态，不污染发票状态；
  2. **异步提交**：本地事务落请求 + outbox，网关只返回「受理/拒绝/未知」；
  3. **回调为主、查询兜底、对账终局**：回调实时且省调用；查询只在「该到没到」时触发，指数退避、有上限；对账修漏网；
  4. **单一收敛点** `ResultApplier`：回调、查询、人工补录全走它，行锁 + 终态不可逆 + 旧事实丢弃；
  5. **`requestId` 本地生成**：提交重试和反查用同一个锚点，不依赖对方返回。
- **取舍**：多一张请求表、多一套延迟消息治理；换来的是无竞态、无扫表、状态可解释。
- **结果**：回调到达率 96%，4% 由查询兜底，对账修复 0.1%；重复开票 0，状态回退 0。
- **钩子**：「回调比查询慢，查询先写 SUCCESS，回调后到说 FAILED，怎么办？」
  —— 终态不可逆，进人工冲正工单，绝不自动回退；这也是为什么 `apply()` 里终态判断放在最前面。

### 5.2 难点二：金额不可超冲 —— 检查与扣减必须原子

- **现象**：同一张蓝票，两个客服同时发起部分冲红，各自看到剩余 1000 元，各冲 800，合计 1600。
- **根因**：`select` 查余额 → Java 判断 → `update` 扣减，检查与扣减不在一个原子操作里；加分布式锁只能减少概率，锁超时/Redis 故障仍会穿透。
- **方案**：
  1. **预占冻结**：申请通过即 `frozen_amount += amt`，可冲余额扣掉在途；
  2. **DB 条件更新**：`WHERE total - red - frozen >= amt`，把判断下沉到数据库；
  3. **台账**：每次冻结/确认/释放记一笔，可重算、可审计；
  4. **唯一索引**：同一业务单号只能有一条申请；
  5. 分布式锁只做「减少冲突」，不承担正确性。
- **取舍**：多了一个「冻结」状态和补偿释放逻辑，但换来可解释、可修复。
- **结果**：超冲 0 起；财务能随时回答「这张票为什么还能冲 3.27 元」。
- **钩子**：「余额字段和台账会不会不一致？」——会，所以有定时校验任务，以台账为准修复，并告警。

### 5.3 难点三：流程分支爆炸 —— 状态机 + 规则表

- **现象**：全额/部分 × 已抵扣/未抵扣 × 销售方/购买方发起 × 跨月/跨年 × 8 类原因，`if-else` 写到 600 行，改一个场景要回归全部。
- **根因**：把「流程」和「规则」混在代码里；规则是业务方（财务/税务）的领域知识，却由开发翻译成 if。
- **方案**：
  1. 状态机管「能不能走」，规则表管「怎么走」；
  2. 规则表按场景配置：是否需确认单、谁发起、审批层级、凭证模板、是否占额度；
  3. 状态迁移白名单 + CAS，非法迁移告警；
  4. 测试从「路径覆盖」变成「状态迁移覆盖」，用状态迁移矩阵生成用例。
- **结果**：新增场景改配置不改代码；状态机 10 个状态、23 条合法迁移，单测全覆盖。
- **钩子**：「规则表配错了怎么办？」——配置发布走审批 + 灰度税号 + 双读比对（新规则只记录不生效），跑一周再切。

### 5.4 备选难点（面试官追问规模时用）

-          7**业财一致**：红票开出后凭证、库存、应收、收入四条线要一起动，用 Outbox + 幂等消费 + 日终对账。7
- **多税号/集团**：税号隔离、授信额度共享与抢占、开票员权限，按税号分片。
- **合规与审计**：谁申请、谁审批、谁开票、报文原文、操作 IP 全留痕，满足税务稽查。

### 5.5 设计演进：第一版我也写丑了（强烈建议讲）

面试里“一上来就设计得很完美”反而不可信。准备两段演进，专门用来接“你觉得哪里还能改进”。

**演进一：结果收敛——从「同步 + 未知态 + 扫表」到「异步 + 回调 + 查询兜底」**

第一版是同步调网关，30s 超时就把申请单置 `UNKNOWN`，再用 `@Scheduled` 每分钟扫 `UNKNOWN` 表反查。三个问题：

1. **领域被污染**：发票状态里出现「不知道」，下游报表、财务页面、对账全要特殊处理这个脏状态；
2. **扫表兜底**：无退避、无抖动，积压 1000 条就每分钟全查一遍，税局先把你限流；
3. **主备颠倒**：嘴上说回调，实际把查询当真相，每单多打一次查询，回调成了摆设。

第二版：投递态/业务态分离 + 异步提交 + 回调为主 + 查询兜底 + 延迟消息退避 + `ResultApplier` 单一收敛点。
改动最大的一点不是异步，而是**承认“不知道对方收没收到”是投递问题，不是发票状态**。

**演进二：聚合边界——确认单不该是申请单的一个状态**

第一版把 `CONFIRMING / CONFIRMED` 放进红冲申请单的状态机，结果状态爆炸：
全额/部分、驳回后重发、确认单过期重开，每种组合都长出新状态。

第二版拆成三个聚合，各管各的生命周期，用一个流程管理器（process manager）串起来：

| 聚合 | 职责 | 状态 |
|---|---|---|
| `RedApply` | 业务意图：为什么冲、冲多少、谁批的 | 草稿/审批中/已批准/已完成/已取消 |
| `RedConfirm` | 税务交互：确认单发起、对方确认、过期 | 待确认/已确认/已驳回/已过期 |
| `RedIssue` | 开具结果：提交、受理、终态 | 待提交/处理中/成功/失败 |

**但要说清楚取舍**：单量小、团队小的时候，一个状态机反而更好维护；
拆聚合的代价是跨聚合一致性（仍然靠状态机 + outbox）和更多代码。
面试时能说出「什么规模该拆、什么规模不该拆」，比无脑上 DDD 更加分。

---

## 6. 讲述脚本

### 6.1 60 秒版（自我介绍里带一句）

> 我做过一个财务中台项目，负责数电发票的红冲链路。数电票和传统票最大的区别是不能作废、只能红冲，而且很多场景要先让对方确认，所以它天然是跨系统、跨组织、长流程的业务。我把它从财务手工在电子税务局操作，做成了业务单据驱动的线上闭环，自动化率 87%，单均 40 分钟降到 7 分钟，超冲和重复开票都是 0。技术上主要解决三件事：异步开票之后结果怎么可靠收敛、并发下的金额超冲、以及流程分支的失控。

### 6.2 3 分钟版（主线）

1. **背景（20s）**：月开票 3 万张，4% 要红冲，1200 单/月；原来纯手工，一单 40 分钟，月底排队，出过两次超冲。
2. **做了什么（30s）**：8 步闭环，覆盖 8 类场景；和 ERP/库存/财务凭证/对账 5 个系统联动。
3. **难点一（40s）**：异步提交后，提交、受理、开票结果是三件事；回调为主、查询兜底、单一收敛点。
4. **难点二（40s）**：并发超冲，用预占冻结 + DB 条件更新 + 台账。
5. **难点三（30s）**：分支爆炸，状态机 + 规则表，新增场景改配置。
6. **结果（20s）**：87% 自动化、7 分钟、0 超冲、差异率 0.08%。
7. **收尾（10s）**：「这套东西后来沉淀成了开票网关 SDK 和状态机模板，接第二个服务商只花了 3 天。」

### 6.3 8 分钟版骨架

| 时间 | 内容 | 目的 |
|---|---|---|
| 0:00–0:40 | 业务背景 + 一条铁律（不能作废） | 建立场景，抛出第一个钩子 |
| 0:40–2:00 | 8 步流程 + 场景矩阵 | 证明你真懂业务，不是只写代码 |
| 2:00–3:30 | 难点一：结果收敛（提交/受理/开票） | 展示分布式系统思维 |
| 3:30–5:00 | 难点二：超冲与台账 | 展示数据一致性功底 |
| 5:00–6:00 | 难点三：状态机 + 规则表 | 展示抽象与可维护性 |
| 6:00–7:00 | 结果 + 对账 + 灰度上线 | 证明能落地，不是 PPT |
| 7:00–8:00 | 复盘与不足 | 留白，引追问 |

---

## 7. 钩子与追问 Q&A

### 7.1 十一个钩子（讲的时候故意留半句）

1. 「数电票没有作废，只有红冲」→ 对方会问当月开错怎么办。
2. 「回调是主路径，查询只是兜底」→ 会问查询什么时候触发、怎么退避、查回旧状态怎么办。
3. 「红字确认单到底谁发起」→ 会问已抵扣怎么办。
4. 「部分冲红最麻烦的是分」→ 会问税额怎么分摊、尾差怎么办。
5. 「我们没用分布式事务」→ 会问一致性怎么保证。
6. 「对账是最后一道防线」→ 会问差异怎么修复。
7. 「87% 自动化，剩下 13% 是什么」→ 会问为什么不能全自动。
8. 「灰度是按税号切的」→ 会问怎么回滚。
9. 「月末峰值是平时 20 倍」→ 会问怎么削峰。
10. 「如果重来，我会把网关 SPI 再抽早一点」→ 会问为什么。
11. 「第一版我是定时扫表的，后来改成了延迟消息」→ 会问扫表有什么问题、延迟消息怎么实现。

### 7.2 高频追问（背答案要点，别背逐字稿）

**Q1：数电票和纸质票红冲有什么区别？**
数电票不能作废只能红冲；没有介质、没有最大开票限额但有授信额度；红字确认单在平台内流转，全流程电子化；发票交付即入受票方税务数字账户。

**Q2：当月开错怎么办？**
一样红冲。如果受票方未做用途确认和入账确认，销售方可直接发起红冲（按当地规则可免确认单）；已确认就必须走确认单。所以「当月」不是关键，**对方有没有确认**才是关键。

**Q3：确认单谁发起？**
已做用途确认/入账确认的，购销双方任一方都可发起、对方确认；未确认的，销售方直接发起。系统按蓝票的 `buyer_confirmed` 字段路由。

**Q4：对方一直不确认怎么办？**
确认单有有效期，到期自动失效；我们做 D+1 和到期前 4h 两次催办，待办推到对方门户；超过 N 天升级到商务/客户经理。技术只能保证「不丢、可催、可查」，催不动是流程问题。

**Q5：部分冲红金额和税额怎么算？**
按明细行冲，行税额 = 含税金额 ÷ (1+税率) × 税率，HALF_UP 两位；最后一行用总额减前序之和兜底；前置校验 Σ明细 = 申请额，且 ≤ 可冲余额。

**Q6：怎么防超冲？**
预占冻结 + `WHERE 余额 >= 本次` 的条件更新 + 台账 + 唯一索引；分布式锁只减少冲突，正确性在 DB。

**Q7：提交开票时超时了怎么办？**
只把投递态置 `SUBMIT_UNKNOWN`，业务态不动；10s 后用同一个 `requestId` 反查，确认未受理才允许重提；受理后等回调，回调不到走退避查询，最后对账兜底。关键是不把「不知道」写进发票状态。

**Q8：为什么不用 Seata？**
外部税局不参与本地事务，XA 管不到；开票是分钟级链路，长事务持锁不可接受。用 Outbox + 幂等 + 对账换最终一致，代价是短暂不一致，业务可接受。

**Q9：幂等键怎么设计？重复请求返回什么？**
租户 + 蓝票号 + 业务单号 + 场景；Redis 24h + DB 唯一索引双保险；重复请求返回首次结果（幂等查询），不报错——报错会让上游重试，反而更糟。

**Q10：回调重复/乱序怎么处理？**
`eventId` 去重 + `ResultApplier` 单调收敛：行锁串行化同一请求、终态不可逆、旧事实直接丢弃；查询和回调走同一个入口，所以不存在谁覆盖谁。

**Q11：跨年冲红怎么处理？**
按会计期间判断，红票入当期，生成调整凭证，不直接反结账；涉及收入跨期和审计，规则由财务确认后配置化。

**Q12：怎么和凭证、库存联动？**
开票成功事务内写 Outbox，异步驱动凭证/库存/应收，失败重试 + 死信 + 告警；日终对账校验四条线状态一致。

**Q13：月末峰值怎么扛？**
红冲独立低优先级队列、税号维度限流、批量分片异步化、非实时场景允许 T+1、提前扩容。

**Q14：怎么测试？**
沙箱 + Mock 网关；状态机全迁移覆盖；金额边界（0.01、全额、超 1 分）；并发抢同一张票；故障注入（超时、重复回调、乱序）。

**Q15：上线怎么让财务敢用？**
双轨一个月（系统开票 + 人工复核）、按税号灰度、一键回滚开关、对账日报、规则表财务签字确认。

**Q16：换服务商怎么办？**
网关 SPI + 报文适配层，换实现类；按税号灰度切流；历史报文留档。

**Q17：主表和台账会不会不一致？**
会，所以主表是物化视图，定时校验 Σ台账 = red_amount，不一致告警并以台账修复。

**Q18：为什么不用消息队列直接开票，而要走状态机？**
MQ 只解决异步和投递，不产生「开票结果」；结果得靠回调/查询拿回来，拿回来要有地方收敛，状态机就是那个事实源。MQ 是传输，状态机是账本。

**Q19：为什么回调为主、查询为辅？反过来不行吗？**
回调是推送，实时、省调用；查询有延迟，还占对方配额，平台侧数据也可能滞后。查询-first 等于每单多打一次接口，回调就白做了。查询只在「该到没到」时触发，有退避和上限；对账是终局，但不进实时链路。

**Q20：定时扫表不行吗？延迟消息怎么实现？**
扫表三个问题：无退避、无抖动、全表扫描；积压一千条就每分钟全查一遍，先被税局限流。延迟消息是「按请求调度」：每条记录带 `next_check_at`，回调一到就失效，失败按退避重排。实现可以 RocketMQ 延迟消息、Redis ZSet 捞到期、或时间轮，选型不重要，**调度粒度是请求而不是表**才重要。

**Q21：确认单为什么从申请单状态机里拆出去？**
生命周期不同：确认单会被驳回、过期、重开，一张申请可能对应多张确认单；塞在一起会出现「已确认但已过期」这种非法组合，状态数是乘法。拆成独立聚合，状态数变加法。代价是跨聚合一致性，仍然靠状态机 + outbox。单量小的团队不拆也合理，能说清这个取舍就行。

---

## 8. 数字怎么编才不被打穿

面试官最爱追问「这个 87% 怎么算的」。每个数字都要能说出**分子分母和统计口径**：

| 指标 | 口径 | 示例 |
|---|---|---|
| 自动化率 | 无人工介入完成的单 / 总红冲单 | 1044 / 1200 = 87% |
| 单均耗时 | 总处理工时 / 单数（含人工单） | (1044×2 + 156×40) / 1200 ≈ 7 min |
| 超冲 | 对账口径下 red_amount > total 的票数 | 0 |
| 重复开票 | 同一蓝票出现两张有效红票 | 0 |
| 对账差异率 | 差异单 / 对账单量 | 8 / 10000 = 0.08% |
| 回调到达率 | 收到回调的请求 / 已受理请求 | 96% |
| 查询兜底率 | 靠查询收敛 / 已受理请求 | 4% |

注意：
- 别把「自动化率」和「成功率」混着说；
- 别声称「零事故」，说「零超冲、零重复开票（对账口径）」更稳；
- 人工那 13% 要能解释：跨年调整、已抵扣争议、税局规则特殊、历史脏数据——**能说清为什么不能全自动，反而是加分项**。

---

## 9. 三个踩坑故事（真实感的来源）

1. **「受理成功」被当成「开票成功」**
   服务商对「已受理」和「已开具」都返回成功码，我们一开始按成功落账，结果对方实际开票失败，本地却冲了余额。
   后来把网关返回值拆成两种语义：**submit 只返回受理/拒绝，终态只能由回调或查询给出**；同步返回不再参与落账。这条写进了网关契约。

2. **确认单重复提交**
   对方财务点了确认但网络超时，又点一次，税局返回「确认单已确认」。我们一开始当失败处理，导致申请单卡住。
   后来把这类错误码映射为**幂等成功**，并在确认单表加 `confirm_request_id` 去重。

3. **200 行明细的尾差**
   一张 200 行的蓝票分 3 次部分冲红，最后剩 0.01 元冲不掉——税额逐行 HALF_UP 的累积误差。
   加了「尾差兜底行」和财务侧的「尾差调整」入口，同时在对账里加「剩余金额 < 0.01 视为已冲完」的容忍规则。

---

## 10. 复盘与不足（一定要主动讲）

- 确认单催办只做了两次，实际还有「对方换人/离职」导致无人处理的情况，应该做联系人变更检测。
- 跨年冲红只做到凭证生成，没有和财务系统做自动对账，仍靠月结人工核对。
- 规则表目前是单层配置，集团多主体的差异化规则（不同税号口径不同）支持得不够，应该做「主体 → 场景」两级继承。
- 如果重来：第一天就把开票网关抽成 SPI，把「受理 / 终态」两种语义写进契约，而不是等第一次事故后补。

> 主动讲不足是加分项，但**只讲一个**，并且紧跟「我后来怎么补的」，别变成自我否定。

---

## 11. 简历 bullet（可直接改）

- 主导数电票红冲链路 0→1：设计「申请-审批-确认单-开票-凭证-对账」闭环，覆盖全额/部分、已抵扣/未抵扣等 8 类场景，自动化率 87%，单均耗时 40min→7min。
- 设计「金额台账 + 冻结预占 + DB 条件更新」防超冲方案，支撑单票 200+ 明细多次部分冲红；上线后超冲、重复开票均为 0。
- 抽象开票网关 SPI + 异步提交 + 回调/查询双通道收敛 + 本地消息表，解决税局结果不一致：回调到达率 96%、查询兜底 4%、对账差异率 <0.1%。
- 用状态机 + 规则表替代 600 行 if-else，新增红冲场景由改代码变为改配置，状态迁移单测全覆盖。

---

## 12. 速记卡（面试前 5 分钟）

```
一句话：数电票不能作废只能红冲；我做的是线上闭环，87% 自动化。
三个数：3 万张/月、1200 单红冲、40min→7min。
三个难点：结果收敛（提交≠受理≠开票）、超冲、分支爆炸。
三件套：双状态+单一收敛点、金额台账+条件更新、Outbox+对账。
三个钩子：回调为主查询兜底 / 余额为什么还能冲 3.27 / 剩下 13% 是什么。
一个不足：跨年冲红只做到凭证，没做自动对账。
```

---

## 附：税务规则的正确说法（避免讲错）

- 数电票**不能作废**，只能开具红字发票冲减。
- 红字发票必须与蓝字发票关联，累计红冲金额不得超过蓝票金额。
- 受票方已做用途确认或入账确认的，需通过《红字发票信息确认单》，经对方确认后开具；未确认的，开票方可直接发起（具体以主管税务机关口径为准）。
- 红字发票的税率、商品编码原则上应与蓝票一致。
- 购买方已抵扣的，取得红票后需做进项税额转出。
- 跨年冲红涉及会计期间与收入调整，需财务/税务确认，系统不自动反结账。

> 讲的时候加一句「各地税局口径有差异，所以我们把规则做成配置，按税号生效」——既严谨，又顺带展示了设计能力。
