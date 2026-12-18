# 无始无终 (No-End)

Minecraft 1.20.1 / Forge 47.4.23+ 规则级攻防对抗武器模组。

> 一把没有起点也没有终点的虚空之剑。持有者百害不侵，万物一触即碎，右键长按涤荡四方妖邪。

---

## 核心设计哲学与语义划分

本模组严格恪守攻防职责的正交性，拒绝机制混淆：

### 1. 左键攻击：真实血量归零（Zero Health）
- **职责**：将目标的各层血槽精准按到 0，并保持 `deathTime = 0`。
- **铁律**：**左键绝对不包含任何实体的移除（Evict/Vanish/Discard）逻辑**。
- **行为**：
  - 若目标为常规实体，正常走完伤害判定、死亡动画与战利品掉落。
  - 若目标为锁血/死亡否决/多阶段/自带血条的模组 Boss（如《Goety》使徒亚波伦），则剥夺其行动能力（NoAi、速度清零），并以多通道强行将血槽置 0 并拦截回血；即使其拒绝死亡，也必须带着 0 血留在世界中，**绝不凭空蒸发**。

### 2. 右键功能：彻底从世界抹除（Void Purge）+ 格挡（Block）
- **职责**：从服务端的全部实体登记表与区块持久存储中，物理级剥除目标。
- **特性**：
  - 右键是全模组中**唯一合法的实体移除入口**。
  - 穿透 `EntityLookup`（byId / byUuid）、`EntityTickList`、`PersistentEntitySectionManager`、`EntitySectionStorage` 等全部底层存储。
  - 保留纯净的右键格挡动作，剥离所有花哨附魔与粒子音效。

### 3. 持有者防护：百害不侵（Absolute Guard）
- **真伤与穿甲免疫**：在 `ServerPlayerMixin` 与 `LivingEntityMixin` 的 HEAD 端短路取消伤害。
- **免死与虚空救援**：死亡流程自动否决，跌入虚空（`minBuildHeight - 8`）自动拉回安全高度。
- **防移除保护**：字节码层拦截 `KILLED` 与 `DISCARDED` 移除原因，免疫来自外部模组的硬抹除。

---

## 外部参考与研究对标

在开发与迭代过程中，本模组深度逆向与对标了社区中多款顶尖神器的底层实现，去粗取精：

1. **经典神器**：
   - **砧板之刃·神 (Manaita Plus Legacy)**：借鉴其实体注册表清理思路与多层数据项清零。
   - **寰宇支配之剑 (More Avaritia)**：借鉴其持续补刀队列与穿甲真伤模型。
   - **旧版永爱之刃 (Forever Love)**：借鉴其每 tick 状态重置与客户端死亡界面压制。
2. **现代对战模组**：
   - **Fantasy Ending (mhzy)**：深入逆向其 `actuallyHurt` 旁路真伤管线、全继承树 ASM 改写与 `SynchedEntityData.set` HEAD 禁疗。
   - **EchoesOFLegendRebuild (回响物语重构)**：借鉴其泛型反射血槽定位、区块段持久存储反向枚举、通用结构化判据。
   - **ArcaneVortex**：分析其 NativeAgent 架构、UUID 封禁表与读端污染策略。
   - **Minecraft-MS-Mod-Doc (MS 圈实体防御规范)**：严格遵循三层正交架构（对象状态层、注册表成员关系层、读写拦截层）。
   - **SilentLoveSwordTrial (寂灭爱之刃试炼 / Seraphina)**：深度剖析其 `klass_ptr` 原地换头术、`PreciseFieldBackTrackManager` 全局字段回溯引擎、死亡坐标毒化与准入过滤机制。

---

## 目录与构建说明

- 详细开发与演进记录参见：[PLAN.md](PLAN.md)
- 最新发布版本：`wushiwuzhong-1.0.0-r26.jar`
  - **左键能力增强**：泛型反射定位 `EntityDataAccessor<Float>` 解决独立血槽，`SynchedEntityDataMixin` HEAD 级阻断 condemned 目标回血自愈；
  - **右键能力增强**：引入 `NaN` 坐标毒化、断开 `levelCallback`、末影龙战局结算保护、`EntityTable` 深度硬删清扫；
  - **持有者防御加固**：`SynchedEntityDataMixin` HEAD 级拦截针对持有者的非法降血；
  - **反射拦截规范**：严格遵守 MS-Mod-Doc，消除静默吞异常，全面输出 `[WSWZ]` 诊断日志。
- 源码目录：`src/main/java/cn/blockForge/wushiwuzhong/`
- 构建环境：JDK 17（推荐使用无中文路径目录以避免 ForgeGradle AccessTransformer 异常）
- 构建命令：`./gradlew build`
