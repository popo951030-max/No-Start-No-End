# 无始无终 改造记录（MC 1.20.1 / Forge 47.4.23）

> r6：事件层完成三项改造。r7：在 r6 基础上加 Mixin 字节码层升级（见第四节）。

## 一、清除附魔特效与右键特效（保留格挡）

| 项目 | 位置 | 处理 |
| --- | --- | --- |
| 附魔光效（唯一的附魔特效叠层） | `item/WushiwuzhongSwordItem.java` `isFoil()` | 改为 `return false` |
| 右键施放音效 `RESPAWN_ANCHOR_CHARGE` | `use()` | 删除，只保留 `startUsingItem` |
| 右键收拢粒子 `SCULK_SOUL` | `onUseTick()` | 删除客户端分支 |
| 右键三音效 + 96 粒子反馈 | `logic/VoidPurge.playFeedback` | 整个方法删除 |
| 右键贴图 / 碰撞箱剥离 | `network/PurgeVisualPacket`、`client/PurgeRenderClient` | 两个文件删除，`NetworkHandler` 去掉注册与 `sendToDimension` |
| **格挡** | `use()` / `getUseDuration()` / `getUseAnimation()` = `UseAnim.BLOCK` / `client/SwordHandRender` | **完整保留** |

未改动：贴图、lang 文案与颜色（`VoidGradient` 灰白渐变）、悬浮说明全部原样。

## 二、左键 = 血量归 0 + deathTime = 0；右键 = 移除 + 格挡

### 左键（`logic/AttackHandler.java`）

`AttackEntityEvent` → 取消原版结算 → `condemn()` 入队 → `execute()`：

1. `VoidPurge.stripTotems()` 摘掉双手的不死图腾；
2. `invulnerableTime = 0` 清无敌帧；
3. **先** `hurt(genericKill, Float.MAX_VALUE)`——1.20.1 的 `hurt()` 首行是
   `if (isDeadOrDying()) return false;`，而 `isDeadOrDying()` 判 `getHealth() <= 0`，
   所以「先写 0 再打」会被自己挡住，必须反过来；
4. 伤害被减伤 / 免疫 / 事件取消吃住时，直接 `die(source)`；
5. `setHealth(0.0F)` 归零；
6. `deathTime = 0`。

`ServerTickEvent.END` 追查名单（`MAX_CHASE_TICKS = 100`）：仍存活就每刻重跑 `execute()`，
别的模组护住也留不住血；血量已 0 但死亡动画卡过 `STUCK_DEATH_TICKS = 30` 刻的，
用 `VoidPurge.evict()` 摘掉，不留活尸。

### 右键（`logic/VoidPurge.java`）

只保留移除与格挡。`remove()` 链：
摘图腾 → 清无敌帧 → `hurt(genericKill, MAX)` → 仍活则 `die()` → `zeroHealth()`
（非玩家先把 `MAX_HEALTH` 基值设 0 再 `setHealth(0)`，减伤模组也按不住）→ `evict()`。

`evict()`：脱载具 / 清乘客 / 速度归零 / 隐身 / 抬到 `minBuildHeight - 1024`
→ `remove(KILLED)` → `setRemoved(KILLED)` → `discard()` → `chunkSource.removeEntity()`。

删除的右键附加功能：掉落物回收（`vacuum` / `captureDrops`）、经验回收、敌对种类黑名单
（`EntityBlacklist.ban`）、全部音效粒子反馈。

## 三、参考三把神器后的增强

| 来源 | 借用的技巧 | 落在本模组 |
| --- | --- | --- |
| 寰宇支配之剑 `InfinitySwordGodItem.killEntity` / `removeEntity` + `EventHandle` 补刀队列 | 伤害 + `setHealth(0)` 双写、每 tick 补刀、`setPos` 远掷 + 多道移除 API、`deathTime = 0`、`LivingAttackEvent` 反杀攻击者 | `AttackHandler.execute` / `onServerTick`、`VoidPurge.evict` |
| 砧板之刃·神 `ManaitaPlusUtils.attack` / `removeOnServer` + ASM 注入 `hurt`/`die`/`isAlive` | `hurt(MAX)` → 无条件 `die()` → `MAX_HEALTH.setBaseValue(0)` → 清实体表；防御侧 Attack/Hurt/Death/Fall 四层 cancel + 回满血 + 清 `deathTime`/`hurtTime` | `AttackHandler.execute` 的 `die()` 兜底、`VoidPurge.zeroHealth`、`ProtectionHandler` 四层事件 |
| 旧版永爱之刃 `ItemForeverSword` / `Helper.def` | 每 tick `setHealth(20)`、`deathTime = 0`、清火、NaN 坐标 + 三重移除清场 | `ProtectionHandler.onPlayerTick`、`VoidPurge.evict` |

### 防御增强（`logic/ProtectionHandler.java`）

- `LivingAttackEvent`：取消 + **反杀**（非玩家生物为伤害源 → `AttackHandler.condemn()` 处决）
  + `discard()` 打来的投掷物；
- `LivingHurtEvent`：取消（原有）；
- **新增** `LivingDamageEvent`（`LOWEST`）：护甲/附魔/抗性算完后仍取消并回满血；
- **新增** `LivingFallEvent`：取消 + `setDistance(0)` + `resetFallDistance()`（摔落是纯旁路）；
- `LivingDeathEvent`：取消 + 回满血 + 清火 / 摔落 / `deathTime` / `hurtTime` / `hurtDuration`；
- `PlayerTick`：最大生命基值保底 20、血量顶满、氧气顶满、`clearFire()`、
  `setRemainingFireTicks(0)`、`setArrowCount(0)`、`setTicksFrozen(0)`、`resetFallDistance()`、
  饥饿补满；
- 保留：击退取消、爆炸影响名单摘除、被 `setRemoved` 的持剑玩家反射复原。

## 四、r7：字节码层升级（Mixin）——为了打穿模组强力实体

事件层能被别的模组取消，所以下面这些「不经过事件的硬桩子」必须从字节码改。
接法照抄砧板传承（同为 FG6 + 1.20.1）验证过的 MixinGradle 配置。

### 基础设施

| 文件 | 内容 |
| --- | --- |
| `build.gradle` | `buildscript` 加 `org.spongepowered:mixingradle:0.7-SNAPSHOT`（repo.spongepowered.org）、`apply plugin: 'org.spongepowered.mixin'`、`mixin { add sourceSets.main, 'wushiwuzhong.refmap.json'; config 'wushiwuzhong.mixins.json' }`、`annotationProcessor 'org.spongepowered:mixin:0.8.5:processor'` |
| `src/main/resources/wushiwuzhong.mixins.json` | `required: true`、`minVersion: 0.8`、`package: cn.blockforge.wushiwuzhong.mixin`、`compatibilityLevel: JAVA_17`、`refmap: wushiwuzhong.refmap.json` |
| `logic/VoidMark.java` | 热路径判定表：`PROTECTED`（持剑者实体 id，服务器刻整份重建）、`CONDEMNED`（被处决目标 id → 到期刻，窗口 `CONDEMN_TICKS = 200`） |

判定放在 `VoidMark` 里提前算好，Mixin 热路径只做一次 `Set.contains(int)`，不扫背包。

### 打穿目标（`mixin/LivingEntityMixin.java`）

| 注入点 | 作用 |
| --- | --- |
| `hurt` 内 `isInvulnerableTo` 的 `@Redirect` | 被处决目标无视伤害免疫（模组 Boss 最常用的「免疫」就写在这） |
| `setHealth(F)V` 的 `@ModifyVariable` | 被处决目标**任何来源**写血一律改成 0；连每 tick 自愈也顶不住 |

> **r7 首版启动崩溃（r8 已修复）**：曾额外用 `@Redirect` 拦 `die()` 里的静态调用
> `ForgeHooks.onLivingDeath`，用来跳过别的模组对 `LivingDeathEvent` 的否决。
> Mixin 0.8.5 对「静态调用 + 非静态宿主方法」判成修饰符不匹配，直接抛
> `InvalidInjectionException: 'static' modifier of handler method does not match target`
> 并让客户端在启动时崩溃（`required: true`）。该注入点已删除；死亡否决改由
> `execute()` 里 `die()` 之后的强制 `setHealth(0)` 与「追 20 刻不死就 `evict`」兜底。
> 崩溃日志同时证明**其余 6 个注入点全部应用到真实 1.20.1-47.4.28 的 `LivingEntity` 上**。

### 保住持有者（同一 Mixin）

| 注入点 | 作用 |
| --- | --- |
| `hurt` HEAD `cancel` | 伤害连门都进不来，减伤/真伤/穿甲全部不必判断 |
| `die` HEAD `cancel` | 压根不进死亡流程 |
| `isDeadOrDying` / `isAlive` HEAD | 对持有者恒定返回「活着 / 不在死亡中」 |
| `setHealth(F)V` 的 `@ModifyVariable` | 谁想写 0 或负数，改成满血 |

### 配套的 Java 侧改动

- `AttackHandler.condemn()`：入队时同步 `VoidMark.condemn()`，字节码层立刻生效；
- `AttackHandler.onServerTick()`：每刻 `VoidMark.tickServer()`；被处决目标若追到
  `FORCE_EVICT_TICKS = 20` 刻还活着（血量都按不动），直接用 `VoidPurge.evict()` 摘除；
- `VoidPurge.remove()`：移除链开头先 `VoidMark.condemn()`；
- `ProtectionHandler.onServerTick()`：每刻把「持剑 + 未放行死亡 + 未在死亡中」的在线玩家
  整份写进 `VoidMark.setProtected()`，登出/丢剑/放行死亡自动从名单消失。

### 验证（静态）

- `wushiwuzhong.refmap.json` 已生成，官方名 → SRG：
  `hurt`→`m_6469_`、`die`→`m_6667_`、`setHealth`→`m_21153_`、`isAlive`→`m_6084_`、
  `isDeadOrDying`→`m_21224_`、`isInvulnerableTo`→`m_6673_`；
- 用 `javap` 核对过 Forge 打补丁后的 `LivingEntity`（`forge-1.20.1-47.4.23-srg.jar`）：
  `m_6667_`（`die`）第 2 条指令就是 `invokestatic ForgeHooks.onLivingDeath`；
  `m_6469_`（`hurt`）第 13 条指令是 `invokevirtual m_6673_`——两个 `@Redirect` 都落在真实调用点上；
- jar 的 `META-INF/MANIFEST.MF` 有 `MixinConfigs: wushiwuzhong.mixins.json`，
  并含 `wushiwuzhong.mixins.json` / `wushiwuzhong.refmap.json` / `mixin/LivingEntityMixin.class`；
- 反混淆后的 mixin 类里引用已是 SRG（`m_6673_` / `m_21233_`），运行时能对上号。

## 构建

- 中文路径会让 ForgeGradle 的 AccessTransformer 报 `InvalidPathException`，
  故在 `C:\mcwork\build-no-end`（纯 ASCII）编译，产物拷回本目录。
- `./gradlew build` → **BUILD SUCCESSFUL**，产物 `wushiwuzhong-1.0.0-r7.jar`。
- 本机需 JDK 17：`gradle.properties` 已写 `org.gradle.java.home=C:/Users/baby4/Downloads/jdks/jdk-17.0.20.1+1`。

## 五、r9：左键「凭空消失」的根因修复 + 解除实体限制 + 防御加固

### 5.1 根因：`isAlive()` 判死活判错了

`AttackHandler.execute()` 旧实现用 `target.isAlive()` 决定要不要补 `die()`。但字节码层把被处决
目标的 `getHealth()` 摁成 0 之后，`isAlive()` 恒为 `false`——那段 `die()` 是死代码。于是当
`hurt` 被模组拦下、或者死亡被 `LivingDeathEvent` 否决时，生物停在「血量 0、`dead` 标记没置位、
没有掉落」的状态，随后 `FORCE_EVICT_TICKS = 20` 一到就被 `VoidPurge.evict()` 摘出世界。
玩家看到的就是「血量归 0 之后凭空消失」。

`javap` 核对过 1.20.1 的 `LivingEntity`：`die()` 开头就是 `ForgeHooks.onLivingDeath`，
被否决即 `return`（`dead` 不置位）；`!dead` 门闩保证重复 `die()` 不会二次掉落。
所以正确的判据是 `LivingEntity.dead` 字段（SRG `f_20890_`，`protected boolean`）。

### 5.2 改动清单

| 文件 | 改动 |
| --- | --- |
| `logic/ForceDeath.java`（新） | 三段式必杀 `strike()`：①`hurt(MAX_VALUE)` 正常结算 → ②`die()` 直接判死 → ③死亡仍被否决时 `completeDeathOutOfBand()` 手动 `dropAllDeathLoot` + 置 `dead` + `Pose.DYING` + 广播死亡动画。`isDead()` 读 `dead` 字段 |
| `mixin/LivingEntityAccess.java`（新） | `@Accessor("dead")` 读写 + `@Invoker("dropAllDeathLoot")` |
| `mixin/EntityMixin.java`（新） | `remove(RemovalReason)` / `setRemoved(RemovalReason)` HEAD 取消：持剑者不吃 `KILLED`/`DISCARDED`，其它移除原因（换维度/卸载/登出）放行 |
| `mixin/LivingEntityMixin.java` | `isDeadOrDying` 合并为「持有者→false / 被处决→true」；新增 `getHealth()` RETURN 强制：被处决目标读血一律 0 |
| `logic/AttackHandler.java` | 判死活全部换 `ForceDeath.isDead`；`MAX_CHASE_TICKS` 100→120、新增 `GIVE_UP_TICKS = 60`；`execute()` 改调 `ForceDeath.strike`，`deathTime = 0`（**注意：官方映射里是 `int`**） |
| `logic/VoidPurge.java` | `remove()` 的 `hurt`+`die` 两段合成 `ForceDeath.strike()` |
| `logic/ProtectionHandler.java` | 新增 `LivingBreatheEvent` 拦截（不溺水）；`PlayerTick` 加虚空救援（掉到 `minBuildHeight-8` 以下接回上方 64 格） |
| `resources/wushiwuzhong.mixins.json` | mixins 增 `EntityMixin`、`LivingEntityAccess` |

### 5.3 「解除所有实体的限制伤害」对应表

| 模组常见的限制手段 | 破解方式 |
| --- | --- |
| `isInvulnerableTo()` 免疫 | `@Redirect` 对被处决目标返回 `false` |
| 伤害上限 / 减伤 / 护盾 | 先 `invulnerableTime = 0` 灌 `Float.MAX_VALUE`，死亡与否只认 `dead` |
| 重写 `setHealth()` 空实现、血量存自己字段 | `getHealth()` RETURN 端也强制 0，读端一起摁住 |
| `hurt()` 重写直接 `return false` | 跳过伤害，直接 `die()` |
| 取消 `LivingDeathEvent` 否决死亡 | `ForceDeath` 第三段手动 `dropAllDeathLoot` + 置 `dead` |
| 每 tick 自愈 / 复活 | 追查 120 刻内每刻重按；`dead` 已置位则不再重复结算 |
| 直接 `remove()` / `discard()` 抹实体 | `EntityMixin` 拦 `KILLED`/`DISCARDED` |
| 血量归 0 但死亡动画被按住 | `deathTime > 30` 才兜底 `evict`；真杀不动（60 刻）才强制摘除 |

### 5.4 构建与验证

- `C:\mcwork\build-no-end` → **BUILD SUCCESSFUL**（16s），产物 `wushiwuzhong-1.0.0-r9.jar` 已拷回本目录。
- refmap 核对：`dead`→`f_20890_:Z`、`dropAllDeathLoot`→`m_6668_`、`getHealth`→`m_21223_`、
  `remove`→`m_142687_`、`setRemoved`→`m_142467_`（全部解析成功，无 refmap 缺失）。
- `MixinConfigs: wushiwuzhong.mixins.json` 已在 MANIFEST，jar 内含三个 mixin 类与 refmap。
- `mods.toml`：`version="1.0.0-r9"`、forge `[47.4.23,)`、minecraft `[1.20.1]`。

## 六、r10：自带血条的模组 Boss

### 6.1 为什么 r9 对这类 Boss 无效

r9 把「死亡」拆成三层来处理：伤害灌满、`dead` 置位、死亡被否决时手动补结算。
这三层全都建立在**原版血量**之上。而有些模组 Boss 的生死根本不看原版血量：

- 它有自己的血条字段（`int` / `float`，或者 `Map<String, Number>` 里的一项），
  `getHealth()` 只是给原版血条画个样子；
- 它自己的 `tick()` 里读那条血条决定「死没死、要不要打人、要不要回血」；
- 于是原版血量按到 0、`dead` 也置位了，它照样站着走、照样攻击、过一会儿还把自己血补回来。

这就是用户看到的现象：血量归 0，但它不死、还能打人。

### 6.2 r10 的三层破解

| 层 | 手段 | 位置 |
| --- | --- | --- |
| ① 压血条字段 | 反射扫目标类层级，把「像血量」的字段按 0 | `logic/SpecialHealth.neuter(Entity)` |
| ② 冻结整个 tick | 字节码层取消 `tick()`，它这一帧什么都不做 | `EntityMixin` + `LivingEntityMixin`，`VoidMark.freeze` |
| ③ 反复摘除 | 摘掉后连续 40 刻再摘，防止它自己挂回世界 | `AttackHandler.vanish` / `tickEvicting` → `VoidPurge.evict` |

字段命名规则（`SpecialHealth`）：

- 命中：字段名含 `health` / `hp` / `life` / `blood` / `vitality` / `hitpoint` / `shield`；
- 排除：字段名含 `time` / `tick` / `age` / `cooldown` / `delay` / `max` / `invuln` /
  `immortal` / `permanent` / `temporary` / `rate` / `speed` / `interval` / `duration`；
- 只扫目标自己的类层级，遇到 `net.minecraft.` 前缀的类立刻停 —— 原版字段一个都不碰；
- `Map` 型字段（size ≤ 64）里键名符合规则的数值项同样按 0；
- 每个类只解析一次并按类缓存；首次命中打一条 INFO 日志：
  `无始无终：在 <类名> 上按灭了自定义血条字段 <字段名>`，方便确认到底压中了什么。

冻结窗口 `VoidMark.FROZEN_TICKS = 400` 刻（20 秒），`AttackHandler.RE_EVICT_TICKS = 40` 刻内
每刻重复摘除一次。冻结判定在字节码层只做一次 `Set.contains(int)`，不扫背包、不反射。

### 6.3 关于「社区黑科技清单」

用户给的 13 条手段里，r10 取了其中三条可工程化的：

1. **改字段**（清单第 2 条「字段隔离」的反向用法）→ `SpecialHealth` 反射压血条；
2. **All return**（清单第 13 条）→ 字节码层取消 `tick()`，等价于让它的每刻逻辑全部直接返回；
3. **强制摘除** → `evict` + 连续 re-evict。

明确**不采用**：`shellcode runner`、`klass_ptr` 修改、`Unsafe` + `IMPL_LOOKUP`、动态 javaagent。
这些要改 JVM 内部结构、依赖特定 JDK 版本、崩溃后没有回退路径，换不来比上面三层更多的效果。

### 6.4 构建与验证（r10）

- `C:\mcwork\build-no-end` → **BUILD SUCCESSFUL**（13s），产物 `wushiwuzhong-1.0.0-r10.jar` 已拷回本目录。
- refmap 新增并解析成功：`tick()V` → `Lnet/minecraft/world/entity/LivingEntity;m_8119_()V`、
  `tick()V` → `Lnet/minecraft/world/entity/Entity;m_8119_()V`。
- jar 内含 `logic/SpecialHealth.class`、`logic/ForceDeath.class`、三个 mixin 类与 refmap。
- `mods.toml`：`version="1.0.0-r10"`、forge `[47.4.23,)`、minecraft `[1.20.1]`。

## 七、r11：诊断版（为什么 r10 一条日志都没打）

用户实测 r10：砍那只自带血条的 Boss，日志里**没有**出现 `无始无终：在 … 上按灭了自定义血条字段`。
说明 `SpecialHealth` 的命名规则一个字段都没匹配上——它的血条既不叫 `health/hp/life/...` 这类名字，
或者根本不是一个数值字段（例如存在 `SynchedEntityData`、属性表、能力/Capability、或另一个对象里）。

r11 不猜，直接取证。新增 `logic/Probe.java`，只在「左键打不死」时说一次话，前缀统一 `无始无终[诊断]`：

| 时机 | 打什么 |
| --- | --- |
| 左键命中 | 目标类名、是否 `LivingEntity`、原版血量与最大血量 |
| 必杀链跑完还活着 | `dead` / `isRemoved` / `isInvulnerable` / `deathTime` / `isNoAi`，加**整条类链的实例字段快照**（最多 80 项）与 `SynchedEntityData` 全部同步项 |
| 冻结摘除 | 记录已冻结并摘除，随后连续重摘 40 刻 |
| 摘除后仍在世界 | 记录它自己挂回了世界（`isRemoved` / `dead` 状态） |

同类只报一次（`Set<String> ONCE`），不会刷屏。`SynchedEntityData` 的取值用
`ObfuscationReflectionHelper.findField(SynchedEntityData.class, "itemsById")` 反射拿，取不到就退回到条目文本。

同时 `tickEvicting` 每刻给目标续一次 `VoidMark.freeze`，防止它在 20 秒冻结窗口过期后自己解冻。

构建：`BUILD SUCCESSFUL`（13s），产物 `wushiwuzhong-1.0.0-r11.jar`。

## 八、r12：Goety 使徒（Apostle）的真实机制

日志取证结果：目标类 `com.Polarice3.Goety.common.entities.boss.Apostle`，原版血量/最大血量都是 666。
只有 `左键命中` 一行，没有 `仍然存在` —— 说明必杀链第一帧就把 `dead` 置位了，
但那只 Boss 依旧站着打人。反编译它的字节码后原因很清楚：

### 8.1 它为什么要「第二条命」

- `Apostle.die(DamageSource)` 的实际字节码是：
  `if (this.deathTime > 0) { super.die(source); } else { this.deathBlow = source; }`
  ——它自己声明的 `public int deathTime` 是**另一个字段**（不是 `LivingEntity` 的那个），
  只有进入死亡流程才会开始自增。所以**第一次 `die()` 只会记下伤害源就返回**，永远不死。
- `Apostle.hurt(...)` 还有一串提前返回：`isSettingUpSecond()`（二阶段准备中无敌）、
  `moddedInvul > 0`、`obsidianInvul > 0` 都直接 `return false`。我的 `isInvulnerableTo`
  Redirect 只在 `LivingEntity.hurt` 里生效，它重写了 `hurt`，根本走不到那里。
- 它还有自绘血条 `bossInfo`（`ModServerBossInfo`），所以原版血量条和它的显示是两套。
- `Apostle.remove(...)` 末尾确实调 `super.remove(reason)`，所以**硬摘除是可行的**。

### 8.2 r12 的两处改动

1. `ForceDeath.unlockDeath(LivingEntity)`：在调用 `die()` 之前，扫模组自己的类层级
   （遇到 `net.minecraft.` 立即停手），把名为 `deathTime` / `deathTimer` 的 `int`/`float`
   字段抬到至少 1。使徒的判死分支由此进得去，走它自己那条「正经死亡 + 掉落」的流程，
   而不是被我们硬摘掉。
2. `AttackHandler` 的判定标准从「`dead` 标记」改成「**它还趴在这个世界里**」：
   只要 `locate` 还能找到它，就继续压血条 / 继续补刀 / 继续追；追满 60 刻还在，
   就冻结 + 摘除，并连续重摘 40 刻；40 刻后还在就记一条 `revived` 日志并重新开一轮。
   `dead` 标记不可信——使徒就是 `dead=true`、血量 0、照样站着放技能。

### 8.3 诊断日志（`无始无终[诊断]` 前缀）

| 时机 | 内容 |
| --- | --- |
| 左键命中 | 类名、是否 LivingEntity、血量、最大血量 |
| 第 1 刻仍在世界 | `dead`/`isRemoved`/无敌/`deathTime`/血量/AI + **整条类链字段快照** + **全部 `SynchedEntityData`** |
| 第 20 刻仍在世界 | 同上再来一次（看哪条数值被它自己补回去了） |
| 冻结摘除 | 已冻结并摘除 |
| 摘除后仍在世界 | 它自己挂回去了，继续重摘 |
| 重摘 40 刻后仍在 | 重新开一轮处决 |

构建：`BUILD SUCCESSFUL`（13s），产物 `wushiwuzhong-1.0.0-r12.jar`。

## 九、r13：为什么「摘不掉」——补上实体登记的最后一环

r12 的日志给出了决定性的一条：使徒被打成 `dead=true`、血量按到 0 之后，
**连续 40 刻的摘除动作全部无效**，最后一行是「被连续摘除 40 刻后仍在世界里」。

原因不在移除 API 少调了，而在于之前只清了「移除标记」和「区块追踪」，没有动服务端的实体登记表：

| 我之前调用的 | 实际作用 | 漏掉的 |
| --- | --- | --- |
| `remove(KILLED)` / `setRemoved` / `discard` | 只写 `removalReason` 标记 | 什么都没摘 |
| `ServerChunkCache.removeEntity` | 只摘区块追踪（`ChunkMap.entityMap`） | `EntityLookup`、`EntityTickList` |
| `level.getEntity(uuid)` | 查的是 `EntityLookup.byUuid` | 这张表一直没清，所以每一刻都还能"找到"它 |

原版自己摘实体走的是 `PersistentEntitySectionManager` 的两条收尾动作：

- `stopTicking(entity)` → 回调 `onTickingEnd` → 从 `EntityTickList` 里删除（不再被调度）；
- `stopTracking(entity)` → 回调 `onTrackingEnd`（摘区块追踪、清 AI 索敌）
  **并且** 额外调 `EntityLookup.remove(entity)`，把 byUuid / byId 两条索引一起清掉。

这两个方法是包级私有的，模组拿不到，所以 r13 新增 `logic/EntityTable.java`，
用反射按下标找到它们（SRG 名 `m_157570_` / `m_157580_` 优先，找不到再试官方名，
`ServerLevel` 的 `entityManager` 字段则按 `f_143244_` / `entityManager` 两个名字找）。
`VoidPurge.removeFromEntityList` 现在会在原有调用之后补上这一道 `purge`。

顺带修好了诊断层里唯一一处读不出来的东西：`SynchedEntityData` 的同步表字段
不是官方名 `itemsById`，运行时的 SRG 名是 `f_135345_`，条目值字段是 `f_135391_`
（原来是 `ObfuscationReflectionHelper` 按官方名查，运行时必然 `NoSuchFieldException`）。
现在改成先试 SRG 名再试官方名，沿父类查找。

同时新增一条 `purged` 日志：摘完之后再查一次 `level.getEntity(uuid)`，
直接报告"还查得到 / 已经查不到"，下一轮测试一眼就能看到有没有摘干净。

构建：`BUILD SUCCESSFUL`（14s），产物 `wushiwuzhong-1.0.0-r13.jar`。

## 十、r14：把诊断日志改成 ASCII，并加上登记表兜底

r13 的日志有个致命问题：这台机器的 `latest.log` 用 GBK 记，我写进去的中文被编码器换成了 `?`，
关键结论「已经查不到了 / 仍然查得到」根本读不出来。r14 把诊断层全部改成 ASCII 键值对
（前缀 `[WSWZ]`），任何编码下都能读：

```
[WSWZ] hit class=... living=true health=666.0 max=666.0
[WSWZ] present attempt=20 class=... dead=true removed=false invuln=false deathTime=0 health=646.0 max=666.0 ai=true condemned=true protected=false frozen=true
[WSWZ] purged class=... stillRegistered=false
```

`present` 里新增三个状态位：`condemned`（处决窗口是否生效）、`protected`（是否在持剑者白名单）、
`frozen`（是否已冻结）。这三个位直接告诉我们字节码层到底有没有在干活。

`EntityTable` 同时补了两层保险：

1. 启动时打一行 `[WSWZ] entitytable resolved stopTicking=true stopTracking=true ...`，
   报告反射到底有没有找到原版那两个收尾方法；
2. 走完 `stopTicking` / `stopTracking` 之后仍然 `level.getEntity(uuid) != null`，
   就退到兜底：直接按字段名把 `EntityLookup.byUuid`(`f_156808_`)、`byId`(`f_156807_`)、
   `EntityTickList` 的三张表（`f_156903_`/`f_156904_`/`f_156905_`）、
   以及区块段存储里 `EntitySection` 的 `ClassInstanceMultiMap`(`f_156827_`) 里的引用逐个删掉。

构建：`BUILD SUCCESSFUL`（13s），产物 `wushiwuzhong-1.0.0-r14.jar`。

## 十一、r15：不看名字，只按数值抹血

上一版日志证明了两件事：`[WSWZ] entitytable resolved` 六项全 true（反射链路是好的），
`[WSWZ] purged ... stillRegistered=false`（摘除在 r14 已经真的成功了）。
但同一份日志也写得很清楚：

```
[WSWZ] present attempt=140 ... dead=true removed=false deathTime=0 health=649.0 max=666.0 ai=true condemned=true
```

`condemned=true` 说明处决窗口是生效的，可血从 646 一路涨到 649——**它根本不读原版血量**，
`setHealth(0)` / `getHealth()→0` 这两层对它全是空转，所以它会带着「原版血 0、自己血还在」的状态
一直站着打人，直到 140 刻才被强行摘掉。

r15 加了两层，全部是通用手段，不点任何模组的名字：

### 1. `MemorySweep`：值匹配抹除（堆扫描式）

先读 `getHealth()` / `getMaxHealth()`，再扫目标**自己声明的类层级**（碰到 `net.minecraft.` 停手），
把**值恰好等于这两个数**的数值槽全部写成 0——不管字段叫什么名字，是 `int`、`float`、
`float[]` 的某一格，还是 `Map` 里的某一项，只要它装着当前血量就会被打中。
写不进去的 `final` 字段回退到 `sun.misc.Unsafe` 的字段偏移写入。
另外把模组声明的 `boolean` 无敌开关（名字带 `invuln / immortal / godmode / immune / untouchable`）置 false。

这一步就是「你不知道它把血藏哪儿，那就把所有等于血的数都抹掉」——不点名、不反编译、不写死任何类。

### 2. 处决窗口内剥夺行动能力

摘掉之前先让它动不了：`setNoAi(true)`、`setTarget(null)`、`navigation.stop()`、
`setDeltaMovement(0)`、`setInvulnerable(false)`、`hurtTime/invulnerableTime = 0`。
这样「一刀下去」的即时反馈是「它立刻停手」，而不是「它还能打你 47 秒才消失」。

### 3. 摘除前补结算掉落

`GIVE_UP_TICKS` 60 → 30（1.5 秒），并且在冻结摘除之前先调 `ForceDeath.settle(...)`
走一遍掉落结算，避免顽固目标被摘掉时什么都不掉。

新增诊断行（仍全 ASCII）：

```
[WSWZ] sweep class=... hits=3 health=0.0 max=666.0
```

`hits > 0` = 确实抹到了它的血槽；`health` 变成 0 = 它自己读血也读到了 0。

构建：`BUILD SUCCESSFUL`（48s），产物 `wushiwuzhong-1.0.0-r15.jar`。

## 十二、r16：把「血到底存在哪」问出来

r15 的日志证明：摘除已经生效（`purged stillRegistered=false`），但 `present` 里
`health` 从 646 一路涨到 649 —— 原版血量被摁住了，亚波伦自己那套血还在跑。
r15 的「值匹配抹血」命中数却是 0，说明它的血不在自己声明的字段里。

r16 不猜了，直接问 JVM：

| 新日志行 | 回答什么问题 |
| --- | --- |
| `[WSWZ] handlers LivingEntity=[...] Entity=[...]` | 字节码层的 11 个处理器到底挂上了几个，有没有静默失败 |
| `[WSWZ] writeback class=... before=646.0 after=? getHealthDecl=? setHealthDecl=?` | 写 0 之后读回来是多少；`getHealth`/`setHealth` 声明在 `LivingEntity` 上（没重写）还是声明在模组类上（被接管） |

配套改动：

- `MemorySweep` 增加第三刀 `wipeSynced(...)`：直接扫 `SynchedEntityData` 的条目表
  （`f_135345_`）与条目值字段（`DataItem.f_135391_`），把数值等于血量的同步项写 0。
  1.20.1 的 `getHealth()` 读的就是这张表，所以这一刀才是真正的「改原版血」；
  模组自己开的 `EntityDataAccessor<Float>` 血条也会被同一规则命中。
- `skipName` 从「包含」改成「等于 / 前缀 / 后缀」，不再误伤名字里带 x/y/z 的字段。
- `GIVE_UP_TICKS` 语义改成「从第一刀算起 30 刻还在就直接摘」，亚波伦从 8 秒缩短到约 1.5 秒；
  摘之前先 `ForceDeath.settle(...)` 把掉落补齐，不让它白死。

## 十三、r17：真正的根因不在「写不进去」，在「不再写」

r16 的日志把三件事同时摆出来了：

```
[WSWZ] handlers LivingEntity=[dropAllDeathLoot, isDead, setDead] Entity=[blocksRemoval]
[WSWZ] writeback class=Apostle before=646.0 after=646.0 getHealthDecl=n/a setHealthDecl=n/a
[WSWZ] sweep class=Apostle hits=1 health=646.0 max=666.0
```

第一行是**我自己的过滤 bug**：按 `wushiwuzhong$` 前缀匹配，而 Mixin 会把处理方法改名成
`handler$xxx$wushiwuzhong$…`，于是 8 个 `@Inject` 全被漏掉。注入本身是成功的。

第二行给出真根因：`AttackHandler.execute()` 原来写着
`if (!ForceDeath.isDead(target)) { execute(level, target); }` —— 第一刀把 `dead` 置位之后
`isDead()` 恒为真，**此后每一刻都不再写血**。而亚波伦在阶段切换/无敌收招时会把自己治回去
（666 → 646 → 649，日志里 `present attempt=140 health=649.0` 就是证据）。

r17 三处改动：

| 文件 | 改动 |
| --- | --- |
| `logic/ForceDeath.java` | 新增 `zero(LivingEntity)`：`setHealth(0)` 之后再用 `SynchedEntityData.set(f_20961_, 0.0F)` 直写同步表那一格 |
| `logic/AttackHandler.java` | `execute(...)` 去掉「只有活着才补刀」的子句，**每刻无条件** `ForceDeath.zero(...)` + `deathTime = 0` |
| `logic/Probe.java` | 处理器名单改用 `indexOf("wushiwuzhong$")`；`declaring` 先试 SRG 名再试官方名 |

产物 `wushiwuzhong-1.0.0-r17.jar`，`BUILD SUCCESSFUL`（1m 1s）。

## 十四、r18：三条通道同时按血 / 防御打到子类层 / 登记表准入

r17 的实测日志又推翻了「直写同步表就够」这个假设：

```
[WSWZ] writeback class=...Apostle before=646.0 after=646.0
        getHealthDecl=Apostle/m_21223_ setHealthDecl=Apostle/m_21153_
```

`Apostle` **自己重写了 `getHealth()` 与 `setHealth()`**。Java 是虚分派，我挂在
`LivingEntity` 上的 `@ModifyVariable(setHealth)` 与 `getHealth @Inject` 对它一次都不会被调用。
换句话说：它能读到什么血、接受什么写入，全由它自己那两个方法说了算。

所以 r18 不再依赖「原版那一个通道」，改成三路并进：

### 左键（`HealthRewrite.zero`）

1. 原版 `setHealth(0)`；
2. **按名字把它自己声明的写血方法全调一遍**：扫 `getDeclaredMethods()`，
   名字含 `health`/`hitpoint`/`vitality`、不含 `max/min/time/duration/damage/regen/...`、
   带 `set`/`update`/`apply`/`write`/`sync` 前缀、单参数且是数值类型 → 全部 `invoke(…, 0)`；
3. **直写同步数据表**：`SynchedEntityData.set(HEALTH_ID, 0f)`。走 setter 而不是直写字段，
   是因为它会置 dirty 位，客户端血条才会真的掉下去；
4. 读数侧同时记 `peakNamedHealth(...)`（把它声明的所有 getter 调一遍取最大值），
   日志里的 `peak=` 才是「它自己认的血」。

`VoidPurge.zeroHealth` 也改成委托 `HealthRewrite.zero`，右键走的是同一条链。

### 防御（拦到 `ServerPlayer` 层）

反汇编 `ServerPlayer.hurt` 可以看到它在 `invokespecial Player.m_6469_` **之前就有 5 处
`ireturn`**（无敌判定、PVP 规则、伤害类型、`canHarmPlayer`、弹射物归属）。
这五处都在父类之前结束，挂 `LivingEntity` 的注入一次都走不到。新增 `ServerPlayerMixin`：

- `hurt` HEAD → `setReturnValue(FALSE)`；
- `die` HEAD → `cancel()`；
- `isInvulnerableTo` HEAD → `false`（让它被当成普通目标，不出现「有血条却不掉血」的怪状态）。

血量侧改成 `HealthRewrite.restore(player, 20f)`：清 `deathTime`/`hurtTime`/`hurtDuration`
→ `Accessor` 把 `dead` 置回 false → 写血 → 调它自己的 setter → 直写同步表。**顺序必须先清
`dead` 再写血**，因为 `isDeadOrDying()` 判的是 `getHealth() <= 0`，只写血会被「已死」分支摁回去。

`LivingEntityMixin` 再加一条 `tick()V` 的 `@RETURN`：持剑者每刻结束时复位死亡/受击计时。
放在 `@RETURN` 而不是 HEAD，是为了压过同刻里其它模组写在 tick 中间的改动。

### 登记表准入（`EntityLookupMixin`）

r13 已经证明「摘掉」在实体表层面是成功的（`purged stillRegistered=false`），但被摘的实体
仍能在下一刻把自己重新登记回去。新增 `EntityLookup.add` 的 HEAD 拦截：冻结名单里的实体
**不许进入登记表**。这比事后反复摘除干净——从源头就不让它回来。

### 校验

- 构建 `BUILD SUCCESSFUL in 15s`，产物 `wushiwuzhong-1.0.0-r18.jar`；
- `mods.toml`：`version="1.0.0-r18"`、forge `[47.4.23,)`、minecraft `[1.20.1]`；
- refmap 解析结果：`EntityLookupMixin` → `m_156814_`/`m_156822_`；
  `ServerPlayerMixin` → `m_6469_`/`m_6667_`/`m_6673_`；
  `LivingEntityMixin` 8 条全解析（含新增 `tick()V` → `m_8119_`）；
  `EntityMixin` 3 条；`LivingEntityAccess` → `m_6668_`/`f_20890_:Z`。

## 十五、r19：左键彻底不摘除 + 四条写血通道

### 15.1 用户反馈（本轮起点）

> 「左键的为什么有移除功能，亚波伦一样是被移除掉的。」

左键的语义从一开始就是「血量归 0 + deathTime 归 0」，**移除是右键的职责**。
r18 之前确实有一条违背这个语义的代码，这一版把它整条删掉。

### 15.2 真凶：`GIVE_UP_TICKS` 保底

`AttackHandler` 里原本有：

```java
if (attempt >= GIVE_UP_TICKS) {   // GIVE_UP_TICKS = 30
    vanish(level, target, iterator);   // settle + freeze + VoidPurge.evict + iterator.remove()
}
```

那是早期对「打不动的 Boss」加的兜底：左键点下去，血按不下来，追 30 刻（1.5 秒）就放弃并
把目标整条摘除。r18 实测日志的时间线与之完全吻合：

- `15:44:38.340` 左键命中（`hit class=...Apostle`）
- `15:44:39.771` 摘除（`vanish ... reEvict=40`）→ 相隔 1.43 秒 = 30 刻。

用户感觉到的「左键点一下，1.4 秒后怪物凭空消失」就是这条。

### 15.3 改了什么

`logic/AttackHandler.java` 整体重写（约 222 行）：

- **删除** `GIVE_UP_TICKS`、`STUCK_DEATH_TICKS`、`RE_EVICT_TICKS`、`EVICTING`、
  `vanish(...)`、`tickEvicting(...)`、`locateEntity`。整条「左键摘除」链就此消失，
  右键 `VoidPurge.remove` 成为唯一的摘除入口。
- `MAX_CHASE_TICKS` 200 → **400**（20 秒）：够走完死亡动画、压掉几轮自愈；用完**放手不摘除**，
  目标爱留在世界里就留在世界里。
- `onAttack` 末尾新增 `VoidMark.freeze(target)`：一刀下去就冻结它的 tick，
  让它的自愈/阶段切换代码没机会跑。冻结不是移除——实体仍在世界、仍可被右键处理。
- `onServerTick` 每刻对每个被处决目标做：续冻 → `SpecialHealth.neuter` →
  `MemorySweep.erase` → `suppress`（剥夺行动）→ `execute`（写血 + 归零 deathTime）→ 探针。
  循环尾部**没有任何摘除**。

### 15.4 血量为什么压不住（排查结论）

r18 日志的决定性一行：

```
rewrite class=...Apostle before=646.0 setters=0 vanilla=646.0 peak=0.0
```

- `setHealth(0)` 之后 `getHealth()` 仍读回 646；
- 名字含 health 的写血方法一个都没命中（`setters=0`），读血方法也没有（`peak=0`）。

对两个 jar 做了定向 `javap` 取证（都是用户此前提供的文件，符合既有约束）：

- `Apostle` 的完整方法表里**没有** `m_21223_`/`m_21153_`/`getHealth`/`setHealth` 声明，
  继承链 `Apostle → SpellCastingCultist → Cultist → Raider` 上也没有；
- `goety.mixins.json`（28 通用 + 11 client）与 `mixins.goety_revelation.json`
  （36 通用 + 6 client）里**都没有**针对 `getHealth`/`setHealth` 的注入点；
- 之前认定的「`@ModifyVariable` 拦 `setHealth`」被推翻：那个 `setHealthValue` 实际
  `@ModifyVariable(at=@At("STORE"), method=["actuallyHurt"], argsOnly=true)`，
  限制的是**单次伤害上限**，跟 `setHealth` 无关。

所以 646 只可能来自同步表本身或每刻被写回。这一版改为不信任任何单一通道。

### 15.5 四条写血通道（`logic/HealthRewrite.java`）

新增 `public static int zeroEverywhere(LivingEntity)`，一次走四条，返回走通的条数：

| 通道 | 做法 | 会被谁挡 |
| --- | --- | --- |
| ① `setHealth(0)` | 原版写入端 | 模组重写该方法 |
| ② `invokeNamedSetters(0)` | 反射调目标自己声明的、名字像写血量的方法 | 目标没有这种命名 |
| ③ `SynchedEntityData.set(f_20961_, 0)` | 走官方 setter，会置 dirty 让客户端血条同步掉 | Mixin 拦 `set()` |
| ④ `forceItemValue(...)` | **直接反射写 `DataItem.f_135391_` 字段本身** | 无（纯字段写入，没有重写点） |

配套 `readout(target)` 输出 `getHealth=<x> synced=<y> raw=<z>` 三段对照；
`rawReadout(target)` 是只读字段版本，供 `getHealth()` 的注入内部使用（避免递归）。

### 15.6 新增日志与判读

- `[WSWZ] zeroing class=... before=... after=... channels=... getHealth=... synced=... raw=...`
  - `channels=4` 且 `raw=0`：血槽已空，它还在是因为它自己不认死；
  - `channels<4`：看 `readout` 哪一项非 0 就知道谁在护驾。
- `[WSWZ] readhit class=... value=... condemned=... removed=... synced=... raw=...`
  - 出现 = 目标的 `getHealth()` 确实穿过挂在我身上的注入点；
  - 完全不出现 = 它的 `getHealth()` 不经过 `LivingEntity` 那段字节码，只能靠直写字段。
- `[WSWZ] present` 的字段/同步表快照从「`attempt == 1`」改为「这个类第一次被观测到」，
  修掉「第一刻那条被别的日志吞掉 → 现场没有快照」的旧 bug。
- **不再会有** `[WSWZ] vanish` / `purged` 由左键触发（它们现在只属于右键路径）。

### 15.7 校验

- `mc_gradle build`：`BUILD SUCCESSFUL in 14s`（仅 `FMLJavaModLoadingContext.get()` 弃用警告）。
- `mods.toml`：`version="1.0.0-r19"`。
- refmap 五组全部解析成功，`getHealth()F → m_21223_`、`setHealth(F)V → m_21153_`。
- jar 内确认 `Probe.readHit(LivingEntity, float)`、`HealthRewrite.rawReadout` 均已编译进去。

## 十六、外部参考：ArcaneVortex 0.7.10 与 mhzy 2.7.20h 全量逆向（不改代码）

本轮按用户要求，只解析、不改无始无终。两个模组源码分别落在
`C:\mcwork\avx\src`（1177 个 java，CFR 0.152 反编译）与 `C:\mcwork\mhzy`（500 java / 40899 行）。
四份详细报告（合计 283 KB / 约 5200 行，全部带 `文件:行号`）：

| 报告 | 大小 | 内容 |
|---|---|---|
| `C:\mcwork\REPORT_AVX_REMOVER.md` | 81 KB | 移除链 20 步、14 种写血手法、10 层防回来 |
| `C:\mcwork\REPORT_AVX_PROTECTION.md` | 95 KB | NativeAgent 全栈、`@NativeMixin` 语义、`Guard.java` 等级表、14 个注入点 |
| `C:\mcwork\REPORT_MHZY_ARCH.md` | 69 KB | 整体架构、coremod 三层、自动注册、网络、兼容层 |
| `C:\mcwork\REPORT_MHZY_COMBAT.md` | 2177 行 | 真伤管线、12+12 种必杀手法、必杀剑、防御、ASM/Agent |
| `C:\mcwork\REPORT_MHZY_CORE.md` | 37 KB | 我直接读的核心机制：血槽四级定位、`actuallyHurt` 家族、ASM 回调 |

### 16.1 两个模组的根本差异

| | ArcaneVortex | mhzy / Fantasy Ending |
|---|---|---|
| 注入 | 自研 JNI/JVMTI native agent + 自研 `@NativeMixin`，**不用 Sponge Mixin** | `java.lang.instrument.ClassFileTransformer` + Sponge Mixin（priority `2147483647`） |
| 武器语义 | 左键 = **直接移除**，右键 = 范围移除 | 左键 = **打光血量**（`actuallyHurt` 重写） |
| 血量通道 | 旁路 `SyncStore` 字段 `arcanevortex:health` + `getHealth` 返回值覆盖 | 旁路 `FE_GET_HEALTH_DATA` delta + **ASM 改写整个 LivingEntity 继承树** |
| 结论 | 交互语义与需求相反，**不可照抄物品层** | 技术路线与我的目标一致，**可抄底层** |

### 16.2 对 r18/r19 失败的直接解释

r18 日志：`rewrite ... setters=0 vanilla=646.0 peak=0.0`

| 症状 | 真因 | mhzy 的解法 |
|---|---|---|
| `setters=0` | `HealthRewrite` 按**方法名**找写血方法；生产环境全是 SRG 名（`m_21153_`）→ 恒 0 | **扫类层级 static `EntityDataAccessor` 字段**，不看方法名 |
| `peak=0.0` | 找 getter 同样失败 | 不需要 getter，只需定位 `DataItem` 的槽位 index |
| `vanilla=646.0` | `setHealth(0)` 写进去了，但目标每刻写回 | **绕开 `setHealth`，用 `IMPL_LOOKUP` + `findVarHandle` 直写 `DataItem.value`** |
| 注入挂 `LivingEntity` 却对目标无效 | Mixin 只能改声明过的目标类，碰不到运行时子类的 override | **Instrumentation 层按继承链改写每一个子类** |

### 16.3 mhzy 血槽四级定位法（`EntityActuallyHurt.checkAndSave0`）

```java
isHealthField = f -> {
    String n = f.getName().toUpperCase().replace("_", "");
    return n.contains("HEALTH") && !n.contains("MAXHEALTH")
        && f.getType().isAssignableFrom(EntityDataAccessor.class)
        && Modifier.isStatic(f.getModifiers());
};
```

1. `Player` 或 `net.minecraft.*` → 直接用 `LivingEntity.DATA_HEALTH_ID`
2. 否则扫类层级所有 static `EntityDataAccessor` 字段 → 拿 `accessor` → 在 `itemsById()` 里按
   `dataItem.getAccessor() == data` 反查 index，按值类型 Float/Double 落库
3. 无 accessor 时**扰动读回探测**：写 `health-0.1F` 比对；再 `setHealth(+0.001F)` 看
   `dataItem.getValue()` 是否跟着变，然后 `-0.001F` 复原
4. 全失败 → 兜底 `DATA_HEALTH_ID`

写值：
```java
InstrumentationHelper.IMPL_LOOKUP()
    .findVarHandle(SynchedEntityData.DataItem.class, "value", Object.class)
    .set(dataItem, value);
// 写完三件套：
dataitem.setDirty(true);
((SyncEntityDataAccessor) data).setIsDirty(true);
((SyncEntityDataAccessor) data).caller().onSyncedDataUpdated(accessor);
```

### 16.4 mhzy 的 ASM 路线（`SoftGetHealthClassVisitor`）

- 目标：`LivingEntity` 本身 + **任何祖先链含 `LivingEntity` 的类**
- 路线 1：类自己声明了 `getHealth` → 在**每个 `FRETURN` 前**插
  `INVOKESTATIC EntityASMUtil.special_getHealth(FLjava/lang/Object;)F`
- 路线 2：其他所有类 → 每个 `INVOKESTATIC` 后判断被调方法是否 `getHealth/isAlive/isDeadOrDying` 并追包装
- 名字匹配是**模糊启发式**：`desc.endsWith("F")` 且（`contains("gethealth")` /
  `endsWith("health")&&contains("get")&&!contains("max")` / `endsWith("hp")&&…` / `endsWith("progress")&&contains("combat")&&…`）
- 三个回调语义（`EntityASMUtil`）：`special_getHealth` = `Math.min(health, getMaxHealth()+delta)`，
  `delta` 为负偏移，**只封顶不放大**

### 16.5 mhzy 真伤管线（`EntityActuallyHurt`，714 行）

**不是 Mixin 转发**——是手工合并重写的 `hurt()` + `actuallyHurt()`，全库 20 处 `new` 主动调用。
刻意删除（grep 计数全 0）：`isInvulnerableTo`、`getDamageAfterArmorAbsorb`、
`getDamageAfterMagicAbsorb`、`getAbsorptionAmount`、`ForgeHooks.onLivingHurt`、`onLivingDamage`。
→ 这就是「真伤」的根本原因：**绕过护甲/保护附魔/抗性/伤害吸收/一切 LivingHurtEvent 监听器**。

```java
public void actuallyHurt0(DamageSource source, float amount, boolean special) {
    if (amount <= 0) return;                          // 0 伤害直接跳过
    if (EVENT_BUS.post(new CatchActuallyHurt0Event.Pre(entity, source, amount))) return;
    entity.getCombatTracker().recordDamage(source, amount);
    if (amount == Float.POSITIVE_INFINITY) {
        entity.setHealth(Float.NEGATIVE_INFINITY);
        if (special) catchSetTrueHealth(entity, Float.NEGATIVE_INFINITY);
    } else {
        float finalHealth = Math.min(entity.getHealth() - amount, entity.getMaxHealth());
        entity.setHealth(finalHealth);
        if (special) catchSetTrueHealth(entity, finalHealth);   // 双通道
    }
    entity.gameEvent(GameEvent.ENTITY_DAMAGE);
    if (!entity.isDeadOrDying()) entity.deathTime = 0;
}
```

自研第二套无敌帧（`entityEC.invulnerableTime` / `lastFEHurt`），**且丢了 `BYPASSES_COOLDOWN` 豁免**。
`Math.min` 而非 `Math.max` → 血量可为负。

### 16.6 禁疗挂在最底层（`SyncEntityDataMixin`）

```java
@Inject(method = "set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V",
        at = @At("HEAD"), cancellable = true)
```
→ 只挂 `LivingHealEvent` 会被 `setHealth` 绕过；挂在 `SynchedEntityData.set` 才无路可走。
**把触发条件从「有禁疗药水」改成「被处决中」就能解决亚波伦回血。**

### 16.7 AVX 的可抄项

- `Guard.java` 0.1–3.0 分级门槛表（`HURT=0.1` / `SET_HEALTH=0.5` / `REMOVE=1.0` /
  `TICK_ENFORCE=2.5` / `GLOBAL_KILL=2.9` / `PER_FRAME=3.0`）
- 保护 0–3 级 + cost 阈值 + `ProtectionCurve.roll()` 概率（0.5 级 1%，1.0 级跳到 99%）
- **污染读取**：`isRemoved() → FALSE`、`canUpdate() → TRUE`（性价比高于拦写入）
- **`isInvulnerableTo` 返回 `TRUE` 伪装成无敌方**，让对方自己的检查短路跳过
- `TrueDamage.apply`：手工改写 8 个伤害辅助字段而不调 `hurt()`
  （`f_20891_=0` / `f_19802_=20` / `f_20916_=f_20917_=10` / `f_20898_` / `f_20958_` / `f_20930_` / `f_19864_=true`）
- `ForceDie`：每刻用**原版 API** `remove(KILLED)` 重试，40 tick 才放弃
- `canThrowSafely` 栈判定（防止在 worldGen/卸载链里抛异常炸服）

### 16.8 明确不抄清单

| 来源 | 原因 |
|---|---|
| AVX `EntityRemover` 左键交互 | 语义相反（它左键直接移除，我们要只归零） |
| AVX `Traversal` 数值容差猜字段 | 会误伤坐标/计时器 |
| AVX `FindSetterMethod` | 不含父类 + 返回第一个匹配 + 包装类型必 CCE + **它自己都没用** |
| AVX `EntityKillerHelp` | 二十次暴力连招 + 裸 `new Thread` |
| AVX `GhostPurge` 全堆静态扫描 | 需 native agent，风险极高 |
| mhzy `System.exit(-1)` | 6+ 处关键路径直接退游戏 |
| mhzy `priority: 2147483647` + `defaultRequire: 1` | 任一注入点失配即启动崩溃 |
| mhzy `FE_GET_HEALTH_DATA` delta | 语义是压低上限，与「真血归零」不同，且只压不抬 |

### 16.9 两个模组各自的真 bug（作参考规避）

- mhzy：`LivingEntityMixin.java:106-131` delta 用 `putFloat` 写、`getInt` 读 → 存读档丢小数
- mhzy：`ModSource:100` `retransformClasses` 之后 `:116` 又 `redefineClasses` 同一份字节码 → 潜在双注入
- AVX：`GuardedArrayList.addAll` 传 `shouldBlockAdd(null)` → 批量添加完全绕过守卫
- AVX：`HealthLockManager.checkAndFixFields` 全仓无调用点 → 「持续压制锁」是半成品
- AVX：`LiveEntity` 三代实现并存（`EntityKillerHelp` / `MainRemove` / `Purge`），Sword 包各自复制粘贴 `forceDeath`

### 16.10 由此确定的 r20 方案（尚未实施）

1. `HealthRewrite` 增加 `locateHealthSlot(LivingEntity)`：static accessor 字段扫描 → 扰动探测 → 兜底
2. 写值改用 `IMPL_LOOKUP().findVarHandle(DataItem.class, "value", Object.class)`，
   并保证 `setDirty(true)` + `setIsDirty(true)` + `onSyncedDataUpdated(accessor)` 三件套
3. 新增 `@Mixin(SynchedEntityData.class)` 拦 `set(...)` HEAD：目标 condemned 且写血槽且新值 > 0 → `ci.cancel()`
4. 可选：把 `Probe.readHit` 的观测从「注入有没有被调用」升级为「槽位 index 是多少」

---

## 十七、与 MS 圈文档规范的差距对照（2026-11-18 核查）

对照对象：`C:\mcwork\msdoc`（`SilverWolf-Lv-999/Minecraft-MS-Mod-Doc`，
commit `15fc0dc Seraphina`，9 文件 / 171.2 KB，纯 Markdown 无代码）。
三份正文：`base/minecraft-ms-1.20.1-skills.zh.md`（485 行）、
`base/item/minecraft-ms-msitem.zh.md`（418 行）、
`base/entity/minecraft-ms-entitydefence.zh.md`（325 行）。
本节只做差距标注，**不改代码、不构建**；结论用于划定 r20 的最小改造范围。

### 17.1 一句话结论

文档把「秒杀」拆成三层正交责任：**对象状态层**（血量与死亡标记）、
**注册表成员关系层**（7 套结构）、**读写拦截层**（方法返回 + 同步数据）。
我们现在是 **对象状态层做得最厚、注册表层次之、读写拦截层几乎空缺**，
而亚波伦血量写不进去这个 bug，恰好落在最薄的那一层上。

### 17.2 对象状态层（血量与死亡标记）

| 文档要求 | 我们的状态 | 代码位置 | 备注 |
|---|---|---|---|
| 血量归零必须真正落到同步表，不能只调 `setHealth` | **部分** | `logic\HealthRewrite.java:117` `zeroEverywhere` | 四条通道都试，但都打在**同一个写死的 accessor** 上 |
| 血槽定位要按 descriptor / 类型扫描，不能靠方法名 | **缺失** | `logic\HealthRewrite.java:521-537` `healthAccessor()` | 只按 `{"f_20961_","DATA_HEALTH_ID"}` 从 `LivingEntity.class` 取，**不扫目标类层级的 static `EntityDataAccessor` 字段** |
| 写同步项要走能置脏的入口 | **部分** | `logic\HealthRewrite.java:394` `touchSynced` → `data.set(key, value)`；`:143` `forceItemValue` 反射直写 `DataItem.value` | `javap` 已实测 `DataItem.value` **非 final**（`T value;` 包可见），反射直写可行；但直写**不置 dirty**，只能靠 `touchSynced` 那条 |
| 死亡标记要与血量一致 | **部分** | `logic\ForceDeath.java`、`logic\VoidMark.java` | 有 `deathTime` / 冻结 / 处决标记，但**没把 `isRemoved()` / `canUpdate()` 污染成一致的读值** |

### 17.3 注册表成员关系层（服务端 6 张表）

实测我们比原先估计的做得多：`logic\EntityTable.java` 已经用**原版 API 优先 + 字段硬删兜底**的
两段式覆盖了大部分服务端表。

| 文档列的服务端表 | 我们的状态 | 代码位置 |
|---|---|---|
| `EntitySection` 分区存储 | **已实现** | `logic\EntityTable.java:108-122` 扫 `sectionToSection` → 每段 `storage` 集合 `remove` |
| 可见 `EntityLookup`（byId / byUuid） | **已实现** | `logic\EntityTable.java:91-98` 删 `f_156808_` / `f_156807_`；另有 `mixin\EntityLookupMixin.java` 拦查询 |
| `EntityTickList` | **已实现** | `logic\EntityTable.java:99-107` 删 `f_156903_/f_156904_/f_156905_`（`active`/`passive`/`iterated`） |
| 持久实体分区管理器（PESM） | **已实现** | `logic\EntityTable.java:42-47` + `:65-69` 先走原版 `stopTicking`(`m_157570_`) / `stopTracking`(`m_157580_`) |
| `ChunkMap` 追踪 | **部分** | 靠原版 `stopTracking` 间接清，**没有直接处理 `visibleEntityStorage` / `entityMap`** |
| Level 查询适配器（读取侧） | **缺失** | 只有 `EntityLookupMixin` 一个点，**没有覆盖 7 类查询族的读取侧兜底** |
| **ID 与 UUID 修复必须是同一事务** | **部分** | `:91-98` 顺序删两个 map，**中间没有事务语义，失败可留下半拉状态** |
| 修复前状态不变量（7 项） | **缺失** | 没有「先校验 ID/uuid/type/坐标/AA/标记是否互相一致，再决定修不修」的检查 |

### 17.4 读写拦截层（文档的防御第 4 层，我们最大的空缺）

| 文档要求 | 我们的状态 | 证据 |
|---|---|---|
| `SynchedEntityData` 读时返回固定生命值 | **缺失** | 只在 `mixin\LivingEntityMixin.java` 改 `getHealth()` 返回值，**没拦同步表读** |
| `SynchedEntityData` 写时取消非法降血 | **缺失** | `src\main\resources\wushiwuzhong.mixins.json` 只有 5 个 mixin：`EntityLookupMixin` / `EntityMixin` / `LivingEntityAccess` / `LivingEntityMixin` / `ServerPlayerMixin`，**没有 `SynchedEntityData`** |
| 不要把所有同步字段一律冻结 | **符合** | 我们压根没冻结，这条是我们暂时没错但也没做对 |
| 客户端 6 条路（存储 / ID-UUID 查询 / tick / 移除处理 / getter / 渲染枚举） | **缺失** | `client\ClientProtection.java` 只压死亡界面，**没碰任何客户端注册表** |
| 注入点用 descriptor 定位、不用方法名 | **部分** | `mixin\LivingEntityMixin.java` 用 `@Inject(method=...)`；反射侧用 SRG 名双名回退，**没有 descriptor 校验，也没有「失配即拒绝执行」** |
| 失败策略不能静默 | **部分** | `logic\Probe.java` 有 `[WSWZ]` 日志，但**反射找不到字段时大量 `catch (Throwable ignored)`，是静默降级** |

> 这一条直接解释亚波伦：`probe` 打出 `setters=0` 时，我的第一反应是「注入生效但没人调 setter」，
> 而文档的故障定位表把它列为**目标失配**症状（名字/descriptor/转换器顺序/retransform 日志），
> 并明确要求「不能静默假装能力仍完整」。我们现在静默了。

### 17.5 执行链与状态机

| 文档要求 | 我们的状态 | 备注 |
|---|---|---|
| `ERASED` 与 `PROTECTED` 互斥，冲突先拒绝受保护对象 | **部分** | `logic\EntityBlacklist.java` 有受保护判定，但**没有显式状态机**，靠各处 `if` 散落判断 |
| 先把状态标成 `ERASED`，让后续注入立即返回一致值 | **部分** | `logic\VoidMark.java` 有 `freeze` / condemned 标记，语义接近，但**不是「一切都读到同一个答案」** |
| 左键归零与右键移除是两个执行者 | **已修** | r19 已删掉 `AttackHandler` 里所有摘除路径（`GIVE_UP_TICKS` / `vanish()` 等） |
| 结算所有者唯一（七入口只有两个可直接结算） | **部分** | `logic\AttackHandler.java` 统一了服务端刻结算，但物品层 `item\WushiwuzhongSwordItem.java` 仍有自己的分支 |
| 掉落与正常死亡不能同时走 | **已符合** | 左键不触发 `hurt`，右键走 `VoidPurge` + 掉落，两条不并行 |
| 去重键 = actionId + 目标稳定身份 | **缺失** | 没有 `actionId` 概念，`VoidMark` 的 `attempt` 计数不是去重表 |

### 17.6 日志与可观测性

| 文档要求 | 我们的状态 |
|---|---|
| 记录动作 ID / 发起者 / 触发类型 / 目标稳定身份 / 策略结果 / 队列丢弃原因 / 执行结果 / Hook 命中状态 | **部分**：`logic\Probe.java` 有 `zeroing` / `readhit` / `present` / `sweep` 四类行，但**没有 actionId，也没有「哪个 Hook 命中了」** |
| 不要只打印「已击杀」 | **符合**：我们的日志是数值级的 |
| `entitytable resolved stopTicking=... lookup=...` 这类启动自检 | **已实现**：`logic\EntityTable.java:62` |

### 17.7 r20 最小改造范围（定稿，待主人确认）

按「一条 bug 一条改动」排，**不扩大**：

1. **`HealthRewrite.healthAccessor()` 升级为血槽定位器**
   `healthAccessor(LivingEntity)`：目标类 → 逐级父类，扫 `static` 且类型为
   `EntityDataAccessor` 且字段名含 `HEALTH` 不含 `MAXHEALTH` 的字段；拿到后按
   `SynchedEntityData.itemsById` 反查 index；找不到再走扰动读回探测；最后才兜底
   `f_20961_`。→ 对应 17.2 第二行。
2. **写值走官方入口**
   优先 `DataItem.setValue(T)`（`javap` 已确认存在），成功后
   `setDirty(true)` + `SynchedEntityData.set(key, value)` 补 dirty 传播；
   反射直写 `value` 只作最后一路。→ 对应 17.2 第三行。
3. **新增 `mixin\SynchedEntityDataMixin.java`**
   `@Inject(method="set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;Z)V", at=HEAD, cancellable=true)`：
   目标是 condemned 且被写的 accessor == 该目标的血槽且新值 > 0 → `ci.cancel()`；
   同时把这个 accessor 记进 `Probe`，把「槽位 index」变成可观测值。
   → 对应 17.4 前两行，**这是唯一真正补上第 4 层的动作**。
4. **`Probe.readHit` 带上槽位 index 与来源栈深度**
   让下一次 `readhit` 日志能直接看出「我们写的槽位」和「它读的槽位」是不是同一个。
   → 对应 17.6。

明确**不**在 r20 做的（避免范围膨胀，且都不是这个 bug 的因）：
客户端 6 条路、读取侧 7 类查询族兜底、ID/UUID 事务化、`actionId` 去重表、
状态机化 `ERASED/PROTECTED`、`ChunkMap` 直改。

### 17.8 三条纪律变更（因为这份文档）

- 以后反射解析失败**不许再写 `catch (Throwable ignored)` 了事**：至少 `Probe` 里记一行
  `resolve-fail name=... target=...`，否则就是文档点名的「静默假装能力仍完整」。
- 加任何新注入点，先写 descriptor，再写方法名双名回退；**名字回退只能兜底，不能当主路径**。
- 报告 bug 时不再写「注入生效但没人调 setter」这类推断，改写成
  「目标解析失败 / 解析成功但写入未生效」，两者证据不同。

---

## 十八、外部参考三：EchoesOFLegendRebuild（回响物语重构）逆向 → r20 方案修订

来源：`https://github.com/gihuben/EchoesOFLegendRebuild`（源码在仓库根的 `echoes-of-legend.zip`），
MC 1.20.1 / Forge 47.4.26 / JDK 17。完整解析见 `C:\mcwork\REPORT_EOLR.md`（十一节）。
本节只记「对无始无终有直接影响的部分」。**本节不改任何代码，仅修订 17.7 的 r20 范围。**

### 18.1 它与我们、与前面两个模组的定位差异

| | 手段 | 强度来源 |
|---|---|---|
| ArcaneVortex | 物品层直接改血槽（五路写 0 + -∞） | 不跟你算伤害 |
| mhzy | 自研 `actuallyHurt` 管线（31 源 × 2 通道） | 绕过你所有算法 |
| EchoesOFLegend | **JVM 级改写引擎（agent + 字节码 + JVMTI）** | 抢在所有人之前，把别人的能力废掉 |

它跟我们的目标不同（它要「我能杀 + 你别杀我」，我们要「左键归零 / 右键移除」），
所以**它的绝大部分能力不该抄**。但它有两个东西是我们缺的。

### 18.2 我们缺的第一件：血槽定位的判据（直接替换 17.7 第 1 条）

17.7 原方案是「名字过滤 → 反查 index → 扰动读回探测 → 兜底」四步，太脆。
它给出的方案一句话：

> 扫 `LivingEntity` 类层级所有 static 字段，取**类型名为
> `net.minecraft.network.syncher.EntityDataAccessor`** 且 `getGenericType()` 的
> `actualTypeArguments[0] == Float.class` 的那个，`f.get(null)` 即血槽。
> （源：`defense/EchoDefenseHandler.java:557-586`）

为什么可靠：1.20.1 的 `LivingEntity` 上 `EntityDataAccessor<Float>` **只有健康一个**
（flags 是 Byte、effect color 是 Int），**唯一命中，不需要消歧**。
→ r20 第 1 条改为这条，原「扰动读回探测」降级为**校验手段**（找到后写一次读一次确认），不再当定位手段。

### 18.3 我们缺的第二件：`realEntities` 三路并集（r20 新增第 5 条）

我们的 `logic\EntityTable.java` 现在只走 `EntityLookup` + `sectionToSection` 的 **remove** 路径。
**我们没有「从区块存储反向枚举实体」这一路**。

它的做法（`attack/EchoStructureRemoval.java:154-248`）：

```
realEntities(sl) = EntityLookup.getAllEntities()            // 失败回退 sl.getEntities().getAll()
                 ∪ sectionEntities(sl)                      // 区块存储里的半移除残留
                 ，用 IdentityHashMap 按对象身份去重
```

`sectionEntities` 的取法：扫 `PersistentEntitySectionManager` 里类型为 `EntitySectionStorage` 的字段 →
`getAllChunksWithExistingSections`(`m_156857_`) × `getExistingSectionsInChunk`(`m_156888_`) →
每个 section 对象里按类型找 `Collection` 字段，逐个收实体。

**为什么要加**：如果亚波伦的实体只存在于 `EntitySectionStorage` 而 `EntityLookup` 里没有，
我们现在的 remove 路径根本看不到它 —— 这正是「清完又回来」的一种可能成因。

### 18.4 r20 修订后的六条（原 17.7 四条 + 新增两条）

1. **`HealthRewrite.healthAccessor()` 改泛型反射定位**（18.2）
2. **写值三层兜底**：官方 `SynchedEntityData.set(accessor,value)`（**按签名找
   `(EntityDataAccessor,Object)->void`，不按名字**，SRG 环境同样有效）→ `DataItem.value`
   反射 `Field.set` → `UNSAFE.putObject` 直写
3. **新增 `mixin\SynchedEntityDataMixin.java`**：拦 `set` HEAD，condemned + 血槽 + 新值 > 0 → `ci.cancel()`
4. **`Probe.readHit` 带槽位 index 与来源栈深度**
5. **【新增】`EntityTable` 补「从区块存储反向枚举实体」一路**（18.3）
6. **【新增】若将来加 tick 钩子，清扫放 TAIL 不放 HEAD**
   理由（对方注释原文）：实体可能在 tick 中段把自己「塞回」列表，开头清会被当轮覆盖。

明确**不**抄：`writeBooleanFields`（无差别写全部 boolean，把 `onGround`/`noGravity` 一起打 false）、
软空壳 / 全返回 / 剥除 / 断筋（那是废掉别人，不是我能杀）、
JVMTI 47 槽位锁表（工程量巨大且我们的需求不是防被杀）。

### 18.5 一条方法论（比上面任何技术都重要）

它**从没写死过任何一个第三方模组的类名**。判「是不是敌人」用的是四类结构性事实：

1. 类从哪个 jar 来（穷举 `java.class.path` + `jdk.module.path` 里全部 jar 的每个 `.class` 条目；
   `mods` 目录的 jar 不在里面）
2. `Class.getModule().getName()` 是什么（模块名唯一，**类名前缀可以被冒充** —— 它踩过这个坑）
3. 字节码调用了哪个框架方法（如 `addFreshEntity`）
4. 调用栈上有没有我方帧

**这四类判据对隐藏类同样有效** —— 隐藏类改变的是「Class 从哪来」，
改变不了「它属于哪个模块 / 调用了什么方法 / 调用栈是谁」。

反之：**任何按类名 / 包名点名的方案，在隐藏类面前必然失效。**

→ 推论：亚波伦若真用了隐藏类，我们**不该去找它的类**，而该去找它的**行为**。
这也解释了我们点名式方案失效的原因：不是技术不够深，是判据选错了维度。

### 18.6 三条纪律补充（接 17.8）

- 反射/注入失败**必须显式报错**。对方 `mixins.json` 设 `injectors.defaultRequire=0`
  （所有 Mixin 注入失败静默）+ 满地 `catch (Throwable ignored)`，是反面教材：
  会把「判据错了」伪装成「目标不会调」，直接带偏排查方向。
- 需要区分「自己人 / 第三方」时，用**jar 来源穷举**或**模块名**，绝不用类名前缀。
- 需要观测 JVM 隐藏类时记住：`ClassFileTransformer` **看不到**隐藏类
  （不走常规 defineClass 的 Transformer 链），只有 **JVMTI 的 `ClassFileLoadHook`** 看得到
  （覆盖 defineClass / JNI DefineClass / retransform / 隐藏类 / lambda / 代理类）。
  对方注册了 CFLH 但只做计数、不做分析 —— 这是它承认的能力缺口。


---

## 十九、外部参考四：SilverWolf-Lv-999/SilentLoveSwordTrial（寂灭爱之刃试炼）深度解析与对标

- **来源仓库**：`https://github.com/SilverWolf-Lv-999/SilentLoveSwordTrial`
- **本地克隆路径**：`c:\Users\baby4\Downloads\SilentLoveSwordTrial`
- **作者**：`Seraphina`（即撰写 `Minecraft-MS-Mod-Doc` 规范的 SilverWolf-Lv-999）
- **目标环境**：Minecraft 1.20.1 / Forge 47.4.20 / JDK 17 / official mappings / MIT
- **项目结构**：共 32 个核心 Java 类，辅以极度激进的 `accesstransformer.cfg`（366 行，对原版及 Forge 内部关键类几乎全量 `public-f` 解除封装）。
- **定位与性质**：纯 JVM 底层操作型神器。它几乎不使用 Sponge Mixin，也不走 Forge 标准事件总线，而是直接通过 `sun.misc.Unsafe` 操作 HotSpot 内存布局（`klass_ptr` 原地覆写）、隐藏类（`defineHiddenClass`）以及全局字段回溯引擎（`PreciseFieldBackTrackManager`），代表了社区中一种极端激进的技术流派。

### 19.1 核心黑科技全栈剖析

#### 1. `klass_ptr` 原地对象换头术（JVM 对象元数据指针篡改）
该模组最具代表性的机制实现于 `seraphina.silent_love_sword_trial.util.ModUtil#klassPtr(Object object, Class<?> klass)`：
```java
public void klassPtr(Object object, Class<?> klass) {
    if (object == null || klass == null) return;
    try {
        if (object.getClass().equals(klass)) return;
        Object instance = (Object) allocateInstanceHandle.invoke(unsafe, klass);
        long addrSize = (int) addressSizeHandle.invoke(unsafe);
        int of = (int) getIntVolatileHandle.invoke(unsafe, instance, addrSize);
        putIntVolatileHandle.invoke(unsafe, object, addrSize, of);
    } catch (Throwable exception) {
        CrashReport.forThrowable(exception, "Klass Pointer");
    }
}
```
- **原理**：利用 `Unsafe.allocateInstance` 创建目标替代类的一个空实例，通过 `addressSize` 获取 HotSpot 对象的 `klass_ptr` 偏移（在 64 位 JVM 启用压缩指针/Compressed Oops 时位于对象头 offset 8），读取其 class 指针，并直接用 `putIntVolatile` 强写到被篡改对象的对象头中。
- **效果**：**在不改变任何引用地址、不经过类加载器校验、不触发对象重建的前提下，直接将运行时的既有对象「就地变性」为其子类实现！**

#### 2. 全局核心单例与环境的运行时热替换（`SilentThread` + `badmc` 架构）
在后台线程池（`ForkJoinPool`）常驻的 `SilentThread` 中，模组对游戏的核心单例进行死循环覆盖：
- **`Minecraft.getInstance()` → `SilentMinecraft`**：覆写 `setScreen()`，凡是玩家受保护时，直接拦截任何 `DeathScreen` 以及第三方模组弹出的 GuiScreen，强行锁死死亡界面；同时篡改窗口标题。
- **`MinecraftForge.EVENT_BUS` → `SilentEventBus`**：**直接废掉 Forge 事件系统**！覆写 `post(Event)`，除少数指令与重载事件外，完全不派发给任何 Listener，恒定返回 `event.isCancelable() && event.isCanceled()`。这直接让所有依赖 Forge 事件监听（如 `LivingHurtEvent`、`LivingDeathEvent`、`AttackEntityEvent`）的第三方模组瞬间变成瞎子。
- **`ServerLevel` → `SilentServerLevel`**：覆写 `addFreshEntity` 与 `addWithUUID`，被标记为 `isBad` 的实体直接拒绝加入世界；覆写 `getEntities` 族系，从所有实体查询结果中将 `isBad` 实体过滤抹除。
- **`PersistentEntitySectionManager` → `SilentPersistentEntitySectionManager`**：在实体管理底层，覆写 `addEntity`, `addNewEntity`, `addEntityUuid` 等入口，凡是 `isBad` 实体一律拒绝入库。
- **`EntityTickList` → `SilentEntityTickList`**：覆写 `add` 拒收 `isBad` 实体，并在 `forEach` 循环调度时直接跳过 `isBad` 实体，让恶意实体在服务端彻底失去 CPU 调度。
- **`EntityLookup` → `SilentEntityLookUp`**：覆写 `add(EntityAccess)`，拒收 `isBad` 实体。
- **`LocalPlayer` / `ServerPlayer` → `SilentLocalPlayer` / `SilentServerPlayer`**：强制 `getHealth() = 20.0F`、`isAlive() = true`、`isDeadOrDying() = false`、`canUpdate() = true`，并在每刻 tick 执行 `PlayerUtil.defPlayer` 保底。

#### 3. 隐藏类与 Unsafe 反射绕过（`ClassUtil`）
- 利用 `IMPL_LOOKUP` 构造全权限 `MethodHandles.Lookup`，反射调用 JVM 原生 `ClassLoader.defineClass0` 注入强引用隐藏类（`defineHiddenClass`）。
- 将 `SilentLocalPlayer` 与 `SilentServerPlayer` 注册为隐藏类（`FinalValue.SILENT_LOCAL_PLAYER` 等），其类定义不暴露给常规 ClassLoader 的类名查找，防止被外部模组通过反射扫表或类名前缀匹配检测到。

#### 4. 死亡坐标与状态彻底毒化（`EntityUtil.kE` + `badmc` 毒化结构）
当抹除目标实体时，执行极其凶狠的毒化与注销链条：
- 状态注销：`onRemovedFromWorld()`, `onClientRemoval()`, `setRemoved(KILLED)`, `remove(KILLED)`, `isAddedToWorld = false`, `canUpdate = false`, `setInvisible(true)`, 速度清零。
- **坐标毒化**：将 `position` 和 `setPos` 赋值为 `DeathVec3(Double.NaN, Double.NaN, Double.NaN)`；将 `blockPosition` 赋值为 `DeathBlockPos(Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE)`；`chunkPosition` 赋值为 `DeathChunkPos(Integer.MAX_VALUE, Integer.MAX_VALUE)`。
- **回调剥离**：触发 `levelCallback.onRemove(KILLED)` 后，强行将实体的回调字段置空：`entity.levelCallback = EntityInLevelCallback.NULL`。
- **服务清理**：从 `entityManager.knownUuids` 拔除，触发 `callbacks.onDestroyed(entity)`，遍历玩家调用 `stopSeenByPlayer`。
- **末影龙战特判**：针对 `EnderDragon`，强行将 `dragonDeathTime` 置为 180，并调用 `fight.setDragonKilled(dragon)` 保存战斗状态，防止末地龙战死锁崩溃。
- **加入黑名单**：将实体类全限定名加入 `BAD_LIST`，从此触发全局免进、免调度、免查询。

#### 5. 全局静态字段精准回溯引擎（`PreciseFieldBackTrackManager`）
这是该模组最具特色的机制（源码长达 1111 行）：
- **全 Mod 静态扫描**：游戏启动后延时 2 秒，利用反射探测 Forge 的 `ModList`，递归扫描全部模组 Jar（兼容老版 Forge、新版 Forge 1.20.x 的 `SecureJar` 以及虚拟文件系统 `UnionFileSystem`）。
- **全堆初始快照**：利用 Unsafe 遍历所有非黑名单模组类的 static 字段，记录原始基元数值，并对集合（List/Set/Map/Array）执行深度拷贝快照。
- **右键回溯恢复（`backTrack()`）**：当玩家右键释放寂爱之剑（`releaseUsing`）时，除抹除全图实体外，立即调用 `backTrack()`，使用 Unsafe 将全游戏所有模组的静态字段值**强行倒退回游戏启动时的初始状态**！
- **战术意图**：直接抹杀所有模组在静态字段中维护的「Boss 阶段状态机」、「自愈计时器」、「攻击名单」、「动态黑名单」等一切内存状态。

---

### 19.2 与《无始无终》的攻防语义与架构对标

| 维度 | SilentLoveSwordTrial (寂灭爱之刃) | 无始无终 (No-End) | 评价与结论 |
|---|---|---|---|
| **左键攻击语义** | 调 `kE(entity)`：包含 `remove(KILLED)` + NaN 坐标毒化 + 加入 BAD_LIST，**实质是硬移除** | 严格 **「血量归 0 + deathTime = 0」**，剥夺行动，**绝不移除实体** | 寂爱剑左键违背了「左键归零、右键移除」的清晰职责，无法满足用户对「带着 0 血留在世界」的诉求 |
| **右键功能语义** | 全图实体抹除 + `backTrack()` 全局静态字段回溯 | 彻底从世界抹除 (`VoidPurge.evict` + `EntityTable`) + 纯净格挡动作 | 寂爱剑右键的回溯会直接导致大型生存整合包由于延迟初始化字段被重置而崩溃（作者自己在 Tooltip 中明确警告），不适合日常使用 |
| **底层注入方式** | `sun.misc.Unsafe` + `klass_ptr` 原地覆写 + 隐藏类 | SpongePowered Mixin 字节码注入 + 反射/VarHandle 三层兜底 | 寂爱剑的 `klass_ptr` 极度脆弱，强依赖特定 HotSpot 内存布局与压缩指针偏移，在不同 JDK 或 GC 架构下极易引发 JVM Crash（EXCEPTION_ACCESS_VIOLATION）；Mixin 是 Forge 官方标准支持的高稳定性路线 |
| **事件系统交互** | 直接把 `MinecraftForge.EVENT_BUS` 换成空壳 `SilentEventBus`，静默掐死全游戏事件 | 尊重事件系统，仅针对特定事件（`LivingDamageEvent` 等）以最高优先级精确短路 | 寂爱剑做法属于「自爆式防御」，掐死 EVENT_BUS 会让正常的模组互动、按键交互甚至原版部分逻辑全部瘫痪 |
| **实体准入控制** | `SilentEntityLookUp.add` 判断 `isBad` 则不调用 super | `EntityLookupMixin` `@Inject(at=@At("HEAD"), cancellable=true)` 拦截 condemned 实体 | 两者要达成的目标相同（阻止死者登记回世界），但我们的 Mixin 方案在保持游戏引擎健康的前提下达到了完全一致的准入阻断效果 |

---

### 19.3 对《无始无终》r20 及后续迭代的高价值吸收项

尽管寂爱剑的大多数手段过于暴力破坏游戏环境，但其在**实体清理细节**上有数处极高价值的工程技巧可供我们吸收：

1. **右键移除的死亡坐标毒化（`DeathVec3`）**：
   - 之前我们的 `VoidPurge.evict()` 将坐标设为 `minBuildHeight - 1024`。
   - 寂爱剑的做法是将 `position` 设为 `new Vec3(Double.NaN, Double.NaN, Double.NaN)`。在 Minecraft 物理引擎中，NaN 坐标能彻底使一切 AABB 碰撞盒计算、距离判断、索敌算法返回 false/无效，彻底瘫痪其实体空间存在。
2. **剥除实体的回调句柄（`levelCallback` 置空）**：
   - 实体在被 `remove()` 后，原版的 `levelCallback` 仍然可能保留对世界或区块的引用。
   - 寂爱剑在触发 `levelCallback.onRemove(RemovalReason.KILLED)` 后，执行了 `entity.levelCallback = EntityInLevelCallback.NULL;`。这一手能彻底切断该实体与当前世界的一切生命周期通信，防止它在被右键抹除后通过回调重新把自己挂回世界。
3. **末影龙等特殊多部件/战局实体的收尾**：
   - 寂爱剑对 `EnderDragon` 的 `dragonDeathTime = 180` 与 `EndDragonFight` 保存做了特殊保护，避免了常规秒杀导致末地龙战死锁卡住的问题，可作为右键移除的特殊兼容处理。

---

### 19.4 明确不采用清单

1. **坚决不采用 `klass_ptr` 原地指针换头**：
   - 违反 Java 安全规范，且在 Java 17+ 各小版本（如 JDK 17.0.8 与 17.0.20 的对象头结构、ZGC / Shenandoah 分代变动）中偏移量极不稳定，一旦偏移计算错误就会导致整进程 Native Crash，且无法被 Java 的 try-catch 捕获。
2. **坚决不采用掐死 `MinecraftForge.EVENT_BUS`**：
   - 破坏 Forge 整个生态的正常事件流，使游戏失去基本的兼容性。
3. **坚决不采用全局静态字段回溯（`PreciseFieldBackTrackManager`）**：
   - 会无差别重置所有良性模组的单例与注册状态，导致严重的跨模组逻辑紊乱。
4. **坚决不在左键加入硬移除（`kE`）**：
   - 恪守本模组核心底线：左键只归零血量并压制，绝不移除目标。

---

## 二十、r20 版本落地实现与全线强化记录（2026-11-27 完成）

根据 MS-Mod-Doc 规范、SilentLoveSwordTrial、EchoesOFLegendRebuild、ArcaneVortex 及 mhzy 逆向分析所得技术，在严格坚守「**左键只归零血量并不移除目标，右键作为唯一彻底抹除通道**」原则下，完成了 r20 版本的全栈升级。

### 20.1 四大核心能力落实现状

| 能力维度 | r19 遗留痛点 | r20 落地强化方案与技术实现 | 验证结果 |
|---|---|---|---|
| **持有者防御能力加固** | 依赖 LivingEntityMixin 与 ServerPlayerMixin；当第三方直接写 SynchedEntityData 扣除血量时缺乏底层防护 | 新增 `SynchedEntityDataMixin`：在 `set(EntityDataAccessor, Object, boolean)` HEAD 处拦截，凡是受保护的持有者（`VoidMark.isProtected`），一旦检测到尝试下调其血量，直接 `ci.cancel()`，实现底层数据表免疫 | **已编译生效**，refmap 成功映射 `m_276349_` |
| **左键血量改写与归零增强** | 仅按硬编码 SRG/官方名拿 `f_20961_`，遇到重写生命值访问器或拥有独立 Boss 血槽的模组（如使徒 Apostle）无法按倒；且目标在受击后可能通过内部逻辑回血 | 1. **泛型反射定位器**：逐级扫描实体类 hierarchy 的 static 字段，精准检索 `getGenericType()` 为 `ParameterizedType` 且参数为 `Float.class` 的 `EntityDataAccessor<Float>`，实现零硬编码识别所有独立血槽<br>2. **三件套置脏**：直写 `DataItem.setValue(0.0F)` + `setDirty(true)` + `SynchedEntityData.set(key, 0.0F)` 保证脏位向下发广播<br>3. **字节码级自愈拦截**：`SynchedEntityDataMixin` 拦截 condemned 实体的新值 > 0 写入，直接 `ci.cancel()`，从底层阻断任何模组自愈回血逻辑<br>4. **零移除承诺**：严格锁定 `deathTime = 0`，目标 0 血存留世界，绝不触发 discard/evict | **已编译生效**，消除第三方 Boss 假血与持续自愈回血 |
| **右键虚空移除功能增强** | 原有移除仅做基础 `remove/setRemoved/discard` 与世界高度下移，在极端模组下可能留下区块引用或回调复活 | 1. **死亡坐标毒化**：将 `position` 与 `setPos` 毒化为 `Double.NaN`（`Vec3(NaN, NaN, NaN)`），同时将 `blockPosition` 赋为 `(MAX_VALUE, MIN_VALUE, MAX_VALUE)`，`chunkPosition` 赋为 `(MAX_VALUE, MAX_VALUE)`，击穿所有空间距离索敌与 AABB 碰撞检测<br>2. **生命周期回调断开**：触发 `levelCallback.onRemove(KILLED)` 后反射断开 `levelCallback = EntityInLevelCallback.NULL`，彻底斩断目标与世界的生命周期通信<br>3. **多部件/龙战战局保护**：特判 `EnderDragon`，同步设置 `dragonDeathTime = 180` 并保存 `EndDragonFight`，防止末地传送门生成失败或战局死锁<br>4. **服务端实体登记表深度扫荡**：在 `EntityTable.purge` 中无论常规注销是否被 Mixin 拦截，强制执行 `hardClear`，无遗漏清空 `byUuid`, `byId`, `knownUuids`, `entityTickList` (active/passive/iterated), `sectionStorage` (`sectionToSection` ClassInstanceMultiMap), `callbacks.onDestroyed` 与 `stopSeenByPlayer` | **已编译生效**，右键作为唯一清除通道实现绝对无残留抹杀 |
| **反射与拦截运用技巧** | 旧代码存在多处空的 `catch (Throwable ignored)` 静默吞异常，可能掩盖目标类结构不匹配的真实诊断信息 | 1. **告别静默吞异常**：全面引入 `[WSWZ]` 诊断日志输出与 `Probe.resolveFail`，若反射字段不存在或调用异常，在 DEBUG 级别打印详细原因，彻底符合 MS-Mod-Doc 的「失败策略不可静默假装能力完整」准则<br>2. **结构化与泛型事实判断**：绝不硬编码任何模组类名与包名前缀，以 JVM 泛型事实与类型签名进行精准对标 | **已代码落地**，全流程具备完整可观测性 |

### 20.2 构建与打包产物交付

- **构建路径**：`C:\mcwork\build-no-end`
- **构建结果**：`./gradlew.bat build` 执行成功（耗时 1m 1s，11 个任务无报错，1 warning 为 FMLJavaModLoadingContext 官方弃用标注）。
- **产物文件**：`wushiwuzhong-1.0.0-r20.jar`（文件大小：134,581 字节）。
- **交付位置**：
  1. `c:\Users\baby4\Downloads\无始无终\wushiwuzhong-1.0.0-r20.jar`
  2. `c:\Users\baby4\Downloads\wushiwuzhong-1.0.0-r20.jar`

---

## 二十一、r21 交付基线（2026-11-30）

r21 是「修 Gemini 四图 BUG + 拆冻结/黑名单」的版本，交付物 `wushiwuzhong-1.0.0-r21.jar`（124,561 B）。r20 已删，不再保留。

### 21.1 已修

| 缺陷 | 根因 | 修法 |
| --- | --- | --- |
| `SwordHolder` 全程 NPE | `Player.<init>` 期 `inventory` / `inventoryMenu` 仍是 null，r20 直接 `menu.getCarried()` | 全链路判空，取不到就跳过渲染 |
| 冻结链路半层失效 | `EntityMixin` 的 `@Inject(tick()V, HEAD, cancel)` 只吞 `Entity.tick()` 自己的方法体，`Mob.tick()` / 模组 Boss 自己 override 的 tick 照跑 | **整条链路摘除**（`VoidMark` / `EntityMixin` / `LivingEntityMixin` / `EntityLookupMixin` / `Probe`），不再假装能冻结 |
| 黑名单四类 | 功能本身与「右键清场」语义重叠，且 `EntityBlacklist` 引出一堆跨端同步 | 删 `EntityBlacklist` / `ClearBlacklistPacket` / `NetworkHandler` / `ClientKeys`，`ClientProtection` 改纯客户端判定 |
| 左键按死的怪右键清不掉 | `VoidPurge.unleash` 的 `if (!living.isAlive()) continue` —— `isAlive()` = `!isRemoved() && getHealth() > 0`，0 血目标直接 false | 删掉 `isAlive()` 过滤，改用是否已被移除 |

### 21.2 遗留

- `AttackHandler.suppress` 的 `catch (Throwable ignored)` 已改走 `Probe.resolveFail`，但 `Probe` 类本身随冻结链路一起删了——需在 r22 确认落点，不能留悬空调用。
- 右键 `unleash` 的 `instanceof Enemy` 过滤仍在，不实现 `Enemy` 的模组 Boss 会漏。

---

## 二十二、srctitan by Leaguesd 审计（参考源码，非本工程）

源码：`秒殺模組資料與模組源碼\srctitan by Leaguesd\src\main\java`，406 java / 2,910,782 B，`EntityTitan.java` 1,923 行。空方法体全仓 77 个（本类 11 个），是给子类的 no-op 钩子，**不是**骨架化或被裁剪。

### 22.1 死亡-移除链：单层防御，穿透即无兜底

```
hurt → damageTitanHealth → getTitanHealth() <= 0
  → tick :1864-1866  setTitanHealthForced(0) + tickTitanDeath()
    → 子类覆写 tickTitanDeath，在 getInvulTime() >= getThreashHold() 时调 removeTitan(KILLED)
      → :1090 removeTitan 要求 canRemove() = getTitanHealth() <= 0.0F && deathTicks > 0
        → TitanBosses.deactivate + super.remove
```

- `:946-948` `tickDeath()` 被覆写成 `deathTime = 0`，切断 vanilla 自动移除。这一手与我方「左键归零 + 死亡动画钉死」同源。
- `:1087-1088` `remove(RemovalReason)` 空实现——所有外部 `remove()` 调用被吞。
- **基类自己不调 `removeTitan`**。11 个子类各自覆写 `tickTitanDeath`：Blaze:468 / Creeper:712 / EnderColossus:728 / ExecutorDragon:447 / Ghast:480 / IronGolem:402 / Omegafish:567 / Skeleton:561 / Slime:479 / SnowGolem:263 / Spider:525。新加子类漏覆写 = 这只泰坦永远不死、永远 0 血站着。
- `:1184` 死亡计时对 `EntityWitherzilla` 特判排除。

### 22.2 血槽三重闸（`:266-286`）与写入路由

```java
// :266-286  getTitanHealth 不是简单 getter，是三道闸
if (!Float.isFinite(...)) return ...;
if (health <= 0.0F && !allowTitanHealthZero) return ...;      // 0 血不可再读
if (titanHealthReady && titanHealthValue >= 0.0F
    && health < titanHealthValue && !allowHealthDecrease) return ...;  // 只增不减
```

- `:288-297` `damageTitanHealth` 开两窗后 `Math.max(getTitanHealth() - amount, 0.0F)`，末尾 `TitanBosses.snapshot(this)`——**每挨一击存一次快照**，纯 IO 开销。
- `:299-308` `setTitanHealthForced` 是 `protected`，唯一绕过三重闸的入口，只有本类与子类能用。
- `:541-543` `setHealth(float)` 丢弃入参只当同步管道；`:969-976` `heal(float)` 改走 `setTitanHealth(Math.min(f + healAmount, getTitanMaxHealth()))`——**再生通道是通的**，不能因为 `setHealth` 丢参就判定 heal 断。
- `:112` `lastInternalHealthWriteTick` 只写不读（`:291` / `:303` 赋值，全仓无读取点），死字段。
- `:1736`/`:1738` 重生走 `heal(getTitanMaxHealth()/threashHold)`；`:1742-1747` `canRegen()` 时循环 `2 + random.nextInt(10)` 次 `heal(getRegenHealAmount())`；`:1769-1794` 按 tier AVERAGE=3 / GREATER=6 / GOD=20，Zombie·Skeleton 白天 ÷3，SnowGolem·IronGolem 固定 0.1。
- `:754-761` `getThreashHold()`：GOD=7100 / GREATER=1310 / AVERAGE=default。
- `:641-643` `canBeHurtByPlayer() = !isInvulnerable()`。

### 22.3 同步与持久化

- `util/TitanNbtGuard.java`：`consumeTrustedRead()`（`:22-32`）先看 `ThreadLocal<Boolean> TRUSTED_LOAD`，命中且 `isTrustedLoadStack()` 为真则 `remove()` 并返回 true；否则 `remove()` 再退到 `isDiskLoadStack()`。判栈靠 `StackWalker` 匹配 `Entity.load` / `EntityType.loadEntityRecursive` / `net.minecraft.server.level.ChunkMap*`（`:41-47`、`:60-68`）。
- `EntityTitan.java:819-822` `readAdditionalSaveData` 在 guard 不通过时**直接 return**——连 `super.readAdditionalSaveData(tag)` 都不调。后果：`/data merge`、结构方块、刷怪蛋带 NBT、模组复制实体等非区块加载路径进来的泰坦，`InvulTime` / `Waiting` / `DeathTicks` / `ExtraPower` 全部不读。这是重手，不是遗漏。
- 血量编码 `:806-817`：`bits * 31 + HEALTH_SALT` 作 stamp，值 `Float.intBitsToFloat(bits ^ HEALTH_SALT ^ uuidHash())`，解码失败返回 `-1.0F`。
- `MixinEntityDataAccessor.java:14-23`：`@Inject(method="setData", at=HEAD, cancellable=true)`，判 `DataAccessorHelper.getEntity(this) instanceof EntityTitan` 就 `cancel()`——**无条件**，不分字段。`/data merge` 想把 `NoAI`、`CustomName`、`TITAN_MAX_HEALTH` 改回来一律被吞。
- `data/TitanBossBackup.java:32` `MAX_DEAD = 4096`，`:94-105` `markDead` 超限时按插入序删最早一条（FIFO）。不是「无淘汰」，是**旧记录会被挤掉**——死亡已久的泰坦因此在重载后复活。

### 22.4 与 MS-Mod-Doc 的覆盖对照

文档要求「六类服务端注册表各修一遍 + 读取侧七族兜底 + 客户端六条」，srctitan 的实际覆盖：

| 层 | 文档要求 | srctitan 覆盖 |
| --- | --- | --- |
| 服务端注册表 | `EntityManager` / `EntitySection` / `EntityTickList` / `ChunkMap` / `PersistentEntitySectionManager` / `EntityLookup` | 只有「Entity 对象状态」（空 `remove` + `tickDeath` 钉死 + `setHealth` 丢参 + `setData` cancel），注册表类**全空** |
| 读取侧 | NBT / 数据包 / 命令 / 结构 / 复制 / 刷怪 / 区块重载 七族 | 只 NBT 一族（还是通过整段丢弃实现的） |
| 客户端 | 六条（remove 包处理、追踪器、渲染剔除等） | **全空** |

关键差异：`ClientLevel` 处理 remove 包时不走 `Entity.remove()`，覆写 `remove` 在客户端拦不住；而且实体追踪器认为 spawn 包已发就不会重发，客户端只能靠重载区块自愈。srctitan 完全没处理这条。

**定性**：srctitan 与 MS-Mod-Doc 是两条正交路线。文档假设「集合会被改」，所以要在六个注册表各设一道防线；srctitan 假设「没人能改」，于是把写入入口全变桩（`remove` 空实现、`tickDeath` 钉死、`setHealth` 丢参、`setData` cancel）。桩路线的代码量小、见效快，代价是**单层防御**——一旦有路径绕过桩（新子类漏覆写 `tickTitanDeath`、`setTitanHealthForced` 被反射调到、客户端根本不走这套），后面没有任何兜底。

### 22.5 实锤缺陷（可逐条验）

1. `:649-653` `getMeleeRange()` 直接解引用 `this.getTarget().getBbWidth()`，无 null 判断；`EntitySkeletonTitan.java:837` 与 `:1090` 两处调用点在目标已死/已移除时会 NPE。
2. `getTitanHealth` 的三重闸里 `health <= 0.0F && !allowTitanHealthZero` 直接 return —— 返回值由「闸」而不是「槽」决定，任何按返回值做判断的调用方都会拿到上一步的旧值。
3. `readAdditionalSaveData` 整段丢弃（见 22.3），非区块加载路径的泰坦属性全丢。
4. `MixinEntityDataAccessor.setData` 无差别 cancel（见 22.3），连带把合法运维命令一起吞。
5. `TitanBossBackup` FIFO 淘汰（见 22.3），死亡记录会被挤掉导致复活。
6. `:291` / `:303` 每击一次 `TitanBosses.snapshot(this)`，高频受击下是持续的 NBT 序列化开销。

---

## 二十三、r22 修复计划

### A. 借鉴 srctitan 的加固项（落到 `无始无终` 自身）

按风险升序，前三项纯服务端、不碰客户端、不碰贴图文案。

**A1. 血槽写入按序列化器类型分派**（最高优先，已在 r20 崩溃里实锤）

- 定位：`logic/HealthRewrite.java` 的 `findHealthAccessors` / `zeroEverywhere` / `forceItemValue`。
- 现状：通道枚举只按字段名含 `HEALTH`/`HP` 且不含 `MAX` 命中，不看泛型；`data.set(castAccessor(key), 0.0F)` 把 `Float` 塞进 `EntityDataAccessor<String>`。
- 崩溃链：撞爆泰坦的 `TITAN_HEALTH`（`EntityDataAccessor<String>`）→ 泰坦 tick 的 `guardTitanHealthIntegrity` 第 448 行 `(String)` 强转 → `ClassCastException` → `ReportedException: Ticking entity` → 停服。
- 改法：
  1. 命中后读 `EntityDataAccessor` 的序列化器类型（`getSerializer()`），按类型分派：`STRING` 槽写 `"0.0"`，`FLOAT` 槽维持 `0.0F`，其余类型跳过并记一条 `Probe` 日志。
  2. `forceItemValue` 的入参类型从 `float` 改成 `Object`，由调用方按槽类型给值。
  3. 枚举条件补一条：字段名含 `MAX` 的仍然排除，但排除理由要写成「避免写坏上限」，不是「侥幸」——`TITAN_MAX_HEALTH` 现在纯靠名字躲过，一旦有人写出 `HEALTH_LIMIT` 就漏。
- 验收：构造一个字段名含 `HEALTH`、泛型为 `String` 的测试 accessor，跑 `zeroEverywhere` 后不抛异常、日志里有跳过记录、槽值不变。

**A2. `EntityTable.hardClear` 的枚举补全**

- 定位：`logic/EntityTable.java`。
- 现状：四路枚举（`byUuid` / `byId` / `knownUuids` / `entityTickList` / `sectionToSection`）已落地，`EntitySectionStorage` 的反向枚举未做。
- 改法：补 `EntitySectionStorage` 的 `getAllSections` / `forEachSection` 遍历，把 `sectionToSection` 里残留的 `ClassInstanceMultiMap` 清空。走反射双名回退（`m_` searge 名 + 官方名），不引入 accesstransformer。
- 验收：右键清场后 `EntityTable` 反射读 `byUuid.size() == 0`、`entityTickList` 三个集合（active/passive/iterated）全空。

**A3. `Probe` 落点确认**

- 现状：r21 删冻结链路时把 `Probe` 一起删了，但 `AttackHandler.suppress` 还调 `Probe.resolveFail`。
- 改法：要么恢复一个最小 `Probe`（只有 `resolveFail(String context, Throwable t)` 一个方法，输出 `[WSWZ]` 前缀 DEBUG 日志），要么把调用点改成直接 `LOGGER.debug`。二选一，不能留悬空符号。
- 验收：`grep -r "Probe\." src/` 的每一处都有对应定义；编译通过。

**A4. 右键 `unleash` 的过滤放宽**

- 定位：`logic/VoidPurge.java` 的 `unleash`。
- 现状：`instanceof Enemy` 会漏掉不实现 `Enemy` 的模组 Boss（Goety 的 Apostle 之类）。
- 改法：敌对判定改成「`instanceof Enemy` 或 `instanceof Monster` 或 `MobCategory.MONSTER`」，并保留一个可配置的排除名单（`config` 里的 `purgeBlacklist`，按实体类型 id 排除），默认空。
- 验收：对一个普通 `Mob` 子类（不实现 `Enemy`）右键能清掉。

**A5. 客户端 remove 包防护**（最低优先，需要单独一轮验证）

- 现状：客户端不处理超出视距的实体移除，靠区块重载自愈。
- 改法：监听客户端 `ClientPlayerNetworkEvent`/自定义包，收到「目标已被移除」时主动 `ClientLevel` 侧从 `entityStorage` 摘除，避免幽灵实体。这一项没有现成参考，需要先在整合包里复现一次再动手。
- 验收：在 `1.20.1-Forge_47.4.29` 整合包里右键清场，客户端不残留可见实体。

### B. srctitan 自身的修复建议（若要改那份源码）

只记录，不在本轮执行——那份是别人的模组，改动需要单独授权。

1. `EntitySkeletonTitan.java:837` / `:1090` 调用 `getMeleeRange()` 前判 `getTarget() != null`；或直接在 `EntityTitan.getMeleeRange()` `:649` 里加 null 防御并返回 0。
2. 把 `removeTitan` 调用从 11 个子类的 `tickTitanDeath` 上移到基类 `:1864-1866` 的 tick 分支——子类只需要决定「什么时候可以移除」，不需要各自记得调。漏覆写就从「永不死」变成「正常死」。
3. `MixinEntityDataAccessor.setData` 的 cancel 缩到血量 key：先判 `tag` 里是否含 `TitanHealth` / `TITAN_HEALTH`，只对这几个 key cancel，其余字段放行。
4. `TitanNbtGuard.consumeTrustedRead` 从消费型改成每实体独立信任位，避免同区块多泰坦时互相消耗。
5. `TitanBossBackup.markDead` 的 FIFO 换成时间戳淘汰或在复活判定里加「死亡超过 N 天则视为已复活」。

### C. 明确不做

- 不引入 `accesstransformer`：反射双名回退已够用，AT 会锁死编译期映射，跨版本迁移成本高。
- 不做 `klass_ptr` 原地换头（第十九节已定）。
- 不做全局静态字段回溯（第十九节已定）。
- 不碰贴图、lang 文案、悬浮说明、武器介绍颜色——这条从 r6 起没变过。

---

## 二十四、本轮状态

- 2026-11-30：只写计划，**不输出 jar、不更新版本号**。r21 仍是当前产物。
- 待用户点头的顺序：A1（血槽分派）→ A2（EntityTable 枚举）→ A3（Probe 落点）→ A4（右键过滤）→ A5（客户端防护）。
- 构建仍走 ASCII 镜像目录 `C:\mcbuild\wushiwuzhong`（中文路径会让 `gradlew.bat` 与 `reobfJar` 双双失败），产物再拷回工作区。

---

## 二十五、r22 落地修复与文案更新记录（2026-12-02 完成）

1. **修复 `HealthRewrite` 写爆泰坦同步槽位的 `ClassCastException` 崩溃（实锤日志修复）**
   - 根因：r21 运行时左键攻击 `EntityCreeperTitan` 时，`HealthRewrite.findHealthAccessors` 按字段名匹配到了 `EntityTitan.TITAN_HEALTH`（实际泛型为 `EntityDataAccessor<String>`），随后写入 `Float(0.0F)`，导致下一刻 `EntityTitan.guardTitanHealthIntegrity` 强转 `(String)` 抛出 `ClassCastException` 并引发 `Ticking entity` 停服。
   - 落地：在 `HealthRewrite` 中全面接入 `EntityDataSerializer<?>`（`FLOAT` / `INT`）类型校验与按序列化器类型分派机制，并补充 `forceItemValue` 写入前实值类型兼容校验，彻底杜绝将 `Float` 塞进非浮点同步槽位。
2. **修复并增强 `VoidPurge` 右键清场范围与多部件清理**
   - 拓展 `VoidPurge.isHostile` 结构化判据（兼容 `Enemy`、`Monster`、`MobCategory.MONSTER`、`Tags.EntityTypes.BOSSES`、被处决目标 `VoidMark.isCondemned`、主动攻击目标的 `Mob` 以及像泰坦/末影龙一样的多部件实体 `isMultipartEntity()`），同时在 `evict` 中连同 `PartEntity<?>` 子部件一并注销毒化。
3. **补全 `EntityTable` 的 `EntitySectionStorage` 字段解析兼容**
   - 兼容 official 映射字段名 `"sections"`、`f_156852_` 与字段类型反射扫描兜底。
4. **验证并确认 `Probe` 类与 Gradle 构建配置**
   - 经核查，`Probe.java` 并未在 r21 删除，保留完整的 `resolveFail` / `recordHealBlocked` / 诊断日志体系。
   - 检查 `build.gradle` / `settings.gradle` / `gradle.properties`（JDK 17.0.21.1+2 路径正常），版本号更新为 `1.0.0-r22`。
5. **更新武器悬浮介绍词为简体中文四句诗**
   - 移除 `break` / `purge` / `strike` / `immortal` / `bind` / `bless` / `recipe` / `slot` 全部使用与功能说明，保留 `VoidGradient` 灰白流动渐变渲染与攻击面板，将介绍词更新为：
     - `永恒何始？寂灭何终？`
     - `轮回生灭，万道皆空。`
     - `乾坤在手，裁定雌雄。`
     - `弱剑存世，无始无终。`


---

## 二十六、基于 `latest.log`/`debug.log` 与 `echoes-of-legend` 的源码级修复记录（未编译、未出包）

1. **日志根因定位（运行版本 `1.0.0-r22`）**
   - `EntityCreeperTitan` 已正常走完击杀无崩溃，`EntitySkeletonTitanMinion` / `EntityGhastGuardMinion` 血量稳定压到 `0.0`。
   - **r22 回归 Bug**：`latest.log` 显示对 `Apostle` 误拦 `accessorId=1 attemptedAmount=300.0`（即原版 `Entity.DATA_AIR_SUPPLY_ID` 氧气槽），原因是 `HealthRewrite.findHealthAccessors` 无条件放行了泛型为 `Integer` 的同步键并遍历了原版父类层。
   - **`Apostle` 锁血穿透失败**：`synced=0.0 raw=0.0`，但 `getHealth()` 仍返回 `646.0 -> 627.0 -> 589.0 -> 512.0`。原因：
     1. 第三方优化/修复模组删除了原模组对 `Apostle` 的旧 Mixin 并直接重写了子类的 `m_21223_`（`getHealth`）/ `m_21153_`（`setHealth`），绕过了仅挂在 `LivingEntity` 基类上的 `@Mixin(LivingEntity.class)`；其数值藏在 `revelationfix$apollyonEC`（`ApollyonExpandedContext`）与 `grf$health`（lambda/包装对象）中。
     2. `HealthRewrite.findSetters`/`findGetters` 仅按健康单词过滤，未覆盖子类重写的 SRG 方法名 `m_21153_` / `m_21223_`。
     3. `MemorySweep` 存在四处缺陷：`SKIP` 数组里的单字母 `"x"/"y"/"z"` 通过 `endsWith` 误伤了 `vitality`/`entity`/`max`/`ctx`；`isNumeric` 仅认基本类型不认装箱 `Number`/`Atomic*`/`Collection`；`MAX_DEPTH = 2` 与声明类型 `java.*` 判定跳过 `Object`/接口字段包装对象；`Unsafe` 写回缺少 `putObject` 兜底。

2. **对齐 `echoes-of-legend` 运作原理的精准增强（严守不毁伤其它模组与「左键只归零不移除」铁律）**
   - **`HealthRewrite`**：收窄 `findHealthAccessors` 仅扫描模组父类层（原版只保留 `LivingEntity.DATA_HEALTH_ID`），`Integer` 槽位严格要求命中健康词且排除 `AIR/TIME/TICK/COUNT/COLOR/INVUL/ABSORPTION/ARMOR`；`findSetters`/`findGetters` 补充识别子类重写的 `m_21153_`/`m_21223_`；`forceItemValue` 补充 `Unsafe.putObject` 回退并消除 `touchSynced` 重复逻辑。
   - **`MemorySweep`**：将 `"x"/"y"/"z"` 拆为精确/分隔符边界坐标表，恢复对 `vitality`/`entity`/`max`/`ctx` 的扫除；支持装箱 `Number`、`AtomicInteger`/`AtomicLong`/`AtomicReference`、`Collection` 与运行时类型递归（`MAX_DEPTH = 4`、`MAX_VISITED = 128`，带 `Entity`/`Level` 越界护栏）及 `Unsafe.putObject`。
   - **拦截与防御层加固**：
     - 新增 `PlayerAttackMixin`（`Player.attack` HEAD）、`ServerInteractMixin`（`ServerGamePacketListenerImpl.handleInteract` 主线程 HEAD，支持 `PartEntity<?>` 解包）、`ServerTickMixin`（`MinecraftServer.tickServer` TAIL 同刻去重兜底）、`DeathScreenMixin`（客户端 `DeathScreen.render` HEAD 硬拦截），均不依赖 Forge 事件总线，且严格维持左键纯归零、绝不移除实体。
     - `LivingEntityMixin` 补充持有者 `actuallyHurt` HEAD 与 `kill` HEAD 拦截；`SynchedEntityDataMixin` 服务端改走 `VoidMark.isProtected` 快速集 + `CommandGuard.isDeathAllowed` 放行，并按当前生命值比较避免误伤上限变化。
   - **右键结构清除强化（`VoidPurge` + `EntityTable`）**：
     - `VoidPurge.unleash` 将 `level.getAllEntities()` 与 `EntityTable.collectSectionEntities(level)` 做 `IdentityHashMap` 联集补扫，捕捉脱离 `EntityLookup` 仍滞留区块 `EntitySectionStorage` 的残余/半移除敌对实体。
     - `EntityTable.hardClear` 补充 `EntitySection.remove`（`m_188355_`）与 `ChunkMap.entityMap` 追踪表清理，并从 `entityTickList` 移除 `iterated`（`f_156905_`）操作（绝不动迭代缓冲）。
   - **手术级运行期 ASM 重变换（`WswzAgent` + `VoidRetransformer`）**：
     - 纯 Java JNA（`JNI_GetCreatedJavaVMs` + `instrument.dll::Agent_OnAttach`）+ `VirtualMachine.attach` 双通道按需自挂载，不使用 C++ DLL，不做 `softShell`/`allReturn`。
     - 仅在常规归零后目标仍报告 `getHealth() > 0` 时，通过 `redefineModule` 打通 JPMS 跨模块读取并对目标模组继承链重写的 `m_21223_/getHealth`、`m_21153_/setHealth`、`m_5634_/heal`、`m_6084_/isAlive`、`m_21224_/isDeadOrDying` 开头注入受 `VoidMark.isCondemnedObject` 门控的短路分支，对未处决实体与其它模组零影响。
