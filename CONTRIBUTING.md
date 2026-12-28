# 贡献与协作开发指南

感谢参与智慧矿卡项目。仓库由 STM32 固件、Android 车机、Vue 大屏、孪生服务和文档共同组成。项目采用 **Issue 驱动、短分支开发、PR 审查、CI 检查、分层验收** 的协作范式。

详细约束见[多小组并行增量开发规范](docs/development-workflow.md)。本文件是 GitHub 贡献入口，适合新成员和其他小组快速上手。

## 一次开发的完整闭环

```text
提出 Issue
   ↓
补齐范围并认领
   ↓
从最新 main 创建短分支
   ↓
实现一个可验收增量
   ↓
提交 Draft PR
   ↓
运行本地测试和 GitHub Actions CI
   ↓
完成评审、解决冲突
   ↓
合并 main
   ↓
记录联调或实物证据
   ↓
关闭 Issue
```

每个环节都留下可追溯信息。Issue 说明要做什么，PR 说明改了什么，CI 说明软件检查结果，验收记录说明真实设备或云端覆盖范围。

## 1. 先从 Issue 开始

任何成员都可以提出改进建议，也可以直接认领现有 Issue。Issue 需要写清以下内容：

- 背景和目标
- 本次实现范围
- 明确不包含的内容
- 负责小组和认领人
- 受影响的模块和文件
- 输入、输出、字段、单位、命令和示例
- 失败、超时、重试和回读规则
- 软件测试、联调测试和实物验收范围
- 依赖关系和阻塞项
- 完成定义

一个 Issue 应该对应一个可以独立构建、测试和验收的增量。涉及多个模块时，可以使用父 Issue 或 Epic 管理整体目标，再拆出固件、车机、大屏和测试子 Issue。

大型 Android 布局重构、公共架构迁移和长期基础设施建设都适合建立长期 Issue。长期 Issue 需要继续拆成可合并的小 PR，每个 PR 都保持主干可构建，并写明截图、兼容范围和回滚方式。

## 2. 认领和创建分支

认领 Issue 后，从最新 `main` 创建短生命周期分支。推荐命名：

```text
codex/issue-<编号>-<简短描述>
```

示例：

```powershell
git switch main
git pull --ff-only
git switch -c codex/issue-42-fan-control
```

分支规则如下：

- 一个分支服务一个 Issue
- 不使用多人长期共享的功能分支
- 不在功能分支中混入无关格式化、批量重排或其他功能
- 分支过期时先同步 `main`，再继续实现
- PR 合并后删除已完成分支

## 3. 按模块边界开发

| 模块 | 目录 | 主要责任 |
| --- | --- | --- |
| STM32 固件 | `1-STM32/` | 外设驱动、CAN、串口、IoTDA 设备侧、执行回读和安全状态机 |
| Android 车机 | `2-HMI/android/` | 车况、车辆控制、视觉、语音入口和车机交互 |
| Vue 大屏与孪生服务 | `3-Vue/` | 仿真、孪生、调度、场景和运营界面 |
| 跨端契约 | `docs/smartmine-contract.md` | 字段、单位、枚举、命令、错误码和兼容策略 |
| 测试与验收 | 各模块测试目录和 `docs/` | 自动化测试、联调记录、硬件回读和交付证据 |

新功能优先放入对应模块的独立文件、服务或适配器。模块之间通过明确接口通信，不读取其他模块的内部状态，不复制协议字符串，不依赖隐式全局变量。

## 4. 跨端改动先定契约

涉及车况字段、单位、灯控、回读规则、调度接口或语音命令时，先在 Issue 中写清：

- 发起端和接收端
- 字段名称、类型、单位和取值范围
- 请求与响应示例
- 错误码、超时、重试和幂等规则
- 数据来源、时间戳和回读方式
- 旧客户端和旧命令的兼容策略

修改后同步核对 STM32、Android、大屏和孪生服务中的生产端与消费端，并更新实现、契约说明和验收步骤。优先新增可选字段、枚举值、版本号或适配器，减少对已有调用方的冲击。

## 5. 尽量降低并行开发冲突

以下文件属于高冲突区域：

- `docs/smartmine-contract.md`
- 固件主循环、公共路由和引脚表
- Android 共享 ViewModel、导航和全局主题
- Vue 应用入口、全局契约和路由
- 根 README、构建脚本和 CI 配置

修改高冲突文件时，Issue 需要写明修改原因、影响范围和负责人。可以先提交契约或基础设施 PR，再提交业务 PR。新外设、新服务和新页面尽量使用独立目录，最后通过小范围接入点合并。

并行开发时采用下面的合并策略：

1. 先合并接口和最小骨架
2. 各组在自己的模块目录中并行实现
3. 每个 PR 只处理一个清晰的增量
4. 共享文件的改动集中到少数 PR
5. PR 合并前同步最新 `main`
6. 冲突解决后重新运行受影响的测试和契约检查

冲突解决不能只保留某一侧文本。需要同时检查功能、测试、文档和验收证据是否完整。

## 6. 本地开发和测试

提交 PR 前，按受影响模块运行检查。

### STM32

```powershell
Set-Location 1-STM32
.\test.ps1
.\build.ps1
```

需要抓包或诊断固件时再运行：

```powershell
.\build.ps1 -SilentCan  # 仅抓包/诊断时使用
```

真实烧录按[STM32 固件构建与烧录教程](docs/firmware-flashing.md)执行。`flash.ps1 -WhatIf` 用于无写入预检查，真实烧录结果需要单独记录。

### Android

```powershell
Set-Location 2-HMI/android
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

### Vue 和孪生服务

```powershell
Set-Location 3-Vue
npm ci
npm run test
npm run build

Set-Location twin-server
uv run --locked --group dev pytest
```

跨端协议改动后运行：

```powershell
Set-Location D:\Code\STM32
python -I tools/check_contract.py
```

## 7. CI 的职责

GitHub Actions 位于 `.github/workflows/ci.yml`，会在 Pull Request、推送到 `main` 和手动触发时运行。默认 CI 保持轻量，只做两项快速检查：

- 跨端契约检查
- STM32 宿主机 CTest

默认 CI 使用 `windows-latest`，通过 runner 预装的 MinGW 做 x64 宿主编译，与项目统一的 Windows 11 x64 开发环境保持一致。Android、Vue、孪生服务和 STM32 ARM 交叉编译由对应模块的 PR、本地脚本或按需单独执行，不作为每个小 PR 的必跑项。CI 不连接真实设备、不烧录、不访问真实 IoTDA，也不操作 CAN 总线。平板、语音板、实车、串口和云端验收需要在本地或现场单独完成并记录。

## 8. 配置、凭据和设备数据

仓库只提交空配置模板。真实凭据、设备密钥、MQTT 密码、云端临时凭据、端口号和 Flash 备份留在本机或授权设备中。

- STM32 使用 `deployment_config.local.h`
- Android 使用 `deployment.local.properties`
- Vue 使用 `.env.local`
- 孪生服务使用 `config.local.toml`
- MCP 使用 `docs/mcp/` 中的脱敏模板

不要把真实凭据写入 Issue、PR、日志附件或示例配置。日志中出现设备 ID 时，按项目要求脱敏。

## 9. PR 要求

PR 默认创建为 Draft，尽早暴露接口和结构问题。PR 描述至少包含：

- 关联 Issue，例如 `Fixes #42`
- 变更摘要和受影响模块
- 接口、字段或数据结构变化
- 执行过的测试命令及结果
- 使用的设备、端口、云端模式和测试输入
- 平板、串口、实车或云端的实际覆盖范围
- 已知问题、未完成项、配置迁移和回滚方式
- 需要评审的高冲突文件

合并前需要满足：

- Issue 范围保持清晰
- 受影响模块构建和测试通过
- CI 通过
- 没有提交真实凭据或设备密钥
- 契约、配置模板和文档同步更新
- 分支已经同步最新 `main`
- 实际验收范围和限制已经记录

## 10. 完成定义

Issue 满足下面条件后才关闭：

- 代码已经合并到 `main`
- 相关自动化测试已经通过
- 跨端接口已经同步
- 配置模板已经更新
- 软件、联调或实物验收范围已经记录
- 已知限制已经写明
- 相关文档已经更新

## 11. 完整示范记录：驾驶视觉页单页布局

下面记录一次真实的 AI 协作开发流程。任务是把 Android 车机的“驾驶视觉”页改成车载大屏的一页布局，让视频或检测画面占据主要区域，场景、画面源和状态操作集中在紧凑控制栏中。

### 任务提出和认领

1. 新建 Issue [#21 驾驶视觉页车载大屏单页布局优化](https://github.com/IA3001/STM32/issues/21)。
2. 在 Issue 中写明背景、范围、不包含内容、验收标准和完成定义。
3. 由开发者或 AI 认领 Issue，并在讨论中留下认领记录。
4. 从最新 `main` 创建 `codex/issue-21-vision-one-page` 分支。

### 实现

本次改动集中在 `2-HMI/android/app/src/main/java/com/miningtruck/experiment/hmi/VehicleDashboard.kt`：

- “驾驶视觉”页使用独立的一页布局，不再沿用其它标签页的纵向滚动列。
- 左侧保留主视频或检测画面，右侧放置告警、场景、模型、画面源和状态信息。
- 场景切换、CameraX 权限、样本回放、检测框、告警和事件上报继续调用原有逻辑。
- 其它标签页保留原有滚动行为，避免扩大改动范围。

### 验证和修复

在 Android 模块目录执行：

```powershell
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

第一次运行发现新增 `BoxWithConstraints` 未使用约束，Lint 报 `UnusedBoxWithConstraintsScope`。移除不必要的 `BoxWithConstraints` 后重新运行，单元测试、Debug 构建和 Lint 全部通过。

### PR 和审查

1. 提交包含实现、测试结果和布局策略的 Draft PR，并关联 `Fixes #21`。
2. AI 按 PR 模板检查组件边界、视觉逻辑是否保持、布局溢出风险、测试证据和回滚难度。
3. 人工审查重点是横向车载屏的实际显示、触控尺寸、相机预览和样本模式。
4. 审查通过后将 Draft PR 标记为 Ready，合并到 `main`，再关闭 Issue。

这个示例展示了推荐的最小闭环。后续各组可以替换 Issue 内容和模块目录，复用同一套流程。

## 12. 负责人和沟通

模块负责人负责评审接口和共享文件，功能开发仍由 Issue 认领人完成。当前模块责任可以按下面的默认分工理解：

- 固件组负责 `1-STM32/`
- 车机组负责 `2-HMI/android/`
- 大屏组负责 `3-Vue/`
- 接口负责人负责 `docs/smartmine-contract.md`
- 测试负责人负责回归和验收记录

遇到接口争议时，在 Issue 中保留讨论和决策记录。先用最小可运行闭环验证约定，再继续增加功能。

## 相关入口

- [多小组并行增量开发规范](docs/development-workflow.md)
- [开发协作约定](AGENTS.md)
- [跨端协议契约](docs/smartmine-contract.md)
- [STM32 固件构建与烧录教程](docs/firmware-flashing.md)
- [GitHub Actions CI](.github/workflows/ci.yml)
