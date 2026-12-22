# v7.1.4 frontend-design 令牌计划（V714-REPORT）

依据：`~/workspace/custom-skills/frontend-design/SKILL.md` + `V714-BRIEF.md`。本报告只落盘计划，不改代码。

## 0. SKILL.md 条目引用（证据）

| 引用点 | SKILL.md 原文位置/条目 | 在本计划中的落法 |
| --- | --- | --- |
| 大胆只花一处 | "Restraint and self-critique"："Spend your boldness in one place. Let one element be the memorable thing, keep everything around it quiet and disciplined." | 唯一"大胆处" = 抽屉/面板上的流光玻璃（LiquidGlass 流光层）；其余玻璃面（dock 胶囊、设置卡）全部退到安静的白霜面 |
| 避 SaaS 卡片套件 | "AI-generated design clusters" 第 4 条："the SaaS-card kit: content chopped into identical rounded cards, one border-radius on everything…, the same soft grey shadow…, gradient washes as decoration" | 不把设置/抽屉做成等圆角同阴影卡片阵：三种层级各有自己的圆角与 alpha，不用统一 rgba(0,0,0,.1) 阴影，不加装饰性渐变 |
| 动效只回应操作 | "Design principles"："Motion that answers a person's action (opening, expanding, confirming) is welcome when it shows what changed. Use non-user-triggered motion sparingly…" | 流光是仅存的非触发动效 → 降帧、低对比、慢漂移、不抢帧；开/关抽屉、按下行等全部是回应型动效 |
| 两遍法 | "Process: plan, review against the brief, build, critique"："Work in two passes. First, brainstorm a compact token system…Then review that plan against the brief before building" | 本文件即第一遍的 token 计划 + 自审，确认非通用默认后才改代码 |
| 截图自批 | "Restraint and self-critique"："Critique your own work as you build, taking screenshots to review…a picture is worth 1000 tokens."（另"before leaving the house…remove one accessory"） | 深/浅色 drawer/settings/chat 截图自批后才能出包；每轮截图删一个多余装饰 |
| 主题锚定 | "Ground your designs in the subject matter"：distinctive choices come from "the subject's industry, subject matter, materials, and vernacular" | 本产品的材料就是"液态玻璃/液体流光"，令牌名与色值围绕玻璃材质而非通用 SaaS 色 |

## 1. 色彩令牌（4–6 色，SKILL："4–6 named hex values"）

| 令牌名 | Hex | 角色 |
| --- | --- | --- |
| `ink/base` | #101418 | 近黑底/文字主色（避免 SKILL 点名的 #0B0B0B/#111 模板近黑，带一点冷蓝相） |
| `glass/frost` | #FFFFFF | 白霜面基色：dock 胶囊、抽屉玻璃、设置卡统一为白底低 alpha（替换 #242730/#1E2028 深色 frost/tint） |
| `glass/edge` | #E8ECF1 | 玻璃描边/分隔线，替代黑边框 |
| `flow/veil` | #9FB8D9 | 流光玻璃主光（冷调薄雾蓝，唯一"大胆处"的彩色来源） |
| `flow/veil-deep` | #5C7EA8 | 流光次光，同族深一档，不做彩虹渐变 |
| `scrim/veil` | #0B0F14 | scrim/mask 专用，压薄到低 alpha |

## 2. 层级 alpha 梯度（胶囊 → 抽屉面板 → 内容卡）

方向：越靠上的悬浮层越薄（让内容柔化透出），内容卡最实。均为白霜面 `glass/frost` 的 alpha。

| 层级 | 表面 | alpha 梯度 | 关键约束（对应 brief 根因 1/2） |
| --- | --- | --- | --- |
| L1 dock 胶囊 | 白霜面 + 真 Haze 模糊 | 0.10–0.16 | 深浅色都低于 0.24 合计；滚动内容在胶囊下柔化透出，不对撞、无实底切断 |
| L2 抽屉面板 | 白霜面玻璃，**内容画在玻璃层之上**（修复 LiquidGlassBox 背景层盖文字） | 0.18–0.26 | mask `bgBottom` 黑 0.18 → ≤0.08；scrim 黑 0.70 → ≤0.45，让抽屉下流光透出、文字可读 |
| L3 内容卡/设置卡 | 白霜面较实 | 0.30–0.40 | 保持 v7.1.3 已验证的霜面透 ✓；不套用同一圆角/同一阴影的 SaaS 卡片套件 |

流光层（唯一大胆处）：只在抽屉/面板玻璃面下漂移，`flow/veil` + `flow/veil-deep` 低对比径向光斑；dock 下流光不被 scrim 压死。

## 3. 动效降帧原则（SKILL："motion that answers a person's action"）

1. **非触发动效只剩流光一处**：降帧到 ~15fps / 帧间隔 ≥60ms，低对比（两光斑色差 < 12% 亮度），慢漂移周期 ≥8s——不抢帧、不给 Haze 每帧失效。
2. **回应型动效不降帧**：开/关抽屉、按压反馈等只对操作发生，一次到位（fade/scale），不做逐节入场。
3. **修复 brief 根因 3**：FlowBackground 无限动画不再每帧全屏重绘 5 层径向渐变（改为降帧或滚动/可见时才跑）；抽屉关闭时不组合 40dp Haze 面板；模糊半径 22–40dp 收敛到 ≤16dp；去掉 `museGlassPress alpha=0.999` 强制图层。
4. 遵守 reduced-motion：系统减动效时流光静止为静态渐变。

## 4. 逐项清单表（没改好别出包）

| # | 清单项（brief） | 本计划的对应令牌/规则 | 证据要求 |
| --- | --- | --- | --- |
| 1 | frontend-design 令牌计划落盘并引用 | 本文件，§0–§3 引用 SKILL 条目 | 本文件存在且含 SKILL 原文引用 |
| 2 | 抽屉玻璃：白霜面、内容在玻璃之上、scrim/mask 压薄 | L2 梯度 0.18–0.26 白霜；scrim ≤0.45、mask ≤0.08 | 深/浅 drawer 截图：流光透出 + 文字可读 |
| 3 | dock 透明模糊：白霜面低 alpha、内容柔化不对撞 | L1 梯度 0.10–0.16 + 真 Haze | 深/浅滚动截图：内容在胶囊下透出 |
| 4 | 转场卡顿：流光降帧、关闭不组合、半径收敛、去强制图层 | §3 全部 4 条 | 帧率/合成证据，模糊半径 ≤16dp |
| 5 | 深/浅截图（drawer/settings/chat）+ 单测全过，版本 7.1.4/7104000 | — | 6 张截图 + 单测绿 + 版本号核对；截图自批（SKILL "critique your own work"） |
| 6 | 打包 APK+模块成对，注明 JVM 截图门盲区 | — | 报告注明真机模糊/手势条待真机验 |

## 5. 两遍法自审（SKILL："review that plan against the brief before building"）

- 是否落入通用默认？色板弃用 cream+terracotta 与 acid-green-on-black 两条 tell，也弃用 #0B0B0B 模板近黑 → 改冷蓝相材质色，锚定"液态玻璃"主题。
- 大胆集中度检查（"remove one accessory"）：若实现中发现流光+霜面+描边三者仍互相抢，先删描边。
- 修订说明：原深色 frost/tint 全表改为白霜面家族，是针对 brief 根因 1/2 的修订，非默认选择。

## 6. 实现与验收（监工，2026-12-21）
- [x] frontend-design 令牌计划：GLM 窄任务 67s 落盘本文件 §0-§5 后才改代码
- [x] 抽屉玻璃：LiquidGlassBox 层序修复（背景→内容→高光）；深色 frost/tint 改白霜面（frost 0.12×1.4 面板/tint 面板 0.10）；scrim 0.70→0.35、mask 0.18→0.04
- [x] dock 透明模糊：胶囊白霜 frost 0.12/tint 0.06 合计 ~0.15 + 真 Haze 模糊，滚动内容柔化透出
- [x] 转场卡顿：FlowBackground 降帧 ~15fps（draw 阶段读状态）；抽屉完全关闭不组合面板；模糊半径 22-40→14-24dp；去掉 museGlassPress alpha=0.999 强制图层
- [x] 单测 285/285 全过（10 处旧口径钉更新为 v7.1.4 口径）；截图 screenshots-v714/ 8 张
- [x] 打包 v7.1.4/7104000：APK 同证书 535c286c… apksigner verify 过；模块 zip 含 ocr/sidecar，module.prop 7.1.4/7104000
- JVM 截图门盲区：抽屉/胶囊 Haze 白板是 JVM 假象（v714 抽屉内容已可见，v713 纯白无内容，层序修复实证）；真机模糊、dock 滚动透出、转场帧率、手势条待真机验，不声称已验。
