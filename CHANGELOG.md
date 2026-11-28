# CyberWare 更新日志

本文件格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 1.1.0，版本号遵循 [SemVer](https://semver.org/lang/zh-CN/)。

> **收录口径**：只收录工作区 `.md` 文档能佐证的改动；文档没记的（尤其是 0.5.4-Beta 相对 0.5.3-Beta 的逐项改动）不编造，条目处标 `(待确认)`。日期同样只取文档里写了的，没有就留空。前缀 `(计划)` 表示文档里只是方案、当时尚未落地。

## [Unreleased] —— 1.21.1 / NeoForge 迁移中

### Added

- (计划) TacZ 枪械兼容：义体提供的伤害类加成（`all_damage` / `crit_chance` / `crit_damage` / `headshot_damage`）改由 TacZ 的 `EntityHurtByGunEvent.Pre` 结算，装了义体拿枪打人也吃得到加成（方案已定，未落地，待确认）。
- (计划) `armor` / `max_health` 改挂原版 Attribute 修饰符，不再需要碰 TacZ：装义体后的护甲和血量在任何伤害结算里都算数（未落地，待确认）。

### Changed

- 目标平台从「26.1.2 + Fabric」换成「1.21.1 + NeoForge 21.1.267」，Java 目标从 25 降到 21。
- 26.x 独有 API 全面改名：`Identifier.fromNamespaceAndPath` → `ResourceLocation.fromNamespaceAndPath`，`player.sendOverlayMessage` → `displayClientMessage`——否则 1.21.1 上直接编译不过。
- 护盾吸收伤害从 Mixin 改为 `LivingIncomingDamageEvent`（可以直接改写伤害量，护盾溢出扣血自然成立）；副作用是事件在 `hurt` 阶段就触发，无敌帧内挨打是否还扣盾可能与现在不同（待确认）。
- FOV 拉伸改走 `ComputeFovModifierEvent`，操作台界面注册改走 `RegisterMenuScreensEvent`：`ScreenRegistrar` 那 81 行反射可以删掉，「操作台永远打不开且不报错」的老坑随之消失。
- 圆角面板先退回贴图九宫格（`RoundPipelines.available = false`），SDF 着色器留到最后再上；时缓的后处理滤镜同理——没有它时斯安威斯坦只是没滤镜，不是不能用（待确认）。

### Removed

- (计划) 删掉 136 个 `assets/cyberware/items/*.json`：那是 1.21.4+ 的 item-definition 格式，1.21.1 根本不读；物品外观本来就靠 `models/item/` 的 137 个文件（已是 1.21.1 格式）。
- (计划) 删掉 Fabric 的两个入口壳子 `CyberwareFabric` / `CyberwareClientFabric`，初始化挪进 `@Mod` 类。

## [0.5.4-Beta]

> 日期文档未记载。依据：`cyberware-migrate.md` 记录源码快照 `5988714` 的版本号是 0.5.4-Beta；`待办盘点-20261030.md` 记录了该快照的提交说明「UI 真圆角：SDF 着色器管线 + Iris 残影兼容 + 护甲透明度校准」。文档没有比提交说明更细的记录，所以下面只到这一粒度。

### Changed

- 义体操作台的面板圆角改用 SDF 着色器真画，不再是贴图九宫格拉伸（着色器任何一步失败仍会退回贴图实现）。
- 残影与 Iris 光影做了兼容处理（提交说明原文「Iris 残影兼容」；具体修了什么文档未记，待确认）。
- 护甲半透明残影的颜色重新校准（提交说明原文「护甲透明度校准」；具体数值文档未记，待确认）。

## [0.5.3-Beta] - 2026-10-19

### Added

- 从 NeoForge 迁到 Fabric 加载器（MC 26.1.2），游戏里不再需要 NeoForge。
- 斯安威斯坦击杀音效：减速期间击杀敌人时在尸体位置播一次 `sandevistan_kill`，带字幕条目 `cyberware.subtitle.sandevistan_kill`。

### Changed

- 配置改到模组目录下的 `cyberware.properties`，不再需要 ForgeConfigAPIPort。
- 投射物减速退化成「tick 完把位移抹回去」：Fabric 没有取消实体 tick 的公开钩子，箭矢类会一顿一顿。
- 狂暴的伤害翻倍改成命中后补一次等额伤害，和「伤害乘 2」不完全等价。

### Fixed

- 启动被拒（手机里 Fabric Loader 是 0.19.3，模组却要求 0.19.5+）→ 依赖改回 `>=0.19.3`。
- 进游戏崩溃 `java.lang.NullPointerException: Block id not set`（26.1.2 起方块属性必须带 id）→ 注册前补 `ResourceKey` 与 `.setId(...)`；`Item.Properties` 同坑一并补上。

## [0.5.1-Beta] - 2026-10-01

### Added

- 击杀回 RAM：常态 +2、超频中 +4；只算敌人和中性生物，动物、村民、铁傀儡不回。

### Changed

- 基础 RAM 上限抬到 12（接入仓给得比 12 高才继续涨上限），基础恢复从 1.0 提到 4.0 / 分钟。
- 突触熔断改成 −24 HP + 凋零 IV 6 秒。
- 键位：X 短按扫描、X 长按（≥300ms）呼出快速破解轮盘，G 键取消；R 变成义体轮盘并多出「脑机超频」一项。

### Fixed

- 脑机超频一开启就在下一个 tick 自己结束，还连带进冷却（玩家看到「超频一闪」+「按了没反应」）。
- 破解轮盘在 RAM 不够时干脆不发请求，导致「用生命抵 2 点 RAM」永远触发不了；现在照样发，由服务端裁决。

## [0.5.0-Beta]

### Added

- 歧路司扫描：X 键让 20 格内生物发光 60 秒；没装歧路司义眼会被服务端拒绝（`NO_KIROSHI`）。
- 屏幕锁定框、上传进度条，以及 R 键快速破解轮盘（过热 / 短路 / 突触熔断 / 武器故障 / 系统重置）。

### Changed

- 破解数值落表：过热、短路换成 2077 的实测值；突触熔断、武器故障、系统重置仍为占位值（待确认）。

## [0.4.0-Beta]

### Added

- RAM 系统：义体提供 RAM 上限与恢复速度，每 20 刻推一次恢复；配套 RAM HUD。
- 脑机超频：时长 10/12/14/16/18/20 秒、冷却 60/55/50/45/40/35 秒；RAM 耗尽时开着超频就扣 2 点生命代偿（最低留 2 HP，不致死），没开超频则直接拒绝并回包；另加超频视觉特效。
- 五条快速破解的服务端效果（数值当时全是占位）。

### Changed

- 操作系统槽上限 1 → 2。

## [0.3.12-Beta]

### Added

- 手持义体按 V 激活：服务端按「已安装表」判定，不再只认主手物品。
- 安装 / 卸载 / 容量校验与查询 API；R 键义体轮盘。

### Fixed

- 换世界后时缓 / 狂暴状态残留（HUD 顶着几万秒、效果还在真生效）：状态改成按世界实例 + `WeakReference` 记账，客户端另加换世界清理。

## 素材来源

以下为本文件实际读过的文档（路径相对 `/sdcard/DSH`）：

- `projects/Mod/cyberware/README.md`
- `projects/Mod/cyberware/STEP3-CONTRACT.md`
- `projects/Mod/cyberware/STEP4-CONTRACT.md`
- `projects/Mod/cyberware/ACTIVATE-WIRING.md`
- `projects/Mod/cyberware/INSTALL-WIRING.md`
- `projects/Mod/cyberware/RADIAL-MENU.md`
- `projects/Mod/cyberware/WORLDSTATE-FIX.md`
- `projects/Mod/cyberware/RAM-SYSTEM-SPEC.md`
- `projects/Mod/cyberware/RAM-DATA-CONTRACT.md`
- `projects/Mod/cyberware/T24-SERVER-GAMEPLAY.md`
- `projects/Mod/cyberware/HACK-VALUES.md`
- `projects/Mod/cyberware/HACK-CLIENT.md`
- `projects/Mod/cyberware/VERIFY-050.md`
- `projects/Mod/cyberware/VERIFY-RAM.md`
- `projects/Mod/docs/cyberware/Cyberware-Fabric-迁移报告.md`
- `projects/Mod/docs/cyberware/Cyberware-Fabric-构建阻塞.md`
- `projects/Mod/docs/cyberware/Cyberware-技术情报.md`
- `projects/Mod/docs/cyberware/待办盘点-20261030.md`
- `knowledge/plans/MK-VI/cyberware-migrate.md`
- `knowledge/plans/MK-VI/tacz-compat.md`
- `knowledge/docs/MIXIN-CCE-ROOTCAUSE.md`
- `knowledge/memory/技术备忘.md`
- `.dsh/skills/cyberware-mod.md`
