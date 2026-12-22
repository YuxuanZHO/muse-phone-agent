# V713 全局真玻璃报告（frontend-design 注入 + 令牌计划 + 逐页清单）

> 状态：**报告起草稿**。本文件仅由 V713-BRIEF.md 与 `~/workspace/custom-skills/frontend-design/SKILL.md` 推导生成，未改任何代码；截图列与合成色实测列留空待实现步骤填写。验收标准一律以 brief 为准。

## 0. frontend-design 引用（本轮审美注入依据）

来源：`~/workspace/custom-skills/frontend-design/SKILL.md`（Anthropic 官方 skill）。逐条映射到本 brief：

| SKILL.md 条目 | 原文要点 | 应用到 v7.1.3 |
| --- | --- | --- |
| Design principles / "Spend your boldness in one place" | 大胆只花一处，其余克制、删去不服务 brief 的装饰 | 流光液态玻璃是唯一记忆点；删除装饰性渐变与统一灰影，其余控件全部静默 |
| 校准清单第 4 条 "the SaaS-card kit" | 同一圆角、同一 soft grey shadow、卡片全部同底 = 生成感套件 | 深色卡不再套同一套实底：圆角/alpha/描边按**层级梯度**区分胶囊、内容卡、分组，禁止全卡同色 |
| "Visual structure is information" | 结构设备编码信息而非装饰 | 层级本身即信息：越透亮=越浮在前（胶囊），越静=越靠后（分组容器） |
| "Motion that answers a person's action" | 动效只回应操作，散落的入场动画是 AI 味 | 玻璃/流光只在开合、展开、确认时动；流光本身低对比、不抢文字但必须可见透出 |
| "Work in two passes"（令牌计划 → 对照 brief 审查 → 再写码） | 先写 4–6 色、字阶、布局、原则的紧凑令牌系统，再对照 brief 排查模板默认 | 本文第 1–2 节即第一遍；截图自批记录改动理由，没改好不出包 |
| "Critique your own work… taking screenshots" | 截图自评 | screenshots-v713/ ≥6 张（settings/drawer/chat × 深/浅）+ 卡内 vs 卡外像素采样 |
| Writing 节 | 文案为理解服务、命名说人话、失败态给方向 | 接待员文案收敛为单一身份：自称**沈晚晴 / Muse**，不暴露底层模型名 |

**两遍法自检（对照 SKILL.md 校准清单）**：本项目的模板默认陷阱不是 cream+terracotta，而是 Android 自机上的另一套默认 —— "近黑画布 + 近实黑卡片 + 同一圆角同一灰影"。第一遍已判其不合格（黑叠黑 alpha≈0.36–0.45 视觉=实黑），改为**浅色霜面玻璃**这一条与 brief 一致，属 brief 明确指定而非默认套用。

## 1. 令牌计划（第一遍）

### 1.1 色板（4–6 个命名值）

| 令牌 | 值 | 角色 |
| --- | --- | --- |
| canvasDeep | `#0B0C10` / 降级 `#090A0E` | 地面（近黑画布，流光被采样的底） |
| frostVeil（霜面） | 白 `0.07–0.16` alpha（冷色可微调） | 所有深色卡的玻璃本体：**浅色霜层，不是调透的黑卡** |
| highlightStroke | 白 `0.14–0.22` | 高光描边，勾出玻璃边缘 |
| inkPrimary | 近白 `#E8EAF0` 级 | 主文字（霜面上保证可读） |
| inkSecondary | 白 `0.55–0.65` alpha | 次级文字 |
| accentFlow | 取自流光/壁纸实际色相 | 记忆点唯一彩源，低对比透出 |

浅色模式同构：白卡由 `0.62×0.6≈0.37` 有效叠加改为留出粉彩流光透出窗口（同样走 alpha 梯度 + 真采样）。

### 1.2 字阶（明确阶梯，一处主字族）

- Display（页标题/大数字）：22–24sp / w600，字距默认
- Title（卡标题、顶栏标题）：16sp / w600
- Body（正文、气泡）：14–15sp / w400，行高 ≥1.4
- Label（分组眉、状态）：12sp / w500，句首大写（**禁 ALL-CAPS 眉标**，SKILL.md 校准第 5 条）

### 1.3 层级 alpha 梯度（反 SaaS 卡片套件的核心）

| 层级 | 霜面 alpha | 圆角 | 描边 |
| --- | --- | --- | --- |
| 胶囊（顶/底栏、语音条、按钮） | **最透亮** 白≈0.14–0.16 | 全圆胶囊 | 最亮 0.20± |
| 内容卡（节点卡、气泡、抽屉列表项） | 中 白≈0.10–0.12 | 大圆角（卡级） | 0.16± |
| 分组容器（settings 分组、面板底） | **最静** 白≈0.07–0.09 | 中圆角 | 0.12±，可近乎隐去 |

全部叠加真 Haze 模糊采样地面（museGround + 流光），禁止静态黑贴图。滑杆 cardOpacity / blur / bgScrim 保持真实生效且不破坏梯度。

## 2. alpha 叠加链排查口径（报告必须算出有效合成色）

旧链（改前）：`palette.cardAlpha(0.68) × museCardFillAlpha(≤0.75) × cardOpacity(0.6)` ≈ 有效 alpha 0.31，但色值 `#181A20` 压在 `#0B0C10` 上 → 黑叠黑=实黑。改后链每层逐项登记：palette / MuseCard / M3 scheme（surface=cardSurface 同色叠加）/ elevatedSurface / 抽屉 panel tint+frost / LiquidGlass tint / museGround 渐变 / restrainedBlobAlpha(≤0.32) / 壁纸 scrim(0.45) / bgScrim。任一层把流光压黑即判未过。验收输出：**卡内采样 RGB vs 卡外流光采样 RGB 对比表**（差异可辨且文字仍可读）。浅色链与 JVM Haze 白条假象同表注明。

## 3. 逐页清单表

图例：☐ 待改 / ☑ 已改并过截图 / ✗ 未过。截图列填 `screenshots-v713/` 文件名。"待真机验"盲区如实标注（手势条、抽屉 Haze、真机模糊 JVM 不可见）。

| # | 页面 | 组件 | 改前合成色 / alpha 链 | 改后霜面 alpha + 描边 | 深/浅截图 | 本轮状态 |
|---|------|------|------------------------|------------------------|-----------|----------|
| 1 | chat | 气泡 | ☐ 待实测 | ☐ | ☐ | ☐ |
| 2 | chat | 状态卡 | ☐ | ☐ | ☐ | ☐ |
| 3 | chat | **顶栏胶囊**（真模糊不透字、标题/药丸/新建避让，修文字重叠透字） | ☐ | ☐ | ☐ | ☐ |
| 4 | chat | 底部输入胶囊 | ☐ | ☐ | ☐ | ☐ |
| 5 | chat/回复 | **语音条**（播放/暂停、波形、秒数、进度；channel_call.py --file 全链路真文件证据，type=voice 落盘） | ☐ | ☐ | ☐ | ☐ |
| 6 | drawer | **抽屉面板 + 列表**（修实黑无玻璃，霜面透流光） | ☐ | ☐ | ☐ | ☐ |
| 7 | settings | 全部分组容器 | ☐ | ☐ | ☐ | ☐ |
| 8 | appearance | 主题分组 | ☐ | ☐ | ☐ | ☐ |
| 9 | home / library | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 10 | search | 结果卡 | ☐ | ☐ | ☐ | ☐ |
| 11 | diagnostics | **节点状态卡**（修实黑，霜面透流光，间距自适应约 10px） | ☐ | ☐ | ☐ | ☐ |
| 12 | keypool | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 13 | agent | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 14 | trust | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 15 | pairing | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 16 | tailscale | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 17 | RootUi | 二级页/对话框 | ☐ | ☐ | ☐ | ☐ |
| 18 | oss | 卡片 | ☐ | ☐ | ☐ | ☐ |
| 19 | reply | 回复卡 | ☐ | ☐ | ☐ | ☐ |
| 20 | 全局 | **接待员身份**（人设/系统提示自称沈晚晴/Muse，不暴露底层模型名；查提示词来源并修，报告引用改动文件） | —（文案项） | — | — | ☐ |
| 21 | DesignSystem | 公共组件：palette / MuseCard（补 Haze 模糊接入，核查 museCardGlassMode）/ M3 scheme / LiquidGlass tint | ☐ | ☐ | ☐ | ☐ |

grep 判定口径：`background(|containerColor|palette.card|surface|Color.White|Color.Black|Surface(|Card(` 逐处判定，命中即入表。

## 4. 约束与红线

- 不碰 chmod444 锁定文件；不改包名/模块 id；无新增对外连接。
- 不出 0.9 假玻璃，也不透到看不清；深/浅双侧验收。
- 单测全过（钉旧口径断言更新并说明）；版本升 **7.1.3 / 7103000**。
- 落盘节奏：① 令牌计划 + 公共层 → ② 逐页直写 → ③ 截图 + 单测，每步在报告记一笔。
- 本文件当前仅完成"读 brief + 读 SKILL.md + 写报告"这一件事，未改代码。
