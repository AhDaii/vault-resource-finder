# Vault Resource Finder (宝库资源查询助手)

[![CI](https://github.com/AhDaii/vault-resource-finder/actions/workflows/ci.yml/badge.svg)](https://github.com/AhDaii/vault-resource-finder/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/AhDaii/vault-resource-finder)](https://github.com/AhDaii/vault-resource-finder/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

面向 **Minecraft 1.18.2 / Forge 40.3.11 / Vault Hunters 3 (含 Remastered / 迪克猎人整合包)** 的**纯客户端**宝库资源查询与实时追踪 Mod。

运行时动态读取客户端 `config/the_vault/gen/` 配置与 `.nbt` 房间结构，无需硬编码数据表，随整合包配置更新自动生效。

## 核心功能

1. **三栏宝库资源查询**
   - 支持 **中文、全拼、拼音首字母（如 `bzh`、`zsk`）、多音字、`ü → v/u`、汉字拼音混输、英文 ID 与 `@模组`** 检索，并提供「全部 / 背包 / ★追踪」快捷筛选。
   - **宝库等级自动跟随**：在宝库外自动读取玩家当前宝库等级（`玩家 Lv.XX`），进入宝库后自动跟随本场宝库等级（`本宝库 Lv.XX`）并高亮当前宝库主题；仍支持点击 `-` / `+`（按住 Shift 每次 `±1`）临时预览其他等级，点击中间等级标签即可一键恢复自动跟随。
   - 按宝库主题直观展示 **遇到概率、平均产量/间、房间数量**，以及该宝库下具体哪些房间会出（`普通 / 挑战 / Omega / 原矿`），清晰标出房内保留/转化规则、开箱来源、挖掘掉落与高度范围。
   - **房间平面小地图**：按需解析 `.nbt` 结构，支持切换「俯视图(去顶)」与「侧切面图」，用粉点标出目标方块/占位符坐标与 `Y` 高度范围。

2. **独立「★ 追踪管理」Tab 页 & 宝库内实时房间指引**
   - 顶栏提供 **`资源查询`** 与 **`★ 追踪管理 (N/5)`** 双标签页，可集中管理最多 5 种追踪物品、调整 HUD 优先顺序（`↑/↓`）、一键跳转详情或移除，并集成指引面板 / 3D 标点 / 提示音 / 主世界预览 / 清空开关（配置自动保存在 `config/vaultresourcefinder_tracked.json`）。
   - **进入宝库自动简报**：读取当前宝库主题与等级，开局即告知追踪目标在本场宝库的遇到概率及重点房间类型。
   - **实时房间雷达 & 右侧精简 HUD**：利用区块调色板预筛选低开销扫描当前房间与周围相邻房间：
     - **当前房间发现目标**：播放提示音（可关）+ 顶部发现提示条 + 实时相对方向箭头（`↑ ↗ → ...`）、距离与上下高度差。
     - **隔壁房间发现目标**：HUD 直接提示如 `↗ 右前方隔壁房有 · 约46格`。
     - **开箱类与挖掘类物品**：自动反查对应宝库箱子（生命箱 / 镀金箱 / 华丽箱 / 木头箱 / 挖掘场沙堆等）或矿石方块并实时定位。
     - **可选 3D 房间内高亮框**：在当前房间为发现的目标绘制柔和 3D 线框，高处或遮挡位置一目了然。

3. **原版风格 JEI 软集成**
   - 在 JEI 中对着物品按 **`R`** 查看获取方式时，新增原版浅灰浮雕风格的 **「宝库哪里出」** 标签页，可直接跳转完整图鉴与小地图或一键追踪（未装 JEI 时自动跳过）。

## 快捷键与指令

- **`K`**（可在控制设置中自定义）：打开查询界面；在背包/箱子/祭坛/JEI 中**鼠标悬停物品按 `K`** 直接查询该物品。
- `/vrf` 或 `/vaultfinder` — 打开资源查询界面
- `/vrf tracked` 或 `/vrf manage` — 直接打开「★ 追踪管理」Tab 页
- `/vrf 孢子花` / `/vrf bzh` / `/vrf baozihua` — 直接搜索指定物品
- `/vrf track` — 追踪 / 取消追踪当前主手物品
- `/vrf untrack` — 清空所有追踪物品
- `/vrf hud` / `/vrf hud test` — 开关指引面板 / 开关主世界预览模式
- `/vrf marker` — 开关 3D 高亮标点
- `/vrf sound` — 开关进房发现提示音
- `/vrf reload` — 清空缓存并重新读取 `config/the_vault/gen`

## 安装

- 纯客户端 Mod（`displayTest="IGNORE_ALL_VERSION"`），联机服务器**无需**安装。
- 前往 [Releases](https://github.com/AhDaii/vault-resource-finder/releases) 下载 `vaultresourcefinder-1.18.2-*.jar` 并放入客户端 `mods/` 目录即可。

## 本地构建与测试

需要 **JDK 17**。

```bash
# 构建并打包（产物输出在 build/libs/）
./gradlew build

# 如需运行真实宝库配置全量解析测试，可指定本地 config/the_vault/gen 目录
./gradlew test -Dvrf.test.genDir="/path/to/config/the_vault/gen"
```

## License

[MIT](LICENSE)
