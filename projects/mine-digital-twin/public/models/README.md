# Blender 矿区模型

[Blender 工程](../../assets/blender/mine-haulage.blend)包含完整露天矿区、两台矿卡、装载输送线、卸料站与安全检查区。课程提交用的 [OBJ](../../assets/blender/mine-haulage.obj) 和 [MTL](../../assets/blender/mine-haulage.mtl) 放在同一个目录。

大屏启动时加载两个 Blender 导出资产。

- `mine-truck.glb` 包含独立的车轮、翻斗、尾门、矿石和灯具节点。两个调度车辆共享几何体，各自维护运动和灯光状态。
- `mine-site.glb` 包含采坑、矿堆、装卸设施和检查员。道路的封路颜色、动态路障、引导线和状态提示由大屏按调度数据绘制。

可在设置中填写自定义车辆 GLB 地址。车辆在 Blender 中沿 `-Y` 朝前，导出后沿 Three.js `+Z` 朝前，轮胎接地点位于 `y ≈ 0`。保留下列节点名可以接入对应联动。

- `wheel_1_left` 至 `wheel_3_right` 为绕局部 X 轴滚动的六个车轮。
- `dump_bed` 为后轴翻斗支点，子节点 `tailgate` 与 `ore_load` 分别控制尾门和车厢矿石。
- `lamp_left`、`lamp_right` 与 `beacon_lens` 为灯具网格。

