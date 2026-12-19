# 无始无终 (No-Start-No-End)

Minecraft **1.20.1** / Forge **47.4.23+** 规则级攻防对抗武器模组。

> 一把没有起点也没有终点的虚空之剑。持有者百害不侵，万物一触即碎，右键涤荡四方妖邪。

当前版本：**1.0.0-r39** · 成品：`wushiwuzhong-1.0.0-r39.jar` · 作者：AutoMods deepseek 1017、deepseek harness deepseek(1017、1214)、agy Gemini 4 Hydrogen

---

## 特性速览

| 能力 | 说明 |
| --- | --- |
| 持有即生效 | 剑只要在物品栏（含快捷栏、副手、护甲槽、鼠标拖着的物品）里就算「持有」，不必拿在主手 |
| 左键攻击 | 命中活物即将其血量归零并完成死亡结算；**绝不删除实体** |
| 左键秒破 | 持有剑时左键点任意方块立即破坏，无需工具与硬度；**方块本身零掉落物，战利品直接进背包** |
| 右键秒杀 | 手持剑右键：全存档（所有维度）所有非玩家实体处决并写入禁生成表；按住右键为 1.8 风格举剑格挡 |
| 百害不侵 | 伤害、死亡、火/箭/摔落/虚空等旁路、指令 `/kill` `/clear` `/ban` 类、缴械、耐久篡改全部免疫，并反弹处决攻击者 |
| 断根（清引用） | 左右键击杀目标后，通过 JavaAgent 已载入类清单 + `Unsafe` 静态根 BFS 摘掉第三方模组静态容器里对目标的引用 |
| 第三方死亡画面拦截 | 拦截可疑第三方死亡界面，清理其同包静态 GUI 状态并重变换 `Screen` 子类 |
| 虚空救援 | 坠入虚空自动救回：床/重生锚 → 维度传送门（末地落到**基座周围可行走方块**，下界找地狱门）→ 出生点 |
| 控制台 | 游戏内按 `K` 打开「无始无终 · 控制台」，所有开关即点即存：`config/wushiwuzhong.properties` |

---

## 安装与运行

1. 安装 Minecraft 1.20.1 与 Forge 47.4.23 或更高版本。
2. 把 `wushiwuzhong-1.0.0-r39.jar` 放进游戏目录的 `mods/`（客户端与服务端都需要放，客户端侧负责死亡界面/防御模式/HUD 拦截）。
3. 启动一次游戏后会自动生成配置 `config/wushiwuzhong.properties`，日志默认写到 `logs/wswz.log`。

运行环境说明：
- 需要 **Java 17**。
- jar 内附带的原生库（`MinHook.x64.dll`、`wswz_jvmti_lockdown.dll`、`wswz_native_guard.dll`）面向 **Windows x64**；JavaAgent / JVMTI / 原生库守护相关高级开关在其他系统上可能不完整，本体攻击、防御、挖掘与 Mixin 通道不依赖它们。
- 首次进入存档后，防御标记会保存到游戏目录的 `wushiwuzhong-defense-marks.txt`。
- 与同样深度改写原版字节码或自带 JavaAgent 的模组同装时，底层守护之间可能互相影响；遇到问题可在控制台关闭对应开关排查。

---

## 获取无始无终

- **创造模式**：独立的创造物品栏「无始无终」中直接拿取。
- **生存合成**：在工作台（3×3）里，**正中央放龙蛋**，外圈八格各放一样材料，位置和顺序不限：

  | 下界合金剑 | 下界合金镐 | 末影水晶 |
  | --- | --- | --- |
  | 不死图腾 | **龙蛋** | 海洋之心 |
  | 下界之星 | 龙息 | 书与笔 |

- **配方解锁**：进度「拾星之人」——获得下界之星即解锁配方书中的配方，并在工作台里可一键摆料。
- **进度「起点？终点？」**：获得无始无终之剑后达成挑战进度。

---

## 操作与玩法

### 左键攻击：真实血量归零（Zero Health）

- 持有剑时左键点中活物，目标血量被多通道压到 0：原版伤害、改血链（按字段名 + 全数值槽扫描）、读侧字节码钩子、同步数据拦截齐上，锁血 / 死亡否决 / 多阶段 / 自带独立血条的模组 Boss 也会被打到 0 血并失去行动能力。
- **铁律：左键只负责血量归零，绝不包含任何实体移除逻辑**。目标留在世界上，能走原版死亡流程就走完并正常掉落战利品；走不通就带着 0 血留在原地。
- 范围横扫：以目标为中心 2 格内的其他活物一并处决（`attack.sweep`）。
- 追查补刀：被处决目标进入追查名单，每刻继续压血阻止回血自愈，直到真正死亡或追查超时（`attack.cycle`）。
- 强力处决：处决后做结构性清理与空实体顶替，防止幽灵实体残留（`attack.force`）。
- 耐久与属性：剑永不耗损、不显示耐久条、丢不出去、无附魔光效；工具提示自写 `+nonentity伤害 / No End攻击速度`，实际能力由代码每刻赋予。

### 左键挖掘：全方块秒破，掉落直入背包（r39 重构）

- 持有剑时左键点中**任意方块**立即破坏，没有挖掘进度条，不看硬度与工具要求：基岩、命令方块、屏障、结构方块、刷怪笼等原版不可破坏方块照破。
- **被破坏的方块不产生任何掉落物实体**：战利品直接写进玩家背包。
  - 掉落按原版战利品表 + 主手工具计算（精准采集、时运等附魔照常生效）；基岩、命令方块这类没有战利品表的方块直接给方块本体。
  - 容器内容物一并入包：箱子、木桶、漏斗、熔炉、发射器、投掷器、酿造台、雕纹书架等所有 `Container`；潜影盒保留内容物随盒入包；自动唱片机、营火/灵魂营火、讲台里的物品会先取出再清空方块实体，避免原版移除方块时把它们弹成掉落物。
  - 背包放不下时不会掉一地：剩余部分进入该玩家的待收队列，每刻自动往背包补，腾出位置就到手。
  - 移除方块使用 `Level#destroyBlock(pos, false, player, 512)`，只保留音效、粒子和方块更新。
- 说明：由方块更新导致的**相邻依附方块**（例如挖掉墙下方块后火把失去支撑）仍按原版方式跌落成掉落物，可正常拾取。

### 右键功能：全维秒杀（Void Purge）+ 格挡

- **手持剑右键**：遍历全部维度的真实实体列表，秒杀所有非玩家实体，并把实体类型记入黑名单 / 禁生成表，之后同类实体尝试重新生成时会被拒绝；`attack.force` 开启时再补一轮结构性清理与空实体顶替。
- 处决链：原版伤害 → 多路改血锁 0 → 真实移除 → 摘除实体表/区块持久存储引用 → 运行时类空壳与类/包封禁，并清理击杀目标在第三方静态容器里的引用（见「断根」）。
- **右键按住**：保持 1.8 版本的举剑格挡架势（第一人称与第三人称姿势），不附带多余音效、粒子或附魔特效。
- **潜行 + 右键**：只关闭「防御模式」，不会触发清屏。

### 持有者防护：百害不侵（Absolute Guard）

- **伤害免疫**：取消 `LivingAttackEvent` / `LivingHurtEvent` / `LivingDamageEvent`，并在 Mixin 层于 `hurt` / `actuallyHurt` 头部短路；护甲、附魔、真伤、穿甲、锁血模组的旁路一并覆盖。
- **免死**：取消 `LivingDeathEvent`，每刻把血量、`deathTime`、`hurtTime`、红屏等状态顶回正常；被其他模组直接 `setRemoved` 也会在服务器刻巡检时恢复。唯一例外：其他模组的事件推着玩家走剧情时放行的 `/kill`。
- **旁路免疫**：每刻清除着火、箭矢插身、摔落距离、冰冻、虚空伤害；掉入虚空触发虚空救援。
- **反弹处决**：伤害持剑者的生物会被反向处决（`defend.reflect`）。
- **指令防护**：拦截针对持有者的 `/ban` `/ban-ip` `/kick` `/clear` `/kill` `/damage` `/item` `/data` 以及常见隔空翻背包指令；背包菜单层另有一道防护（`guard.commands`）。
- **OP 封印**：持剑自动获得满级 OP，且权限等级无法被指令降级（`guard.op`）。
- **防缴械 / 防篡改**：剑被缴械或丢弃时自动回填到第 0 格；耐久被指令写值或写成 `null` 会被修回 0；剑不能丢出（`antidisarm.enabled`、`intercept.item_damage`）。
- **客户端防护**：死亡界面不出现；疑似第三方死亡界面被拦截并断根（`intercept.third_party_death`）；低血量红屏隐藏；受保护玩家每刻巡检 GUI，防止被注入死亡界面。
- **防御模式**：`潜行 + 左键` 开启、`潜行 + 右键` 关闭 —— 隐藏全部 HUD、拦截一切 GUI，只留纯 3D 世界视图。仅在 `defend.active` 开启且有防御资格时生效。

### 持有者增益

只要剑在物品栏中，每刻自动赋予：
- 移动速度 **+50%**（属性修饰符而非药水效果）；
- 攻击速度拉满，攻击冷却条恒满、无冷却；
- 免疫一切负面药水效果（含指令给予的），仅放行「不祥之兆」以保证袭击流程；
- 饱食度与饱和度锁定满格、消耗值清零，怎么跑跳都不掉；
- 无限时长、无粒子、无 HUD 图标的常驻夜视。

### 虚空救援

持有剑的玩家掉到世界底（`minBuildHeight - 2` 以下）时，按优先级寻找落脚点并传送，同时播放末影人传送音效并提示「[无始无终] 虚空不容此身，已送返安全之地。」：

1. 玩家已设置的床 / 已激活的重生锚；
2. 所在维度的传送门：
   - **末地（r39 重构）**：原版返回传送门（末地基座）周围**可以让玩家行走的方块上方**（玩家脚部位置）。定位基座：已激活时由末地传送门方块求中心；传送门方块被敲掉时按 4 格基岩中心柱 + 四周墙上火把识别。在基座水平半径 16 格、相对基座顶面垂直 ±12 格范围内逐格搜索：
     - 不落在**末地基座本身**（半径 3.5 格占地圆盘内的基座、基岩、末地传送门方块都排除）；
     - 不以空气作为落脚方块：脚下必须是非空气、非流体、碰撞箱非空、顶面完整结实的方块（如末地石），且脚与头两格无碰撞、无流体；
     - 由近及远、优先基座同层（评分 `dx² + dz² + |dy| × 8`）；极端情况基座周围一格可站地面都没有时，才在基座外侧 6 格铺 5×5 黑曜石平台兜底。
   - **下界**：寻找最近的地狱门并落在其上方；
3. 主世界出生点或玩家重生点；出生点被恶意破坏时在别的区块重新生成一个并写回世界出生点。

### 断根（清引用）

- 左右键击杀实体后，调用 `logic.sever.SeverEngine.trySever`：主动从世界实体表摘除目标引用，再通过移动端/服务端共用的 JavaAgent（`Instrumentation.getAllLoadedClasses`）列出所有已载入类，用 `Unsafe.staticFieldBase / staticFieldOffset` 读取静态字段，对第三方模组的静态容器（`ArrayList` 的 `elementData` / `size`、`HashMap` 的 `table` / `size` 等）做静态根 BFS，摘掉其中对已死目标的引用，防止模组数据里残留实体导致复活或幽灵实体。
- 开关（默认值）：
  - `attack.root_sever`（true）：左右键击杀后断根；
  - `attack.root_sever_remove_entity`（false）：断根后额外把目标从世界实体表移除（左键默认不移除以保持「左键不摘除」语义）；
  - `attack.root_sever_only_survives`（false）：仅当目标血量仍 > 0 时才断根。
- 断根日志走模组日志通道，出现异常时按岗位节流输出，不会影响主流程。

### 第三方死亡画面拦截与断根

- `ClientProtection` 在打开界面、每刻巡检、Mixin 三层拦截：在受保护状态下，原版 `DeathScreen` 及名字/状态疑似死亡界面的第三方 `Screen` 都会被取消，并把界面拖回游戏内。
- 取消之前先调用 `ClientDeathScreenSever.severEnemyGui`：
  - 从可疑界面的包名取得其模组包前缀（第三方包、排除原版与框架包）；
  - 取出所有同包已载入类，用 `Unsafe` 清理其中静态的 `ArrayList` / `HashMap` 等 GUI 状态容器（置空元素、`size` 归零并换新容器）；
  - 对可修改的 `Screen` 子类执行 `retransformClasses`，按包去重避免重复处理；
  - 输出 `死亡画面断根：package=...` 日志。
- 防御模式开启时，额外拦截一切界面打开（ESC 菜单、背包、第三方 GUI）。

---

## 控制台与配置

- 游戏内按 **`K`**（可在「控制 → 按键绑定 → 无始无终」中改键）打开「无始无终 · 控制台」。
- 左侧分类：攻击、改血、移除、防御、拦截、指令与权限、防缴械、反拦截与自愈、JavaAgent、底层、日志；右侧点击布尔项立即切换并写盘，文本项在底部编辑后回车保存。
- 底部按钮：**清除黑名单**（清空实体类型黑名单与追查标记）、**重载配置**、**保存并关闭**。
- 配置文件：`config/wushiwuzhong.properties`（UTF-8），与面板共用同一份文件；直接用文本编辑器修改后重启或点「重载配置」生效。

主要开关（括号内为默认值）：

| 分类 | 键 | 说明 |
| --- | --- | --- |
| 攻击 | `attack.left_click`（true） | 左键秒杀 |
| 攻击 | `attack.sweep`（true） | 左键范围横扫（目标周围 2 格） |
| 攻击 | `attack.right_click`（true） | 右键秒杀全维度非玩家实体并写入禁生成表 |
| 攻击 | `attack.force`（true） | 强力处决：结构性移除 + 空实体顶替 |
| 攻击 | `attack.cycle`（true） | 循环处决：追查名单每刻补刀 |
| 攻击 | `attack.root_sever`（true） | 断根（清引用） |
| 攻击 | `attack.root_sever_remove_entity`（false） | 断根后额外移除目标 |
| 攻击 | `attack.root_sever_only_survives`（false） | 仅在目标血量仍 > 0 时断根 |
| 攻击 | `blacklist.enabled`（true） | 禁生成黑名单 |
| 改血 | `health.rewrite`（true） / `health.sweep`（true） | 改血链加强 / 全数值字段暴力归零 |
| 移除 | `remove.hostile_purge`（true） | 右键清除当前维度敌对生物 |
| 防御 | `defend.active`（true） / `defend.reflect`（true） | 持剑不死 / 反弹处决攻击者 |
| 拦截 | `intercept.third_party_death`（true） / `intercept.item_damage`（true） | 拦截第三方死亡画面 / 拦截耐久篡改 |
| 指令与权限 | `guard.commands`（true） / `guard.op`（true） | 指令防护 / 持剑 OP 封印 |
| 防缴械 | `antidisarm.enabled`（true） | 剑被缴械/丢弃时回填第 0 格 |
| 反拦截与自愈 | `selfheal.antiintercept.enabled`（true） | Mixin 与事件双通道互检 |
| 日志 | `日志文件`（true） / `详细日志`（false） / `日志文件路径`（`logs/wswz.log`） | 日志文件开关与路径 |

**JavaAgent 与底层守护**（`backend-agent` / `backend-core` 分组，默认开启，可在面板逐项关闭）：
- JavaAgent：总开关、挂载方式（auto/jna/nativeagent/loadagent0/vm/enqueue/impl）、挂载超时、线程清理、代理参数审计、拦截关闭进程、独立巡检、循环守卫、服务表守卫、拦截第三方 ClassFileTransformer、空壳/全返回/清空/模型兜底、反射与 Unsafe 拦截、字节码 API 剥除、数据包守卫、文件 IO 守卫、FML 兜底、线程与线程调度剥除、静态块兜底、事件闸门、栏位保护、自愈、注入抹除等。
- 底层：总开关、JVMTI 锁定/模式（all/safe）/隐藏栈帧/能力探测拦截/拦截注入/拒绝 GetEnv/监控间隔、ModLauncher 服务表拦截 1–8、原生库加载与路径拦截、`LdrLoadDll` 拦截、原生库 SHA-256 黑名单、注入入口拦截、GDI 防御（off/glfw_pass/force）、低级钩子、热 API 钩子、原生守护线程及其优先级/隐藏/周期。
- 完整清单与说明见控制台或首次生成的配置文件。

---

## 项目结构

```
src/main/java/cn/blockForge/wushiwuzhong/
├── WushiwuzhongMod.java      主入口（注册物品、配方、创造栏）
├── item/                     无始无终之剑（耐久封死、右键触发、格挡姿势、悬浮说明）
├── registry/                 ModItems / ModRecipes / ModTabs / ModTier
├── recipe/                   自建工作台配方（中心龙蛋 + 外圈八样）
├── logic/                    核心逻辑
│   ├── AttackHandler / AttackSuite       左键处决与追查补刀
│   ├── RightClickAttack / VoidPurge      右键全维秒杀与抹除链
│   ├── BlockDevourer                     全方块秒破 + 掉落直入背包（r39）
│   ├── VoidRescue                        虚空救援与末地返回点（r39）
│   ├── ProtectionHandler / HighPriority  持剑不死与伤害拦截
│   ├── AbilityHandler / SwordHolder      持有判定与常驻增益
│   ├── CommandGuard / InventoryGuard / ExitBlocker / AntiDisarm / DurabilityGuard
│   ├── HealthRewrite / ForceDeath / VoidMark / DoomBook / EntityTable / VoidRetransformer
├── sever/                    断根系统（SeverEngine、SeverScan、SeverSurgery、StaticContainerIsolator 等）
├── discovery/                LoadedClassProvider：从 JavaAgent 取得已载入类清单
├── config/                   WswzConfig：控制台配置存储
├── client/                   控制台界面（按 K）、死亡界面屏蔽、第三方死亡画面断根、格挡渲染
├── defense/                  客户端防御状态、防御模式、护盾
├── mixin/                    两份 Mixin 配置（wushiwuzhong.mixins.json、wushiwuzhong_guard.mixins.json）
├── agent/                    JavaAgent（自挂载、字节码改写、JVMTI 锁定、原生守护等）
├── boot/                     进程级点火器、启动配置与日志
└── service/                  ModLauncher 服务提供者（ITransformationService / ImmediateWindowProvider）
```

- 详细开发与演进记录参见 [PLAN.md](PLAN.md)。

---

## 构建

环境要求：**JDK 17**、Gradle 8.x（ForgeGradle `[6.0, 6.2)`）、首次构建需能访问 Forge Maven / Maven Central / Sponge 仓库（之后可离线）。

```bash
# Windows
gradlew.bat build
# Linux / macOS
./gradlew build
```

- 产物：`build/libs/wushiwuzhong-<版本>.jar`（当前为 `wushiwuzhong-1.0.0-r39.jar`）。
- 仓库内的 `gradle.properties` 预设了作者本机的 JDK 17 路径（`org.gradle.java.home` 与 `org.gradle.java.installations.paths`）；在其它机器上构建前，请改成自己的 JDK 17 路径或删掉这两行。
- 若 wrapper 不可用，可直接用本机 Gradle 8.8 执行 `gradle build`（依赖已缓存时可加 `--offline`）。
- 中文或含空格的工程路径可能导致 ForgeGradle 的 AccessTransformer / mappings 读取失败，建议放在纯 ASCII 路径下构建。
- 仓库只跟踪源码与构建配置（见 `.gitignore`），构建产物位于 `build/`，可直接发布到 Releases。

---

## 当前版本与最近更新

### 1.0.0-r39（当前）
- **挖掘逻辑完全重构**：新增 `BlockDevourer`，持有无始无终时左键点任意方块立即破坏；被破坏的方块零掉落物、战利品直接进背包，容器/潜影盒/唱片机/营火/讲台内容物一并入包，背包满时进入待收队列自动补发。
- **末地虚空返回点重构**：`VoidRescue` 不再固定传送到末地 (0, 64, 0)，改为落在末地基座周围（不含基座本身）的可让玩家行走的方块上方（不含空气/流体）；同步修正 `ProtectionHandler` 中旧的通用虚空拉回阈值会抢在救援逻辑之前触发的问题。

### 1.0.0-r37 / r38
- 引入**断根（清引用）**系统（`sever/` 包移植自 star_sword）：左右键击杀后清理第三方静态容器对目标的引用；客户端拦截第三方死亡画面并做静态 GUI 状态断根。
- 修复左键首刀无伤害且目标 AI 短暂僵住的问题（处决窗口晚于伤害结算挂载、`deathTime` 仅在首次击杀时归零）；修复持有者移速极慢、生存模式卡空中的问题（客户端每刻清零速度/姿态改为按需恢复）。

### 更早版本
- r36：右键逻辑重写为全维度秒杀 + 禁生成表；移除 Echoes 联动物品与旧右键清除链。
- r23–r35：多通道改血、泛型独立血槽定位、持久存储硬删、控制台配置面板、JavaAgent 早期自挂载、各种免伤/免死/防缴械防护逐步成型。

---

## 外部参考与致谢

开发与迭代过程中参考、借鉴并逆向分析了社区中多款神器与对战模组的底层实现：

1. **经典神器**
   - **砧板之刃·神 (Manaita Plus Legacy)**：实体注册表清理思路与多层数据项清零。
   - **寰宇支配之剑 (More Avaritia)**：持续补刀队列与穿甲真伤模型。
   - **旧版永爱之刃 (Forever Love)**：每 tick 状态重置与客户端死亡界面压制。
2. **现代对战模组**
   - **Fantasy Ending (mhzy)**：`actuallyHurt` 旁路真伤管线、继承树 ASM 改写与 `SynchedEntityData.set` 头部禁疗。
   - **EchoesOFLegendRebuild (回响物语重构)**：泛型反射血槽定位、区块段持久存储反向枚举、通用结构化判据、右键全维秒杀原型。https://github.com/gihuben/EchoesOFLegendRebuild
   - **ArcaneVortex**：NativeAgent 架构、UUID 封禁表与读端污染策略。
   - **Minecraft-MS-Mod-Doc (MS 圈实体防御规范)**：对象状态层、注册表成员关系层、读写拦截层的三层正交架构。
   - **SilentLoveSwordTrial (寂灭爱之刃试炼 / Seraphina)**：`klass_ptr` 原地换头术、`PreciseFieldBackTrackManager` 全局字段回溯、死亡坐标毒化与准入过滤。
   - **star_sword**：断根（清引用）引擎原型（`sever/` 包）。https://github.com/jkoyli/star_sword_mod

---

## 许可

`mods.toml` 中声明为 **All Rights Reserved**。
这边对我已经反编译的模组作者谢罪
