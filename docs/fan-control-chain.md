# 风扇控制链路

风扇使用 `EdgePolicy` 的 `auto_fan` 策略和 STM32 上报的 `FanPct` 属性。Android 车机和 Vue 大屏都可以切换自动风扇策略，风扇占空比仍以 STM32 的属性回读为准。

## 链路

1. Android 车机或 Vue 孪生大屏发送 `EdgePolicy{auto_headlight, auto_fan, speed_limit_pct}`。
2. IoTDA/MQTT 将命令送到 STM32，固件校验三项参数后更新边缘策略。
3. STM32 读取 DHT11 温度，按 30.0 °C 到 45.0 °C 的线性曲线计算 `FanPct`，低于 30.0 °C 为 0%，高于 45.0 °C 为 100%。
4. `FanPct` 进入 `HardwarePort::applyOutputs`，由 `FanPwm` 通过 PA0 的 TIM2_CH1 输出 PWM，PA6/PA7 保持风扇方向。
5. 固件通过 `SmartCockpit` 属性上报 `FanPct`，Android、Vue 和孪生服务显示这个回读值。

关闭 `auto_fan` 后，固件保持当前风扇占空比，不再跟随新的温度采样。重新开启时立即按当前有效温度计算一次。命令回执只代表设备接受策略，实际占空比要看后续 `FanPct` 属性上报。

## 验收

- Android 车机点“自动风扇关闭”，确认 `EdgePolicy` 回执为 `result_code=0`，温度变化后 `FanPct` 保持不变。
- Android 车机点“自动风扇开启”，确认下一次有效温度采样会更新 `FanPct`。
- Vue 大屏执行同样两项操作，确认控制结果和车队遥测里的 `FanPct` 来自同一辆车。
- STM32 宿主测试覆盖 30.0 °C、45.0 °C、区间插值和策略开关。实板验收需另外确认 PA0 PWM 占空比和风扇实际转速。
