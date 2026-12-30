# MK-01 六轮矿卡

[打开 Blender 工程](MK-01.blend) · [网页建模源码](../src/fleet/truck.mjs)

![MK-01 车身和货斗](MK-01.png)

使用 Blender 4.3.2 保存并验证。工程取自提交 21278ee 的黄色 01 号车，包含 89 个网格和 20 种材质。开放矿区、矿卡孪生和独立演示默认加载 [MK-01.glb](MK-01.glb)，加载失败时回退到原来的程序模型。

在大纲视图展开 MK01，选中同名集合里的空物体以调整整组。直接选中网格并按 Tab 可编辑顶点，悬停在部件上按 L 可选取相连的几何体。

| 对象 | 操作 |
| --- | --- |
| DumpPivot | 按 R、Y，输入 35 并回车举斗，两侧液压杆跟随。按 Alt+R 复位 |
| Ore | 关闭集合的视口和渲染可见性可展示空斗 |
| CabDoor_L / CabDoor_R | 分别绕 Z 轴旋转，保留车门铰链 |
| Axle_0 至 Axle_5 | 绕 Y 轴滚动，各轮独立编辑 |
| Cab / Chassis / Engine | 分别编辑驾驶室、底盘和动力舱 |
| MineYellow | 修改共享材质可统一更换车漆 |

按 F12 使用内置相机与灯光渲染。矿石随货斗一起转动，工程未设置散落模拟。

## 更新网页模型

在 Blender 中修改并保存 MK-01.blend，保持货斗放平、车门关闭。保留 MK01 集合、关节名称和材质名称。模型中的车号与反光条共用 Markings 材质，导出脚本按位置去除固定车号，网页按车辆重新生成。若调整车牌位置，同步修改导出筛选条件和 blender.mjs 中的数字位置。

在 3-Vue 目录运行以下命令，或用本机 Blender 可执行文件路径替换 blender。

```powershell
blender -b models/MK-01.blend --python-exit-code 1 -P models/export_glb.py
npm test
npm run build
```

导出只写入 MK-01.glb，不修改源工程。提交时将两个模型文件一起更新。仅运行网页无需安装 Blender。
