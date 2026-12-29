# 智慧矿卡开发协作指令

本文件是 AI 和开发者进入仓库后的快速约束。日常协作入口是[贡献与协作开发指南](CONTRIBUTING.md)，详细流程见[多小组并行增量开发规范](docs/development-workflow.md)。

## 开始任务

- 有 Issue 编号时，先运行 `gh issue view <编号> --comments`，再查看关联 PR、受影响模块和已有验收记录。
- 查看当前分工和进展时，运行 `gh issue list --state open` 和 `gh pr list --state open`。
- 没有 Issue 时，先创建或补充 Issue。功能开发从 Issue 开始，分支只服务一个 Issue。
- 从最新 `main` 创建短分支，推荐使用 `codex/issue-<编号>-<简短描述>`。
- 提交 Draft PR，关联 Issue，写明变更、测试、设备、端口、云端模式和实际回读结果。

## 模块入口

先看根目录 [README.md](README.md)，再按模块 README 构建和验证。

| 模块 | 入口 | 责任 |
| --- | --- | --- |
| STM32 固件 | [`1-STM32/README.md`](1-STM32/README.md) | 外设驱动、CAN、串口、IoTDA 设备侧、执行回读和安全状态机 |
| Android 车机 | [`2-HMI/README.md`](2-HMI/README.md) | 车况、车辆控制、视觉、语音入口和车机交互 |
| Vue 大屏与孪生服务 | [`3-Vue/README.md`](3-Vue/README.md) | 仿真、孪生、调度、场景和运营界面 |
| 跨端契约 | [`docs/smartmine-contract.md`](docs/smartmine-contract.md) | 字段、单位、枚举、命令、错误码和兼容策略 |
| MCP 共享包 | [`docs/mcp/`](docs/mcp/) | 串口和 IoTDA MCP 的脱敏配置及接入说明 |
| SU-03T 语音板 | [`docs/语音板开发SU03T/README.md`](docs/语音板开发SU03T/README.md) | 配置导出结构、命令体系和后续生成器 |

实验版使用 STM32 C++ 固件、Kotlin Android 车机和 Vue 3 + TypeScript 大屏。课程版的 `2-HMI/backend/` 保存在 `course-archive` 标签。修改课程固件前确认并保留已有 GBK 文件编码，新文件统一使用 UTF-8。

## 接口和模块边界

- 修改车况字段、单位、灯控、回读规则或语音命令时，同时核对 STM32、Android、大屏和孪生服务中的生产端与消费端。
- 修改调度接口时，同时核对车机、大屏和孪生服务。
- 跨端改动先在 Issue 中写发起端、接收端、字段、类型、单位、样例、失败处理和回读规则。
- 新外设、新服务和新页面优先放在独立驱动、适配器、服务或页面目录中，减少公共入口和共享文件冲突。
- 不直接读取其他模块的内部状态，不复制协议字符串，不用全局变量传递业务状态。
- 优先新增可选字段、枚举值、版本号或适配器，保留已有命令和旧客户端的兼容性。
- 受影响的实现、契约、配置模板、说明和验收步骤随同一改动更新。

## 配置与依赖

- Android 或大屏接入外部服务前，先核对现有依赖、官方 SDK 覆盖范围、运行环境和鉴权方式。
- 固件沿用现有架构，协议和执行逻辑的改动以 Issue 范围为限。
- 每组使用自己的设备 ID、云资源、平板和硬件。真实凭据只写入本机配置，不提交到 GitHub。
- 提交空配置模板。常用本机配置包括 `deployment_config.local.h`、`deployment.local.properties`、`.env.local` 和 `config.local.toml`。
- 固件、Flash 备份、串口日志和云端导出文件可能包含设备信息，留在本机或脱敏后再作为证据提交。

## 测试和验收

- 本地先运行受影响模块的测试和构建，再提交 PR。
- 跨端契约改动后运行 `python -I tools/check_contract.py`。
- GitHub Actions 默认只检查跨端契约和 STM32 宿主机 CTest，运行在 `windows-latest`，使用预装的 MinGW 进行 x64 宿主编译，保持与团队的 Windows 11 x64 开发环境一致。
- Android、Vue、孪生服务和 STM32 ARM 交叉编译由对应模块的 PR、本地脚本或手动 workflow 验证，不阻塞每个小 PR 的轻量检查。
- CI 不连接真实设备、不烧录、不访问真实 IoTDA、不操作 CAN 总线，也不替代平板、语音板和实车验收。
- 软件测试、仿真、串口回读、云端回执、平板相机和实车结果分开记录，不能把 Mock 或历史日志当作本轮实物证据。
- 涉及烧录、CAN 或实车命令时，使用 Issue 指定的设备和环境。烧录流程见 [`docs/firmware-flashing.md`](docs/firmware-flashing.md)。
- 实板验收记录版本号、HEX 路径、探针、串口、输入、回读结果和未覆盖范围。

## 当前基线

- `main` 包含 STM32 外设驱动和普通固件构建入口。固件以 500 kbit/s 正常模式参与 CAN 总线。
- `main` 已包含基础 CI 和工具链自动发现，STM32 可通过 `build.ps1` 构建，烧录前可用 `flash.ps1 -WhatIf` 预检查。
- Android、Vue 和孪生服务已有融合基线，后续功能按开放 Issue 增量开发。
- 真实硬件、IoTDA、CAN、语音板和实车能力以本轮实际验收记录为准。
