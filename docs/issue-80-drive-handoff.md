# #80 实车控制权交接

## 操作者与控制来源

第一轮目标为一辆登记为 `DEMO-01` 的台架小车。孪生维护车号与 IoTDA 设备 ID 的映射。Android 车机是现场驾驶入口，Vue 是调度员接管入口。孪生根据每位操作员独立的 HTTPS Bearer 凭据与角色鉴权，并把身份写入审计。操作者身份由服务端取得，客户端只提交动作。IoTDA 应用侧命令权限在受控车上由孪生服务持有。Android 的现有直连读数可以保留。孪生的驾控接口绑定登记的唯一实车，旧控制代理拒绝其解锁和运动请求。

| 角色 | 可以执行的交接动作 |
| --- | --- |
| 现场驾驶员 | 请领现场控制权，停车同意或拒绝指定调度员的请求，收回控制权，确认重新开始现场驾驶 |
| 调度员 | 请求已选车辆的控制权，在租约内驾驶或交还 |
| 安全员 | 停车并锁定，按现行安全流程解除联锁。现场紧急断电保持独立 |

STM32 是控制权的最终裁决端。受控模式下，旧 MQTT `CarEnable(true)`、`VehicleMotion` 和 CAN 帧 `0x1ABCDE02` 的解锁或运动操作不能绕过控制权校验。锁定、停车和进入 `ALARM` 依然可用。任何来源的锁定或联锁均撤销当前授权，清除未完成的交接。解除联锁仅走安全流程，随后重新请领。独立台架继续按现有配置使用旧命令，受控模式须由指定设备显式启用。

## 交接状态

| 当前状态 | 动作 | 车端确认及下一状态 |
| --- | --- | --- |
| 停车锁定，无持有者 | 现场驾驶员明确请领 | 回读为停止且无联锁时，授予现场租约。另行解锁后才允许运动 |
| 现场持有 | 调度员请求接管 | 孪生登记待确认请求。车辆继续由现场驾驶员控制 |
| 等待现场确认 | 现场驾驶员同意 | 孪生收回现场租约，车端停车并锁定。等对应设备回执和新的零输出回读 |
| 等待停车回读 | 车端确认零输出、动力锁定、无联锁 | STM32 授予调度租约。与车端回执匹配的新鲜影子出现后，大屏允许调度员明确解锁 |
| 调度员持有 | 调度员交还或现场驾驶员收回 | STM32 撤销租约并锁定，界面等待新停车回读。现场驾驶员明确请领后才恢复 |
| 任意状态 | 联锁、停止续约、车端重启、已检测到车端通信断开或设备身份变化 | 撤销租约、停止输出、锁定动力。现场明确操作后才能重新请领 |

停车回读必须包含 `MotorArmed=false` 和零输出，不能由命令回显推导。回执没有回应或设备回读超时，界面显示「停车待确认」，禁止发放下一租约。停止新运动输入，等车端看门狗并核对现场状态。网络恢复不自动重发、解锁或改变控制权。

## 发起端与报文

Vue、Android 经受信任 HTTPS 接入孪生。使用 `GET /api/v1/trucks/{truck_id}/drive-control` 和同路径的 `POST`。只接受已认证且对目标车有权限的会话。孪生仅在映射的实车目标启用接口，每辆车有单独的状态和序号。停车与撤销可在运动请求等待 IoTDA 回执时触发，迟到结果不得覆盖较新的停车状态。失焦时停止续约，车端据此锁定。方向按钮只发送单次运动请求。

```jsonl
{"action":"request","request_id":"51a5f9ec-2d6d-4ce7-b43b-56602dfa8eaf"}
{"action":"approve","request_id":"51a5f9ec-2d6d-4ce7-b43b-56602dfa8eaf"}
{"action":"motion","lease_id":"bbed0681-4d7c-495f-ad0f-78f57fe50ba6","throttle":30,"steer":0,"duration_ms":300}
```

| 字段 | 规则 |
| --- | --- |
| `action` | `claim_local`、`request`、`approve`、`reject`、`arm`、`motion`、`renew`、`release`、`reclaim_local`、`stop`、`clear_hold` |
| `request_id` | UUID，接管请求及现场决策引用同一请求。响应只向请求双方返回请求标识和具名 `requester`。重复提交最近一次相同决策返回当前状态 |
| `lease_id` | UUID，指示当前车端授权。它不能代替登录身份，须同时匹配车辆、车端授权和操作员 |
| `renew_after_ms` | 持有者收到的后台续约间隔。孪生根据车端回执返回 1250 ms。旧固件回执缺少 `lease_ms` 时返回 250 ms |
| `throttle`、`steer` | 有符号整型百分比，沿用 `-100..100` 和现有方向语义 |
| `duration_ms` | 整型毫秒，受控运动每次 `100..500`，服从车端限速与 500 ms 输出看门狗 |
| `status`、`owner` | `status` 可为 `none / local / dispatcher / requested / parking_unconfirmed`。`owner` 为车端回执中的 `none / local / dispatcher`，同时返回 `MotorArmed`、`left`、`right` 和 `SafetyHold`。只有当前具名持有者可以取得 `lease_id` |

孪生经 IoTDA 向 STM32 下发新增 `SmartCockpit.DriveControl`。沿用 MQTT 命令主题和请求 ID。设备动作使用 `status / grant / arm / motion / renew / revoke / clear_hold`。命令至少按操作校验下表字段。

| 字段 | 规则 |
| --- | --- |
| `boot_epoch` | 车端生成的启动代号，在断电再启动后不重用。从车端状态回执取得。生成失败保持停车锁定 |
| `generation` | 无符号整数。每次锁定、联锁、撤销、检测到连接断开及租约到期时，车端推进代号，已在途的旧授权随之失效。 |
| `lease_id`、`owner` | 授权标识及来源。只有 `grant` 可以安装授权，安装前必须停车锁定，无联锁且不存在另一租约 |
| `seq` | 每次启动周期内针对整车的 32 位无符号序号，按车端接受顺序严格递增，达到上限时停止授予租约。车端 `status` 返回已接受的最高序号，供孪生重启时同步。撤销后保留最高序号，防止已撤销的授权被迟到的 `grant` 重新安装。过期、重复、乱序及旧会话动作不续租，不改变输出 |
| `valid_until_ms` | 当前启动周期的无符号毫秒截止时刻，以 STM32 单调计时判断，按 32 位回绕比较。由服务根据近期 `status` 回执中的 `uptime_ms` 生成，车端拒绝过期或距当前计时超过 1500 ms 的请求；无法取得近期计时时停止发出动力请求 |
| `lease_ms` | 新固件在回执中报告 5000 ms。授予、成功解锁、接受运动或续约时重新计算控制权到期时间。到期立即锁定 |
| `throttle`、`steer`、`duration_ms` | 仅 `motion` 使用。运动不得晚于租约或运动看门狗到期，取较早者 |

```json
{"service_id":"SmartCockpit","command_name":"DriveControl","paras":{"action":"motion","boot_epoch":"42","generation":1,"lease_id":"bbed0681-4d7c-495f-ad0f-78f57fe50ba6","seq":3,"valid_until_ms":12200,"throttle":30,"steer":0,"duration_ms":300}}
```

`status` 请求不变更车辆状态，响应报告当前启动代号、车端计时、最高已接受序号与持有者。以下为 IoTDA 回执载荷示例。

```json
{"result_code":0,"paras":{"action":"status","boot_epoch":"42","uptime_ms":11750,"generation":1,"last_seq":2,"owner":"dispatcher","lease_id":"bbed0681-4d7c-495f-ad0f-78f57fe50ba6","MotorArmed":false,"SafetyHold":false,"left":0,"right":0,"lease_ms":5000}}
```

设备仅对参数合法、当前授权有效且成功应用的控制返回 `result_code=0`。参数错误为 1，状态不允许、过期或所有权不符为 2。孪生校验请求编号及关键回显，在设备影子中用可选的 `DriveOwner`、`DriveLeaseId`、`DriveBootEpoch`、`DriveGeneration`、`DriveSeq` 和现有动力、联锁属性核对交接。命令确认、影子回读、现场动作分别记录。停车与交接在影子端核对启动代号、撤销代号及命令序号，通常在车端动作后的即时上报中确认。孪生接口未登录为 401，角色不符为 403，未登记的目标车为 404，竞争或状态冲突为 409，车端拒绝及超时复用现有码。控制操作超时不自动重发。审计记录时间、车号、操作员、请求、租约、执行结果和后续车端回读。固件为受控回执和车况属性预留独立容量。

## 部署

1. 选择登记为 `DEMO-01` 的专用台架设备。配置其受控固件只接受经过服务器身份校验的 TLS MQTT。ESP-AT 需支持 `CIPSSLCCONF`、`CIPSSLCCN` 和 `CIPSSLCSNI`，CA 槽 0 导入该 IoTDA 端点信任链，配置设备端点主机名和 TLS 端口。用错误的 CA 和主机名验证连接失败，再测正常订阅。现有 TCP 1883 部署仍可用于普通台架固件。
2. 在对应 IoTDA 物模型的 SmartCockpit 服务注册 `DriveControl` 与表中的请求及回执字段。依动作判定请求字段是否必填。添加 `DriveOwner`、`DriveBootEpoch`、`DriveLeaseId`（字符串）以及 `DriveGeneration`、`DriveSeq`（可表示无符号 32 位的整数）五个可选只读属性。空 `DriveLeaseId` 表示无持有者。IoTDA 应用侧命令凭据只供应孪生，车机用独立操作者令牌调用受控接口。
3. 由 STM32 构建目录配置 `-DSMARTMINE_MANAGED_DRIVE=ON` 后构建专用固件。板上 Flash 最后一页保存启动序号，普通烧录不得整片擦除该页。该页写满或写入故障时车端保持锁定。更换设备、整片擦除或重置该页时重新登记 IoTDA 设备身份后再启用接管。
4. 用孪生 `config.local.toml` 启用 `[drive]`，填本地审计路径和三类实名操作者独立令牌。孪生服务绑定回环地址。同机 HTTPS 入口代理 `/api/v1`（含 WebSocket），由可信网关覆盖转发协议头。Vue 构建时启用 `VITE_DRIVE_HANDOFF=true`，通过同源 HTTPS 访问。Android 将孪生地址配置为同一 HTTPS 服务，在车辆控制页登录。安全员通过大屏登录后可停车及解除联锁。
5. 两端驾驶按钮各发送一次 300 ms 的低速脉冲。界面在前台维持控制权续约，运动仍单独受 500 ms 看门狗约束。调度员离开、交还或现场收回时停车并锁定。等待停车期间检查现场，避免把云回执视为实物动作。

## 验收

- STM32 在同一处校验 MQTT 和 CAN 的动力入口。宿主测试包括同车竞争、旧客户端旁路、乱序、重复、会话重启、计时回绕、到期停车、收回和联锁。
- 孪生覆盖会话权限、车号和设备匹配、并发时只授权一个持有者、回执和回读时间、审计、故障停车和 Mock 隔离。Android 增加现场确认及收回入口。Vue 增加实车接管、交还、设备与控制权展示。浏览器仿真依赖 #79，继续使用其模拟控制。
- 台架验收用已登记的车、平板和大屏。记录实际烧录的固件提交与 HEX、探针、串口、CAN、IoTDA 模式和两位操作者。架空两轮并由现场人员掌握物理断电。正向检查现场驾驶 → 同意 → 停车锁定 → 大屏接管 → 交还 → 现场明确恢复。反向检查未授权操作员、另一台大屏、旧版直发、失焦、断网、迟到报文、主动收回、联锁和重启。分别采集回执、固件状态、影子及两轮动作。
- 复用 #72 实机验收的 `DEMO-01` 台架作为候选环境。该次已通过 CAN 动力和 IoTDA 联锁拒绝，现场接管仍需按本表重新验收。

提交前软件验证使用宿主机和 fake IoTDA。

### 2026-12-29 台架记录

- `DEMO-01` 使用 ST-Link V2 经 SWD 烧录验证受控镜像。COM7 以 115200 8N1 读到 `motor_armed=0`、`left=0 right=0`。COM9 为 CAN 适配器，本轮未发 CAN 帧。P25T 平板已连接，本轮未安装 APK。
- 实测镜像基于 `8edf7c9`，加上 TLS 配置阶段诊断。配置指向 IoTDA live 的 MQTT TLS 端口 8883。镜像位于 `1-STM32/build-drive/mining_truck.hex`，SHA-256 为 `1C3D38760C5CBB8C99BB5320000FABDEE123E638EE4560A5C14A3171386F05D2`。镜像和现板备份含本机配置，留在工作树的忽略目录。
- ESP8266 可连接 Wi‑Fi，但返回 `cloud: ESP-AT rejected CIPSSLCCONF`。临时版本探测镜像用 `AT+GMR` 回读 `AT version:1.7.0.0(Aug 16 2018 00:57:04)`。电脑已通过同一接入地址的 TLS 1.2 证书校验，车端 TLS 订阅未建立。
- IoTDA 现有物模型缺少 `DriveControl` 及五项控制权属性。本轮未修改物模型或下发动力命令。完成诊断后已恢复并校验原 STM32 应用镜像，保留启动序号页。COM7 再次回读双轮输出为零，IoTDA 恢复 `ONLINE`，新鲜影子上报 `MotorArmed=false`、`SpeedPct=0`。
- 后续先验证支持证书校验的 ESP-AT 与 CA 配置，再进行物模型、HTTPS 网关、平板和大屏的联调。授权交接、断网停车、联锁及轮动待验收。

### 2026-12-29 物模型配置与 AT 指令复测

- 通过 IoTDA MCP 在 `SmartCockpit-MVP` 的 `SmartCockpit` 服务新增 `DriveControl` 和 `DriveOwner`、`DriveLeaseId`、`DriveBootEpoch`、`DriveGeneration`、`DriveSeq`。更新和重新读取均返回 HTTP 200，核对确认原有 21 项属性和 18 条命令完整保留。
- `DEMO-01` 使用同一 ST-Link V2 经 SWD 烧录临时探测镜像，COM7 为 115200 8N1。镜像位于 `1-STM32/build-drive-probe/mining_truck.hex`，SHA-256 为 `722274E94769DEA32FE708A5E3D9D137D389219405AD135F2C4991B42C6C9D4C`。镜像接入原 Wi-Fi 后逐条探测 AT 指令，保持动力锁定，未建立 MQTT 连接。
- AT 1.7.0.0 对 `AT+CIPSSLCCONF=2,0,0` 返回 `ERROR`，对 `AT+CIPSSLCCONF?` 和 `AT+CIPSSLCCONF=2` 返回 `OK`。随后 `CIPSSLCCN` 和 `CIPSSLCSNI` 的查询及设置均返回 `ERROR`。单参数指令被接受，主机名校验和 SNI 仍缺少所需指令支持。
- 已恢复并校验原 STM32 应用镜像，保留启动序号页。COM7 回读 `motor_armed=0`、`left=0 right=0`，IoTDA 设备恢复 `ONLINE`。待确认 ESP8266 实物型号及下载接口，更新模块后测试有效及无效的 CA 和主机名，再继续受控固件的 IoTDA 回执、影子回读和实车交接验收。

### 2026-12-29 ATKESP01 升级验证与回退

- 已通过现有 COM7 和 STM32 内存中的串口转接程序完成 AT 双向通信。战舰板的 PA4 控制模块复位，PA15 控制下载脚。ESP8266EX 实测 Flash 为 4 MiB，升级前完整读取并通过设备端校验。备份和测试镜像保存在本机忽略目录 `1-STM32/build-drive-probe/`。
- 测试镜像来自 Espressif ESP-AT 2.3.0.0 的 ESP-WROOM-02 发布包，调整 AT UART 为 GPIO1 TX / GPIO3 RX，使用 40 MHz Flash 时钟。设备端写入校验通过，COM7 回读 AT 2.3.0.0。模块未能加入原手机热点，车端 TLS 握手、错误 CA 和错误主机名的验证均未执行。
- 电脑使用 GlobalSign Root CA R3 验证了 IoTDA 服务器的证书链和主机名。服务器当时提供的叶证书到期于 2027-02-10 06:32:15 UTC，根证书到期于 2029-03-18 10:00:00 UTC。测试版 ESP-AT 发布包的 `sdkconfig` 未启用 `CONFIG_MBEDTLS_HAVE_TIME_DATE`，车端证书有效期检查尚未验收。
- 已写回并校验原 ESP 4 MiB 镜像。原 STM32 应用经复位恢复运行，COM7 心跳回读 `motor_armed=0`、`left=0 right=0`，同一 IoTDA 设备恢复 `ONLINE`，影子返回 `MotorArmed=false`、`SpeedPct=0`。本轮未下发动力命令。

### 2026-12-29 DEMO-01 控制权交接与轮动

- ATKESP01 重新烧录 ESP-AT 2.3.0.0。原手机热点实测是 2.4 GHz 开放网络。新版带旧配置中的非空密码返回 `+CWJAP:3`，配置空密码后取得 IPv4。模块对 IoTDA 8883 使用正确 CA 和主机名时握手成功，分别配置错误 CA 与错误主机名时均返回 `ERROR`。本次 ESP-AT 构建的车端证书有效期检查仍待补齐。
- 受控固件通过 ST-Link V2 经 SWD 烧录并校验，保留 Flash 尾页的启动序号。最终 HEX 为 `1-STM32/build-drive/mining_truck.hex`，SHA-256 为 `6C582F505C74EE23DF6479F9F24550A02A0DE50725B1B2D8C27244B9757CEFCB`。COM7 为 115200 8N1，回读 `cloud: IoTDA online, subscribed`。IoTDA live 返回 `ONLINE`，只读 `DriveControl(status)` 得到 `result_code=0`，回执与影子中的启动代号、撤销代号、序号、控制权、动力和联锁一致。COM9 是 CAN 适配器，本轮未发 CAN 帧。
- 本机孪生通过回环 HTTPS 服务提供 Vue 构建。P25T 安装带台架 CA 的 debug APK，通过 USB 转发访问同一孪生服务。车机成功登录现场驾驶员会话，显示停车锁定和双轮 0%。未登录返回 401，调度员冒充现场驾驶员请领以及第二调度员使用接管租约解锁均返回 403。
- 使用两种角色的 HTTPS 会话完成锁定状态下的请领、续约、请求、批准、交还、重新请领及续约超时。车端授权后仍保持动力锁定，交接前的停车锁定经即时影子确认。首轮实测暴露了接连的 IoTDA 往返和影子等待对续约的影响。修复后锁定状态的租约为 5000 ms，解锁后为 1500 ms，孪生可复用近期车端回执，用原 1500 ms 报文截止窗口发出下一条命令。运动看门狗仍为 500 ms。
- 两轮架空，现场人员可立即断电。通过驾控 HTTPS 接口发出现场驾驶员的 300 ms 前进脉冲和调度员接管后的 300 ms 倒车脉冲。IoTDA 回执分别为 `left=30 right=30` 和 `left=-30 right=-30`。现场分别确认双轮朝前转及倒转并各自停下。安全停车回执、影子和 COM7 均确认零输出及动力锁定。
- 倒车后的交还首次遇到车端租约到期并返回 409，随后安全停车成功。修复后让已解锁且零输出的租约自然到期，再以原持有者交还，接口按新回执和匹配影子返回 200，确认无持有者、动力锁定且输出为零。
- 联锁实测中，旧 IoTDA `CarEnable(true)` 返回设备拒绝。`ALARM` 撤销现场租约，回读联锁生效且双轮为零。旧 `IDLE` 和现场驾驶员解除联锁均被拒绝，安全员解除成功，最终停车锁定。CAN 动力旁路、实际断网和迟到报文仍需实板覆盖。
- 使用独立 Firefox 配置打开台架大屏。现场从 Vue 申请接管，P25T 批准，回执为 `owner=dispatcher`、`MotorArmed=false`、双轮 0%。之后大屏解锁并产生两次前进回执，下一笔运动失败后大屏安全停车成功。通过新版大屏界面交还控制权仍待复验。台架 CA 由专用浏览器配置加载，Windows 当前用户和系统根证书库均无台架 CA。
- 大屏查询车况和续约曾反复禁用按钮。使用模拟车端回包复现后，后台刷新期间保留按钮状态，接管操作等待当前查询结束并只提交一次。刷新与方向点击恰好重叠时，界面提示重新点击。Vue 测试和构建通过，新版静态资源已由台架 HTTPS 服务提供。

### 2026-12-29 控制权续约间隔复测

- 台架审计中的 209 次续约往返中位数为 0.950 秒，最长为 1.389 秒。控制权期限统一为 5 秒，Vue 和 Android 收到新版车端回执后按 1.25 秒间隔续约。车控报文的 1.5 秒有效窗口和双轮输出的 500 ms 看门狗各自独立。
- ST-Link V2 经 SWD 烧录并校验 `1-STM32/build-drive/mining_truck.hex`，SHA-256 为 `1211A37D041DAB64E1AC881B53E6FB819B94E2D50CAE1A3DB0C0A99A98C843B8`。P25T 已安装新版台架 APK，USB 转发仍使用 18443。孪生以 IoTDA live 模式恢复服务。
- 实车授权和解锁后，等待 1.8 秒再请求续约，STM32 确认同一持有者且双轮为 0%。停止续约后确认无持有者、动力锁定、双轮 0%。本次通过驾控接口验证时间窗口，现场大屏交还待复验。
