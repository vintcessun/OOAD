# RBAC3 三范式架构规则与审查重构正反面经验蒸馏

本文档持久化沉淀 `rbac-center` 在多轮人工审查与架构重构中**实际采纳的正反面设计经验**、**理性甄别保留的课程设计决策**以及 **`structured` / `ddd` / `fullpower`（含 `WebFlux + R2DBC`）三范式硬性边界**，防止长上下文演进后遗忘或回退。

---

## 一、 实际采纳的 13 项核心架构与安全重构经验（反例 -> 正例）

| 序号 | 审查维度 | 历史反例（坏味道与根因） | 采纳落地的正例（架构改进） |
| :--- | :--- | :--- | :--- |
| 1 | **RS256 JWT 密钥生命周期与轮换** | 构造器无脑内存生成随机 RSA-2048 密钥且硬编码固定 `kid`：生产重启全员 Token 401、多实例无法互验、下游系统按固定 `kid` 缓存旧公钥导致验签雪崩。 | `Rs256JwtTokenAdapter` 支持加载持久 PKCS#8 私钥与 X.509 公钥，代码层默认 `allowEphemeralKey=false`（缺省持久密钥启动即失败）；支持 `previous-public-keys` 按 Header `kid` 平滑轮换验签并在 JWKS 并列导出；显式演示模式自动将 `kid` 绑定公钥 SHA-256 指纹。 |
| 2 | **端口契约包 `service.port` 纯化** | 在 `service.port` 内混放 `@Component` 注册表、11 个具体评估器、4 个策略实现与图算法类，导致“契约层”变成“半契约半实现层”。 | `service.port..` 100% 只保留纯接口（新增 `ConstraintRuleEngine`、`AuthzSnapshotCachePort`、`SessionAuthzSnapshotPort`）、纯数据契约与声明式业务注解（`@GrantMutation`、`@PreserveOperableSuperAdmin`）；纯 JDK 共享实现全部迁入 `service.shared..` 且去除全部 Spring 注解。 |
| 3 | **业务异常与 HTTP 传输协议解耦** | `BusinessErrorCode` 枚举硬编码 `400/401/403/409/412/423/503` 且 `BusinessException.httpStatus()` 暴露 HTTP 状态码，使核心领域模型反向感知 Web 协议。 | `BusinessErrorCode` 与 `BusinessException` 彻底剥离 HTTP 状态码；在 `api.common.HttpErrorStatusMapper` 用 Java 21 穷尽 `switch` 单向映射 `HttpStatus`（编译期防漏项），向基础设施过滤器与日志切面仅通过 `ToIntFunction<BusinessErrorCode>` 函数式注入。 |
| 4 | **领域模型与 `*UseCase` 应用 DTO 解耦** | DDD 与 FullPower 领域聚合、领域窄端口直接接收或返回 `RoleHierarchyGrantUseCase.RoleNodeItem`、`IdentitySessionUseCase.LoginTokenResult` 等应用层 DTO。 | 领域层与领域端口定义独立纯领域模型与快照（如 `DomainRoleNode`、`FullPowerRoleHierarchy.RoleNode`、`DomainSessionActiveRolesSnapshot`），应用层/目录服务单向负责领域模型到 `*UseCase.*Result` 的边界转换。 |
| 5 | **持久化层彻底剥离约束引擎与缓存策略** | `RbacSnapshotPersistenceLoader` 与 R2DBC 适配器直接注入 `ConstraintEvaluatorRegistry` 和 `ScopedAuthzSnapshotCacheAdapter`，在数据加载层内部跑动态职责分离冲突判定。 | 抽出纯领域策略 `SessionAuthorizationPolicy`（位于 `service.shared.policy`）与安全层协调器 `ScopedSessionAuthzResolver` / `ReactiveSessionAuthzResolver`；持久化层只负责查库、三表 HMAC 验签与 AES 解密产出 `SessionAuthzInputSnapshot`。 |
| 6 | **消除业务层对 `infrastructure.aop` 的反向依赖** | `Ddd*Service`、`FullPower*Service` 直接 `import com.xmu.rbac3.infrastructure.aop.GrantMutation`，打破洋葱/六边形依赖方向。 | 将声明式业务意图注解 `@GrantMutation` 与 `@PreserveOperableSuperAdmin` 上移至 `service.port.log`，`infrastructure.aop.*Aspect` 反向依赖 `service.port.log`，恢复单向依赖。 |
| 7 | **满血账号聚合职责收敛与显式操作者传参** | `FullPowerUserAccount` 既管口令校验又越界创建会话并调 `JwtTokenPort` 签发 Token；`FullPowerRoleCollaborators` 塞入线程级 `CurrentOperatorProvider` 隐式取操作者。 | `FullPowerUserAccount` 收敛为高内聚的 `authenticateForSystem` 与改密；新会话开启交由 `FullPowerIdentityCatalogService.openAuthenticatedSession`（Creator），JWT 签发留于应用边界；`FullPowerRole*` 领域方法一律显式接收 `OperatorContext actor` 参数。 |
| 8 | **多协议异常处理器与 WebFlux 路由/处理器拆分** | 单个 `@RestControllerAdvice` 用 `request.getRequestURI().startsWith("/api/v1/")` 揉合管理端信封错误与外部 `/auth/*` 扁平错误；单个类混装 WebFlux 路由表与 9 个 Handler 方法。 | 按 `assignableTypes` 拆分为 `AdminApiExceptionAdvice` 与 `ExternalAuthExceptionAdvice`；WebFlux 拆分为 `FullPowerReactiveRouterConfig`（纯路由声明）与 `FullPowerReactiveQueryHandler`（纯请求转换）。 |
| 9 | **消除安全配置巨石类与每请求全表查角色** | `ServletSecurityConfig` 内嵌数百行过滤器且每次 HTTP 请求都执行 `roleRepo.findAllByOrderByIdAsc()` 把角色码反查为 ID。 | 在 `CachedSessionAuthzSnapshot` 直接保存推导好的 `effectiveRoleIds`，并将过滤器独立提取为 `ServletJwtApiGateFilter`，`ServletSecurityConfig` 回归精简安全链装配。 |
| 10 | **单一端口持久化适配器拆分** | `JpaDddIdentityDirectoryAdapter` 与 `JpaFullPowerIdentityDirectoryAdapter` 同时实现账号、会话、组织目录三个不相关端口，注入 9 个依赖。 | 拆分为单一端口职责的 `JpaDddAccountAdapter`、`JpaDddSessionAdapter`、`JpaDddDirectoryAdapter`、`JpaDddRoleConstraintAdapter`（FullPower 同理拆为 4 个独立适配器）。 |
| 11 | **强类型状态枚举替代裸字符串** | `ConstraintStatusDto(String status)` 与领域对象内直接持有 `"ACTIVE"` / `"ENABLED"` 裸字符串判等。 | 请求边界引入 `ConstraintTargetStatus` 强类型枚举；`service.shared.model` 引入 `AccountStatus`、`SessionStatus`、`RoleStatus` 枚举供领域聚合统一表达状态不变量。 |
| 12 | **集中组合根装配替代散落条件注解** | 数十个 Service 与 Adapter 类头重复散落 `@Service`/`@Repository` + `@ConditionalOnProperty(name = "app.backend-strategy", ...)`。 | 遵循 `shared-controller-backends` 规范建立 `SharedDomainPolicyConfig` 与 `BackendParadigmCompositionConfig`（4 个静态配置切片），集中管理三范式与双平面的 Bean 装配。 |
| 13 | **强版本标签计算与数据库迁移基线** | `RbacDerivationAlgorithms` 混入 HTTP `ETag` 引号格式化细节；`application.yml` 固定 `sql.init.mode: always` 缺少版本化迁移基线。 | 将强版本标签提取为 `RoleGrantVersionTagCalculator`；新增 `db/migration/V1__rbac3_baseline_schema.sql` 并将 SQL 初始化改为 `${SPRING_SQL_INIT_MODE:always}`。 |

---

## 二、 理性甄别与明确保留的 4 项课程教学设计（为何“不盲目全盘接受”）

在代码审查中，若遇到建议修改以下 4 项设计，**必须拒绝修改并阐明教学与工程理由**：

1. **保留 `FullPower` 领域对象内的 `transient` 窄协作者与 `reattachCollaborators(...)`**
   - *误判意见*：“领域对象带 `transient` 端口和 `Serializable` 不够纯粹，建议改成无协作者的纯内存对象由 Service 保存”。
   - *保留理由*：若剥离协作者把持久化调回 Service，满血模型就会退化回范式二（DDD）！邱明老师《面向对象分析与设计》满血模型（`fullpower-pattern.md`）的核心特征正是领域对象自身通过窄接口协同完成行为闭环，并在进出 Redis 缓存/序列化字节流时通过 `transient` 剥离连接、反序列化后 `reattachCollaborators` 恢复。
2. **保留 `Structured*` / `Ddd*` / `FullPower*` 类名前缀**
   - *误判意见*：“类名带架构风格前缀显得刻意，建议去掉前缀靠包名区分”。
   - *保留理由*：① 单工程同进程容纳三套实现时，同名类易引发 Spring 默认 Bean 名称冲突与阅读混淆；② MongoDB 分层运行日志（`rbac_operation_logs`）采集 `declaringType.getSimpleName()` 作为可观测字段，前端工作台与自动化测试直接据此直观验证当前请求命中的范式实现。
3. **保留 `Structured` 范式直接注入 Spring Data JPA 仓储与 `RbacSnapshotPersistenceLoader`**
   - *误判意见*：“`Structured` 也应该抽象一套领域 Repository 接口解耦 JPA”。
   - *保留理由*：`Structured` 在课程中代表经典的**结构化事务脚本（Transaction Script）**对照组。保留其直接编排表实体与 JPA Repository，才能与 `DDD`（聚合根 + 纯领域仓储接口）及 `FullPower`（满血对象自持窄协作者）形成真实鲜明的三范式架构对比。
4. **保留三范式共享底层 20 张表 JPA Entity、Spring Data Repository、密码学与 `schema.sql`**
   - *误判意见*：“为了彻底隔离，三套范式应该各自建一套 Entity 或彻底删掉 `schema.sql` 只留 Flyway”。
   - *保留理由*：① 遵循控制变量原则，底层表结构、行级 HMAC、AES-GCM 与 Redis/Mongo 基础设施一致，才能证明三套范式在 100% 相同外部契约下的内部软件结构差异；② `FullPower` 的 `reactive` WebFlux + R2DBC 平面严格禁止引入阻塞 JDBC `DataSource`（而 Flyway 依赖 JDBC `DataSource`），保留与 `V1__rbac3_baseline_schema.sql` 同步的 `schema.sql` 可确保纯 R2DBC 内存库测试零阻塞启动。

---

## 三、 单工程三范式 + 双平面依赖方向硬规则（ArchUnit 长期门禁）

```text
api (共享 MVC Controllers + WebFlux Router/Handler + 协议异常映射 HttpErrorStatusMapper)
 │  仅依赖 service.port.*
 ▼
service.port (100% 纯接口、纯命令/结果 Record、纯业务注解，零 Spring 注解、零 HTTP 状态码)
 ▲
 ├── service.shared (100% 纯 JDK：图推导算法、11 个多态约束评估器、四大业务合规策略、强类型状态枚举)
 │
 ├── service.structured (范式一：事务脚本，允许直接编排 JPA Repository + service.shared 策略)
 │
 ├── service.ddd
 │    ├── application (薄编排 + 事务边界 + 领域快照 <-> UseCase Result 转换，零 infrastructure 导入)
 │    └── domain      (100% 纯 JDK 聚合根 + 单一职责领域仓储接口，零框架依赖、零 UseCase DTO 依赖)
 │
 └── service.fullpower
      ├── application (超薄事务转发 + Catalog 集合加载/新建/reattach + 显式提取 OperatorContext，零 infrastructure 导入)
      ├── domain      (100% 纯 JDK 满血对象 + transient 窄协作者 + 单一职责窄端口，零 UseCase DTO 依赖)
      └── reactive    (WebFlux 高频只读查询服务 + 纯 R2DBC 数据读取窄端口，零阻塞写端口、零 infrastructure 导入)
 ▲
 └── infrastructure (JPA 单一端口适配器、纯 R2DBC 数据适配器、安全过滤器/快照协调器、AOP 切面、密码学、Redis、MongoDB)
      ▲
      └── config (SharedDomainPolicyConfig + BackendParadigmCompositionConfig 集中组合根装配)
```
