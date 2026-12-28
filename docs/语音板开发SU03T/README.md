# SU-03T 语音板开发资料

本目录保存 SU-03T 语音板的本地资料、平台导出配置和后续可导入配置。

## 官方资料入口

- [SU-03T 开发包页面](https://help.aimachip.com/docs/offline_su03t/su_03t_kfb)
- [SU-03T 模块资料](https://help.aimachip.com/docs/offline_su03t/offline_su03t-1gbc6nf9ld6s8)
- [SU-03T 开发包下载页](https://help.aimachip.com/docs/offline_su03t/offline_su03t-1gbc6oj0b6e1l)
- [智能公元平台](https://www.smartpi.cn/)

## 本地资料

- `老师的项目的配置文件.json`
- `示例配置的导出/串口测试.json`
- `示例配置的导出/呼吸灯示例.json`
- `示例配置的导出/ADC.json`
- `示例配置的导出/irtest.json`
- `示例配置的导出/SU-03T控制继电器.json`
- `示例配置的导出/SU-03T配套教程——Pin脚测试.json`
- `网页界面.png`

## 已确认的业务开发模式

SU-03T 的开发模式是平台配置生成固件。

1. 在智能公元平台选择或创建 SU-03T 产品
2. 配置麦克风、距离识别、降噪、唤醒词和播报参数
3. 配置命令词、同义词、语音回复和触发类型
4. 配置 GPIO、PWM、UART 和默认电平
5. 为每个命令配置输出动作、变量赋值、串口发送或语音播报
6. 生成产品版本
7. 下载 SDK 或固件
8. 通过烧录器写入 SU-03T
9. 使用串口日志和实物动作验证

平台版本是配置的发布单位。修改已经发布的版本时，应继承为新版本，保留旧版本用于回滚和对比。

## 导出 JSON 结构

本地导出文件是 UTF-8 JSON。顶层包含产品信息和 `_ver_list` 版本列表。

```text
product export
├─ id
├─ p_name
├─ goods_id
├─ scene_id
├─ module_id
├─ p_language
├─ label
├─ _protocol_ids
├─ _protocol_
├─ goods_name
├─ _ver_list[]
├─ _export_product_
├─ _module_name_ = SU-03T
└─ _p_system_
```

版本对象包含以下配置区。

| 字段 | 作用 | 导出形态 |
| --- | --- | --- |
| `signal` | 麦克风和前端信号处理 | JSON 字符串 |
| `wakeup` | 唤醒词、拼音、灵敏度和唤醒回复 | JSON 字符串 |
| `cmd` | 命令词、动作名、触发类型和回复 | JSON 字符串 |
| `action_config` | 动作到 GPIO、PWM、UART、变量和播报的映射 | JSON 字符串 |
| `pin_config` | 引脚功能和电气参数 | JSON 字符串 |
| `var_config` | 变量名、类型、默认值和持久化标记 | JSON 字符串 |
| `custom_voice` | 发音人、音量、语速和亮度 | JSON 字符串 |
| `other_config` | 开机播报、退出时间和退出回复 | JSON 字符串 |
| `optimize_config` | 系统优化参数 | JSON 字符串 |
| `audio_config` | 自定义音频 | JSON 字符串 |
| `ext_config` | ASR、TTS、定时器和扩展平台配置 | JSON 字符串 |
| `mode` | 平台模式 | 数值 |
| `comm_config` | 通信配置 | 可能为空 |

注意，`wakeup`、`cmd`、`action_config`、`pin_config` 和其他配置区在顶层 JSON 中通常是字符串，字符串内部再次包含 JSON。生成器必须保持这一层编码形式，不能直接把数组写回字段。

## 命令和动作的关系

命令词定义用户说什么，动作配置定义设备做什么。

```text
cmd.cmdWord[].action
        ↓
action_config[].action
        ↓
ctrl_items[]
        ├─ pin_out
        ├─ var_set
        ├─ play
        └─ 其他平台动作
```

典型的 UART 控制动作使用 `pin_out`，函数为 `UART1_TX`，命令为 `send`，发送数据保存在 `params.data`。查询类动作可以使用 `uart_in` 触发，通过 `var_set` 把 STM32 返回的参数写入变量，再用 `play` 播报结果。

## 现有导出配置里的接口线索

- `UART1_TX` 配置为 115200、8 数据位、1 停止位、无校验
- `UART1_RX` 用于接收触发和参数回传
- `SW_CLK`、`SW_D` 保留为烧录功能
- `DEFAULT_LOG` 保留为日志输出
- GPIO、PWM 和 UART 动作都通过 `action_config` 统一描述
- 老师项目配置已经包含车灯、风扇、发动机、车门、空调、氛围模式和温湿度、亮度、速度查询等命令样例

上面是导出文件中已有的配置事实。实际接线和 UART 报文仍需以当前 SU-03T 实物、STM32 固件和串口抓包为准。

## 后续 JSON 生成策略

后续生成器应使用一个已验证的 SU-03T 导出文件作为基底，再根据一个人类可维护的配置描述修改以下区块。

- 产品名称和版本描述
- 唤醒词和语音回复
- 命令词、同义词、动作名和回复
- UART、GPIO、PWM 引脚配置
- UART 发送数据和接收参数
- 变量定义和查询播报
- 发音人、音量、语速和退出策略

生成器必须保留平台需要的顶层元数据和版本结构，并在写出前做以下检查。

- `_module_name_` 为 `SU-03T`
- 命令动作名在 `cmd.cmdWord` 和 `action_config` 中一致
- 引用的引脚存在且没有占用烧录口
- `UART1_TX` 和 `UART1_RX` 参数一致
- 变量名在动作配置中有定义
- 每个 UART 命令都有对应的 STM32 接收协议
- 输出文件通过 JSON 解析和结构检查

在首次通过平台导入验证前，不应把生成文件直接用于实物烧录。每个生成文件应记录基底文件、配置描述文件、生成时间和 SHA-256。

## 自定义启动语音

Issue #24 使用 `智慧矿卡启动语音.patch.json` 作为配置描述，将最新导出版本 `20261222003` 继承为 `20261228001`，并把 `other_config` 的开机播报设置为“欢迎使用智慧矿卡”。原始导出文件不改写，生成器会保留原有命令、引脚和通信配置。

在仓库根目录执行下面的命令生成可导入的完整配置文件：

```powershell
python -I tools/set_su03t_startup_voice.py `
  --base 'docs/语音板开发SU03T/老师的项目的配置文件.json' `
  --patch 'docs/语音板开发SU03T/智慧矿卡启动语音.patch.json' `
  --output "$env:TEMP/智慧矿卡启动语音配置.json"
```

生成器会检查模块型号、版本结构以及各配置区的嵌套 JSON。COM7 当前回读的是 STM32 心跳，COM9 没有语音板输出，本次未覆盖 SU-03T 实物烧录和听感验收。

## 关联 Issue

- [#18 SmartPi SU-03T 语音板配置、命令体系与 STM32 接入](https://github.com/IA3001/STM32/issues/18)
