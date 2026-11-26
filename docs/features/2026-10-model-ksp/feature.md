# 模型映射与 KSP

## Feature

用户声明普通 Kotlin data class，由 KSP 生成模型描述、字段路径、codec 和创建入口，
通过类型化查询完成数据库 CRUD。执行链继续使用已推送的执行内核 `e619a5f`，
Connector 不接收应用模型或反射类型。

## Scope

- 模型 schema 与存储 schema 分开，支持逻辑字段与数据库列重命名。
- 支持 Long/String/Boolean、nullable、单列主键、自动整数键和唯一字段。
- 类型化字段、谓词、排序、投影、创建、更新与删除；Db/Transaction 共用显式 Executor。
- KSP 生成每模型独立文件，验证错误诊断、编译失败与增量重生成。
- quickstart 迁移到生成 API，并用真实 SQLite 验证模型往返和事务行为。

本轮不引入 Exposed、运行时模型反射、关系加载、隐式迁移或新后端。

## Acceptance

- [x] 模型无需继承框架类型，生成的 create 必须提供所有非空、非自动字段。
- [x] 字段值类型错误、跨模型谓词/赋值和缺少必填创建参数编译失败。
- [x] 修改列名不改变 Kotlin 属性名，数据库值经 codec 解码回原模型。
- [x] all/single/singleOrNull/firstOrNull 明确区分基数，投影只选择声明的列。
- [x] 更新未赋值字段不变，显式 null 写入 NULL，数据库读取的旧模型保持快照。
- [x] 限制条数/排序后的查询不可静默变成不受限的批量 mutation。
- [x] 生成模型通过同一 Executor 在独立调用与事务中执行，失败仍按既有契约回滚。
- [x] 非法模型在 KSP 阶段给出明确诊断；处理器不修改用户源文件。
- [x] 多模型增量构建时按模型隔离生成，修改/删除模型不会留下过时输出。
- [x] clean build、全部测试和模型 quickstart 通过，继续使用 Kotlin 2.4.21 与 toasty 命名空间。

## Tasks

- [x] 收敛模型 descriptor、类型化查询和生成契约。
- [x] 实现模型 lowering、codec 与真实数据库验证。
- [x] 接入 KSP 处理器、编译失败及增量验证。
- [x] 更新 consumer 和文档。
- [x] 提交并推送本阶段变更。

## Verification

2026-10-27，Kotlin 2.4.21、KSP 2.3.12、Gradle 8.14.4、JDK 23，编译 warnings-as-errors。

```sh
./gradlew clean build :examples:quickstart:run
./gradlew :toasty-ksp:test
git diff --check
```

- 保留执行内核原有 18 个测试，新增 5 个手写 descriptor 的 SQLite 行为测试、1 个生成模型 SQLite 测试、
  4 个 Gradle TestKit 功能测试；合计 28 个测试通过，无失败或跳过。
- TestKit 运行独立 consumer 的真实 KSP/Kotlin 编译，覆盖 15 个预期编译失败场景：
  6 个错误类型/模型根/创建参数场景、8 个模型结构/名称诊断场景、1 个非自动主键缺失场景。
- 编译成功验证 nullable/别名、关键词属性、转义存储名、框架成员同名字段及唯一查询。
- 增量验证无变更时任务 UP-TO-DATE、修改字段时重生成、其他模型输出保持有效，以及删除源模型后清理生成文件。
- TestKit 任务显式声明所消费的 core/runtime/model/processor jars 为输入，模型 API 变化会重新触发编译契约测试。
- quickstart 已改用实际生成的 Users/Todos，完成事务创建、唯一查询、过滤、更新、投影及删除。
- 收尾检查了 nullable 投影 single 的基数语义、写入范围、schema/codec 对齐、生成代码名称与字符串转义，
  未发现阻断项。

## Notes

用户已授权 commit + push 并持续推进；上一阶段 `e619a5f` 已推送到 origin/master。

本阶段实现提交：`b50af4e`，已推送到 `origin/master`。模型映射与 KSP 两个里程碑完成，
下一阶段按主设计进入关系加载与多步执行计划。
