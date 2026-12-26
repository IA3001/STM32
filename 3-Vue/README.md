# 第一课 · 显示矿卡温湿度

在 `3-Vue/` 运行以下命令，然后打开终端显示的地址。

```sh
npm ci
npm run dev
```

点「切换样例」。设备 ID 保持为 `demo-truck-01`，温度从 `23.4 °C` 变为 `24.1 °C`，湿度和采样时间也随样例变化。再点一次切回第一条。这个页面使用本地样例，启动只需要 Node.js 和 npm。

## 按这个顺序读代码

1. [src/telemetry.ts](src/telemetry.ts) 定义一条读数有哪些字段，再写两条已知的样例。温度用摄氏度，湿度用百分数，采样时间用带 UTC 标记的字符串。
2. [src/App.vue](src/App.vue) 用 `ref` 保存当前下标，用 `computed` 从样例取出当前读数。按钮修改下标，模板里 `{{ reading.temperatureC }}` 跟着显示新值。
3. [src/main.ts](src/main.ts) 调用 Vue 的 `createApp`，把页面挂到 [index.html](index.html) 的 `#app`。这部分由 `create-vue` 生成。

## 动手练习

在第二条样例里把 `temperatureC` 改成 `26.5`。保存后刷新，检查第一条还是 `23.4 °C`，再切换到第二条，检查显示 `26.5 °C`。然后把值临时写成字符串 `'26.5'`，运行 `npm run type-check` 看类型错误。改回数字，运行 `npm run build`，确认类型检查和生产构建都通过。

将来接入真实车况时，服务端负责查询设备影子，页面从自己的接口接收读数并更新状态。先用同一辆车的两次真实上报复做这次练习的检查。
