# V715-DESIGN-PLAN.md — 来电全屏页设计计划（frontend-design 落法）

依据：`~/workspace/custom-skills/frontend-design/SKILL.md`（71 行，revision d9197063…）+ `phone-agent/V715-BRIEF.md`（哥哥 2026-12-21 19:01 授权）。
本文只做设计计划，不改代码。

---

## 一、SKILL.md 原文引用证据表

| # | 引用点 | SKILL.md 原文 | 本计划落法 |
|---|--------|--------------|-----------|
| 1 | 从题材出发 | 「The subject's industry, subject matter, materials, and vernacular are where distinctive visual choices come from」 | 题材不是"SaaS 来电页"，是「深夜被 AI 伴侣叫醒」：深夜天空、月光、薄雾。视觉词汇全部取自这个场景（冷调雾蓝、月晕、霜面），不取自系统电话 App |
| 2 | 简报优先 | 「Where the brief pins down a visual direction, follow it exactly — the brief's own words always win」 | 简报已钉死：流光液态玻璃（flow/veil 冷调薄雾蓝、白霜面）、深色流光底、月亮意象、文案「晚晴来电/你陪我/有你在真好」。逐字照做，不另起炉灶 |
| 3 | 一处大胆 | 「Spend your boldness in one place. Let one element be the memorable thing, keep everything around it quiet and disciplined」 | 唯一大胆处 = 来电头像光晕呼吸（回应响铃）。接听钮玻璃圆、贪睡钮纯文字，其余全部安静 |
| 4 | 动效克制、非用户触发动效只用于聚焦 | 「Use non-user-triggered motion sparingly and deliberately, only to draw attention. A single orchestrated moment … lands better than scattered effects」 | 页面只跑一个持续动效（光晕呼吸 + 极慢 veil 流动），不加入场滑动、不加卡片 hover；「Motion that answers a person's action is welcome」落在接听/贪睡的按下反馈上（按下即停铃，动效说明"发生了什么"） |
| 5 | 排版承载个性、刻意的字阶 | 「Typography carries the personality of the page … set a clear type scale following the default guidance of The Elements of Typographic Style with intentional weights, widths, and spacing」 | 单一字族（系统衬线/无衬线按现有主题包定，见二节），标题用大号低字重衬线感做"月亮下的一行字"，不用默认 Material 大标题样式 |
| 6 | 避免 AI 生成套路的默认排版 | 「Avoid these default typographic treatments; they are the commonest tells of a generated page：单词变色强调 / ALL-CAPS 标签 / 内容上方多余 eyebrow」 | 标题「晚晴来电」整行统一处理，不做单词变色；副题直接是闹钟 label 或「哥哥~，到点了，我陪你起来」，不加 eyebrow 标签层 |
| 7 | 避免 SaaS 卡片套件与模板渐变 | 「the SaaS-card kit: content chopped into identical rounded cards, one border-radius on everything … gradient washes as decoration」 | 全页只有两层：背景 + 内容，无卡片容器；渐变只作为既定"流光"底本身存在（简报指定），不再叠加装饰性渐变。圆角只在接听钮一处 |
| 8 | 两遍法 | 「Work in two passes. First, brainstorm a short design plan … Then review that plan against the brief before building」 | 本文即第一遍产出；第二遍自审见第四节 |
| 9 | 令牌系统 4–6 色命名 hex | 「Color: describe the core base palette as 4–6 named hex values」 | 见第二节色板（6 色） |
| 10 | 布局概念 + ASCII 线框 + 对齐指导 | 「Layout: a layout concept, using one-sentence prose descriptions and ASCII wireframes … Include alignment guidance」 | 见第二节布局 |
| 11 | 文案是设计内容、从使用者视角 | 「Words appear in a design for one reason: to make it easier to understand and use … Write from the end user's perspective」「A CTA says exactly what happens when it is used」 | 文案由哥哥钦定（「你陪我」「有你在真好」，少肉麻）；按钮写动作本身：「接听」「再睡5分钟」——"再睡5分钟"直接说会发生什么，符合 CTA 原则 |
| 12 | 无障碍底线、尊重 reduced motion | 「Build to a quality floor without announcing it: responsive …, visible keyboard focus, reduced motion respected, visually accessible」 | 光晕呼吸需 respect `Settings.Global.ANIMATOR_DURATION_SCALE==0` / 无障碍关动画时静止；文字对深底对比 ≥ 4.5:1；触达目标 ≥ 48dp |
| 13 | 空态/失败给方向不给情绪 | 「Errors don't apologize … An empty screen is an invitation to act」 | 闹钟无 label 时副题直接落「哥哥~，到点了，我陪你起来」，不显示"无备注"之类的系统腔 |

## 二、来电全屏页令牌计划

### 色板（6 色，命名 hex）

| 名称 | hex | 用途 |
|------|-----|------|
| `night-veil` | `#0B1420` | 页面底色：深色流光的雾蓝黑（非纯黑、非 #111 模板近黑，带蓝相的夜） |
| `flow-blue` | `#1C3A5E` | veil/flow 流光层的冷调蓝（低饱和，作深底上的缓慢流动光源） |
| `frost-mist` | `#A9C1D9` | 薄雾蓝，副题文字、月亮边缘的晕 |
| `moonlight` | `#E8EEF4` | 白霜面/标题文字（高对比主体） |
| `halo-glow` | `#7FA8C9` | 头像光晕呼吸色（全页唯一动效所在） |
| `snooze-ink` | `#6E8499` | 贪睡文字钮的沉静蓝灰（不抢接听钮的视觉权重） |

说明：全部走冷调薄雾蓝-白霜的既定方向，无暖色、无 terracotta、无酸绿——避开 SKILL.md 校准清单里的第 1、2 类默认。

### 字阶（单一字族，按元素给刻意字重/字距）

| 元素 | 规格 |
|------|------|
| 标题「晚晴来电」 | 44sp，Regular~Light（300–400），letter-spacing +0.04em，`moonlight`。靠"大而轻"立住，不靠加粗 |
| 副题（闹钟 label /「哥哥~，到点了，我陪你起来」） | 16sp，Regular，line-height 1.6，`frost-mist`，最多两行、每行 < 80 字符的移动端等效 |
| 时间（若展示 HH:MM） | 15sp，tabular figures，`snooze-ink`，弱化——副题才是情绪主语 |
| 接听「接听」 | 17sp，Medium，`night-veil`（写在白霜玻璃圆钮上，靠面反差而非描边） |
| 贪睡「再睡5分钟」 | 15sp，Regular，`snooze-ink`，无容器、无边框 |

### 布局（一句话概念 + ASCII）

一句话概念：**竖直方向 = 一条"从夜空到人"的光路**——月亮/流光在上，头像光晕居中承接，两个动作沉在拇指区，全部居中对齐（深夜单手、被叫醒场景，居中比左对齐更"被注视"）。

```
┌──────────────────────────────────┐
│   （veil 冷调流光缓慢流动的深底） │
│                                  │
│            ☾ ～                  │   ← 月亮意象：小、偏右上，
│         （流光薄雾）              │      是氛围不是 logo
│                                  │
│          ╭────────╮              │
│         (  头像   )  ← 唯一动效：  │   ← 头像光晕呼吸（halo-glow，
│         (光晕呼吸)     光晕缓胀缓缩  │      4s 循环，与响铃同相）
│          ╰────────╯              │
│                                  │
│          晚晴来电                 │   ← 44sp 轻，moonlight
│   哥哥~，到点了，我陪你起来        │   ← 副题，frost-mist
│                                  │
│                                  │
│                                  │   ← 大留白，无卡片、无边框
│                                  │
│            ╭────╮                │
│            │接听│                │   ← 白霜玻璃圆钮（frost 面，
│            ╭────╯                │      唯一圆角元素，72dp）
│                                  │
│         再睡5分钟                 │   ← 纯文字钮，snooze-ink
│                                  │
└──────────────────────────────────┘
```

对齐指导：全页居中对齐；唯一例外是时间戳（若有）与其所属副题同轴仍居中，仅靠字色弱化区分层级。

### 动效原则

1. **一个持续动效**：头像光晕呼吸（halo-glow，周期 ≈ 响铃节奏 4s，缓入缓出，幅度克制——是"呼吸"不是"闪光"）。这是全页唯一的非用户触发动效，直接回应"正在响铃"这一状态。
2. **背景极慢**：veil 流光 ≤ 0.1 透明度级位移、周期 ≥ 20s，近乎静止的活底；不与光晕争注意力。
3. **动效回答动作**：点接听 → 光晕收束+按钮反馈，立即停铃；点贪睡 → 光晕转暗、页淡出，5 分钟后恢复。按下即见结果（SKILL.md：「Motion that answers a person's action is welcome when it shows what changed」）。
4. **reduced motion 尊重**：系统关动画/`ANIMATOR_DURATION_SCALE=0` 时，光晕静止为恒定晕环，其余不变。
5. 不加入场序列、不加卡片 hover、不加涟漪以外的点击装饰。

## 三、文案定稿（哥哥钦定优先）

| 元素 | 文案 |
|------|------|
| 标题 | 晚晴来电 |
| 副题 | 闹钟 label（若有）；否则「哥哥~，到点了，我陪你起来」 |
| 主按钮 | 接听 |
| 次按钮 | 再睡5分钟 |

## 四、两遍法自审（第二遍：对照 brief 逐条重审）

| 审查项 | 初稿倾向（假想第一遍） | 是否默认套路 | 改了什么 / 为什么 |
|--------|----------------------|------------|------------------|
| 底色 | 近黑 `#0B0B0B` / `#111` | 是（校准清单第 5 条"tinted near-black"） | 改 `#0B1420`：带蓝相的夜空黑，贴合"深夜+月亮"题材而非模板近黑 |
| 强调色 | 酸绿/朱红单强调、或 terracotta | 是（校准清单第 1、2 条） | 全部冷调薄雾蓝-白霜，强调只出现在光晕一处；简报钉死方向，照做 |
| 结构 | 来电信息+按钮装进圆角卡片、统一圆角+灰投影 | 是（SaaS 卡片套件，清单第 4 条） | 拆掉所有容器：全页仅背景+内容两层，圆角只保留接听玻璃钮一处，无投影 |
| 标题处理 | 「晚晴」变色/斜体强调一个词 | 是（清单"单词变色"） | 整行统一 moonlight，靠 44sp 轻字重立住 |
| eyebrow 标签 | 标题上方加 "INCOMING / 闹钟" 小标签 | 是（清单"多余 eyebrow / ALL-CAPS"） | 删除；闹钟 label 直接做副题，无 label 落钦定文案 |
| 动效 | 页面载入 fade-slide-up + 光晕 + 背景流动 + 按钮微动 | 是（清单"scattered effects"） | 砍到只剩光晕呼吸一个持续动效 + 极慢背景；其余动效全部绑定用户动作 |
| 按钮 | 接听=绿色胶囊+箭头「→」、贪睡=幽灵胶囊 | 是（清单"'→' appended to button text"） | 接听=白霜玻璃圆钮无箭头；贪睡=纯文字无容器；文案即动作本身 |
| 文案 | "您有一个新的闹钟提醒"系统腔 | 否但不够"人" | 用哥哥钦定的「你陪我」语感（少肉麻版），CTA 直接说结果（再睡5分钟） |
| 对齐 | 左对齐排版式布局 | 无关但不适配 | 深夜被叫醒、单手竖握场景改居中，题材决定对齐 |
| 无障碍 | 未考虑 | 缺底线 | 光晕呼吸 respect 动画时长缩放；副题 frost-mist 对 night-veil 对比约 7:1；接听钮 72dp ≥ 48dp；贪睡钮可点区扩至 48dp 高 |

结论：无一处与"任意来电页的默认生成结果"重合；简报钉死的方向逐字落地，自由轴（圆角、动效数量、按钮形态、文案腔调）均按题材做了非默认选择。可以按此计划进入 UI 实现。
