---
name: rbac-code-review-redlines
description: >-
  RBAC 统一身份与权限中心项目专属代码审查与重构红线（沉淀自第二、三、四轮代码走查、评审纪要与三范式架构蒸馏）。
  在编写、评审或重构本项目 Java 后端（Structured / DDD / 满血模型 / WebFlux）与 Vue3 前端代码时必须加载核对。
---

# RBAC 项目代码与设计审查红线（「抓蟑螂」全库自检规范）

> 发现一处 AI 生成的设计坏味道，往往意味着全库同类位置都存在同样问题。每次新增模块、切换范式或修复问题时，必须按以下十二条红线做全库扫描与自检，并结合 [references/paradigm-and-review-distillation.md](references/paradigm-and-review-distillation.md) 核对三范式职责边界与理性取舍。

## 1. 严禁控制耦合（Control Coupling）

- **禁令**：禁止在公开用例、内部领域仓储/窄端口、Catalog 服务或自定义切面注解中使用 `boolean`、`enum` 或可空 `key == null` 等标志参数混合两种相反或独立的业务行为（例如 `link(..., boolean add)`、`loadSession(..., boolean forUpdate)`、`evictCache(name, nullForClear)`、`@GrantMutation(checkLastAdmin = true)`）。
- **正例**：按标准动宾结构拆分为语义单一的方法与独立注解（如 `addRoleInheritance` / `removeRoleInheritance`、`loadCurrentSession` / `loadCurrentSessionForUpdate`、`evictCacheEntryAfterCommit` / `clearCacheAfterCommit`、独立注解 `@PreserveOperableSuperAdmin`）。唯一例外是直接表达客户端持久化数据列目标状态值的字段（如更新系统约束开关 `enabled` 目标布尔值）。

## 2. 严格分离「入口功能鉴权」与「业务对象鉴权」

- **禁令**：「门锁装在门外，不装在屋里」。既然请求已通过外层 `SecurityFilterChain`（`ServletJwtApiGateFilter`）或响应式 `SecurityWebFilterChain` 完成 JWT 验签、撤销核验与 `sys_api_operation` 默认拒绝路由准入，禁止在业务 `Service` / `ApplicationService` / 领域对象内再次重复查询当前 API 的功能权限码；同时严禁在每次请求过滤时全表扫 `roleRepo.findAll()`，应直接复用已缓存会话快照 `CachedSessionAuthzSnapshot.effectiveRoleIds()`。
- **正例**：
  - **入口层**：负责令牌验签、`jti` 撤销与 `tokenVersion` 核验、受保护路由登记匹配与动态会话冲突（`403 SESSION_ROLE_CONFLICT`）外层拦截（放行自助恢复白名单）。
  - **业务/领域层**：仅负责**对象级与范围级规则**（根部门 `/1/` 全局配置写资格、当前会话各系统授权委派上界 `OperatorPrivilegeCeilingPolicy`、内置 `SUPER_ADMIN` 核心权限保护）。

## 3. 横切关注点切面化、显式代理顺序与业务契约解耦

- **禁令**：
  - 禁止业务层直接导入 `infrastructure.aop.*` 切面注解或静态 `ThreadLocal` 上下文；
  - 禁止在纯增量/资料编辑路径上无脑扫表检查最后一位超级管理员；
  - 禁止切面缺少 `@Order` 导致审计或底线检查漂移到事务外，也禁止在写审计日志组件（`TransactionalAuditPersistenceSupport`）中顺手夹带隐式清缓存副作用。
- **正例**：
  - 声明式注解 `@GrantMutation`、`@PreserveOperableSuperAdmin` 与显式审计登记接口 `MutationAuditRecorder` 一律置于纯契约包 `service.port.log`；
  - 严格固定四层代理顺序：`MongoLayerLoggingAspect(@Order(1))` -> `@EnableTransactionManagement(order = 10)` -> `GrantMutationAspect(@Order(20))` -> `OperableSuperAdminAspect(@Order(25))`。

## 4. 校验顺序遵循 Fail-fast（低开销前置）与强类型边界建模

- **禁令**：禁止先申请数据库排他锁、加载整张继承图再检查 `seniorRoleId == juniorRoleId` 自环或分页参数越界；禁止在 Controller 请求 DTO 与核心领域模型中用裸 `String` 传递有限状态集合。
- **正例**：入口先做零 I/O 快检与强类型枚举绑定（如 `ConstraintTargetStatus`、`AccountStatus`、`SessionStatus`、`RoleStatus`），再申请事务锁与加载快照。

## 5. 守住持久化纯粹边界：零查询泄漏、零策略/约束引擎耦合

- **禁令**：
  - 禁止在 `infrastructure.persistence..` 之外直接注入 `EntityManager` 或编写 `@Query` JPQL/SQL；
  - **禁止持久化加载器或 JPA/R2DBC 适配器反向依赖 `ConstraintRuleEngine`、`ConstraintEvaluatorRegistry`、`service.shared.policy.*Policy` 或 `ScopedAuthzSnapshotCacheAdapter`**，禁止在持久化层做动态会话冲突裁决或抛 `PRIVILEGE_CEILING_EXCEEDED`。
- **正例**：`RbacSnapshotPersistenceLoader` 与 `R2dbcFullPowerSnapshotAndDirectoryAdapter` 仅负责 SQL 查询、三表 `HMAC-SHA256` 验签与 `AES-256-GCM` 解密并产出不可变输入快照；缓存命中/回填协调归 `ScopedSessionAuthzResolver` / `ReactiveSessionAuthzResolver`，纯内存规则推导归 `SessionAuthorizationPolicy` 等纯领域策略。

## 6. 严格区分「纯契约端口包」与「纯 JDK 共享领域算法/策略包」

- **禁令**：
  - 禁止在 `service.port..` 中混放具体算法实现、`@Component` Spring Bean 或 HTTP 状态码（如 `BusinessErrorCode.httpStatus()`）；
  - 禁止在共享策略与算法类上散落 `@Component`，污染跨范式复用层的框架无关性。
- **正例**：
  - `service.port..` **100% 纯接口、纯记录契约与声明式注解**（零 `@Component`、零 Spring/Jakarta 导入，`BusinessErrorCode` 不含任何 HTTP 状态码，由 `api.common.HttpErrorStatusMapper` 穷尽 `switch` 映射 HTTP 协议状态）；
  - `service.shared..` 存放跨范式复用的**纯 JDK** 图算法（`RbacDerivationAlgorithms`）、强版本标签计算器（`RoleGrantVersionTagCalculator`）、多态约束引擎与 11 个评估器、四大领域合规策略及强类型状态枚举，由顶层 `SharedDomainPolicyConfig` 统一注册 Bean。

## 7. 彻底切断领域层对入站 `*UseCase` DTO 与隐式线程上下文的反向耦合

- **禁令**：
  - 禁止 `service.ddd.domain..` 或 `service.fullpower.domain..` 引用任何 `*UseCase` 接口或其嵌套 `*Command` / `*Result` / `*Item` DTO；
  - 禁止满血领域对象在 `Collaborators` 中携带线程级 `CurrentOperatorProvider` 并在领域方法内隐式拉取当前操作者；
  - 禁止 `FullPowerUserAccount` 越界承担新会话创建与 JWT 签发（耦合 `JwtTokenPort`）。
- **正例**：
  - DDD 与 FullPower 领域层及领域窄端口仅使用领域自有值对象与快照，由 `ApplicationService` / `CatalogService` 在应用边界完成领域快照到 `*UseCase.*Result` 的单向映射；
  - 当前操作者 `OperatorContext actor` 一律由应用层显式提取后作为领域方法首参传入；
  - `FullPowerUserAccount` 聚焦账号身份鉴别、锁定与改密，新会话开启由 `FullPowerIdentityCatalogService.openAuthenticatedSession`（Creator）承接，令牌签发留于应用协调边界。

## 8. 单一端口持久化适配器隔离与集中范式组合根装配

- **禁令**：
  - 禁止用一个大而全的 `Jpa*IdentityDirectoryAdapter` 同时实现账号写、会话写与组织目录只读三个不相关端口；
  - 禁止在数十个范式 Service 与 Adapter 类头上散落重复的 `@Service` / `@Repository` + `@ConditionalOnProperty(name = "app.backend-strategy", ...)`；
  - 禁止在一个全局异常处理器与一个响应式类中混装两套不同协议或混装路由表与处理函数。
- **正例**：
  - 持久化适配器按消费者拆分为单一职责类（`JpaDddAccountAdapter` / `JpaDddSessionAdapter` / `JpaDddDirectoryAdapter` / `JpaDddRoleConstraintAdapter` 及 FullPower 对应四适配器）；
  - 由 `BackendParadigmCompositionConfig` 的 4 个静态配置切片集中按 `app.backend-strategy` 与 Web 类型装配；
  - 管理端信封异常（`AdminApiExceptionAdvice`）与外部扁平契约异常（`ExternalAuthExceptionAdvice`）按 `assignableTypes` 物理拆离；WebFlux 路由配置（`FullPowerReactiveRouterConfig`）与请求处理器（`FullPowerReactiveQueryHandler`）分离。

## 9. 生产级非对称密钥安全基线、平滑轮换与数据库演化双兼容

- **禁令**：禁止 `Rs256JwtTokenAdapter` 在生产默认配置下静默生成固定 `kid` 的内存随机 RSA 密钥对（导致重启全员掉线、多实例验签崩溃且下游 JWKS 缓存错配）；禁止硬编码 `spring.sql.init.mode: always` 而不提供环境变量开关与版本化迁移基线。
- **正例**：
  - `Rs256JwtTokenAdapter` 代码默认 `allowEphemeralKey = false`（未配 PKCS#8/X.509 PEM 密钥对时启动即快速失败），支持 `previous-public-keys` 按 JWT Header `kid` 多钥平滑轮换验签与多公钥 JWKS 输出；显式开启本地演示临时密钥时自动将 `kid` 绑定公钥 SHA-256 指纹；
  - 同时维护 `db/migration/V1__rbac3_baseline_schema.sql` 版本化基线与 `${SPRING_SQL_INIT_MODE:always}`，兼顾生产 Flyway 演进与零 `DataSource` 的 WebFlux+R2DBC / H2 契约测试。

## 10. 守住 RBAC3 业务模型与增量缓存红线

- **禁双轨赋权**：管理员只给角色分配 UI 菜单/按钮（以系统顶层 `LOGIN` 为根），受保护 API 权限一律经 `sys_ui_api_mapping` 自动推导，且仅允许激活**直接指派角色**（禁止跳过父角色激活继承子角色）。
- **禁锁死单系统角色**：角色与继承图全局跨系统生效，部门仅作管理范围与角色准入白名单，绝不塞入用户—角色核心授权关系。
- **禁全库一刀切清缓存**：会话鉴权快照键拼入激活直接角色的 `closure_version` 摘要，变更仅递增受影响角色及其上级祖先的 `closure_version`。

## 11. 杜绝模板废话注释，保持 100% 手写方法中文职责与 GRASP 说明

- 严禁模板套话或批次代号类名（`Chain1`/`Chain2`），所有手写构造器与方法必须准确说明业务职责、实际体现的 GRASP 原则与分层迁移理由（详见 `ooad-grasp-method-comments`）。

## 12. 审慎甄别外部或 AI 审查意见（「不盲目全盘接受」）

- 面对外部评审或 AI one-shot 审查清单时，**必须区分真正的架构缺陷与课程故意保留的教学/控制变量设计**（详见 [references/paradigm-and-review-distillation.md](references/paradigm-and-review-distillation.md) 第 3 节）：
  1. **保留** `FullPower` 领域对象的 `transient` 窄协作者 + `reattachCollaborators`（邱明老师满血模型与 Redis 反序列化核心教学规范）；
  2. **保留** `Structured*` / `Ddd*` / `FullPower*` 类名前缀（同进程三范式防 Bean 名冲突 + MongoDB 运行日志 `className` 范式可观测性）；
  3. **保留** `Structured` 直接注入 Spring Data JPA 仓储（维持事务脚本与 DDD/FullPower 端口隔离的横向教学对照）；
  4. **保留**三范式共享底层 JPA Entity、Spring Data 仓储与纯算法（控制变量原则：对比的是业务逻辑组织范式，而非机械复制三份 SQL 与密码学代码）。
