# v7.1.2 全局流光液态玻璃补全 brief（逐页逐卡，不许只改主页）

工作区 /home/hatch/workspace/phone-agent。用户真机反馈 v7.1.1：浅色模式设置页卡片仍实白底、UI 没全局应用。上一轮只改了页面级底，漏了卡片层——本轮逐页逐卡核查清单落盘，深浅逐页验收。

## 已定位根因（监工实查，照此修并全面排查同类）
1. `ThemeEngine.kt` basePalette 全部主题 `cardAlpha = 1f`；浅色 MIUIX_MONET `card = Color.White`、MATERIAL_YOU `card = c(240,236,250)`，且 `glass=false`。Monet 动态取色分支 `card = scheme.surfaceContainerLowest, cardAlpha = 1f` 同样实底。
2. `DesignSystem.kt` `museCardFillAlpha`：`if (dark) 1f else if (glass) ... else cardAlpha`——深色卡恒不透明、浅色非玻璃主题恒 cardAlpha=1。`MuseCard` 因此深浅都是实底（深实黑灰/浅实白），只有描边 palette.outline（浅色 alpha 0.10 近乎看不见、MATERIAL_YOU 为 Transparent）。
3. `ThemeEngine.kt` MuseThemeProvider `cardSurface = cardColor.compositeOver(palette.bgBottom)` 把 M3 surface 合成不透明，M3 组件（对话框/抽屉/菜单/ListItem 等）跟随实底。
4. 各页面还有直写 `palette.card.copy(alpha = palette.cardAlpha)` / `palette.card.copy(alpha = 1f)` / `colorScheme.surface*` / `Color.White` / 实黑底的卡片与列表（grep 全仓逐处核）。

## 目标口径（深浅两模式、所有页面）
- 所有卡片/列表分组/抽屉/对话框/菜单/状态卡/诊断卡/设置分组卡：半透明玻璃底（透出流光/壁纸地面层）+ 高光描边（浅色用白色高光+细边、深色用白 alpha 描边，两模式都看得见），去除实白/实黑。
- 透明度保可读：浅色卡 alpha 约 0.55–0.72、深色约 0.55–0.75（可结合 blur/cardOpacity 滑杆既有口径，滑杆仍须真实生效）；文字对比度不许崩。不要透到看不清，也不要 0.9+ 假玻璃。
- 统一走既有材质：优先修 `MuseCard`/`museCardFillAlpha(V70)`/palette 令牌这一层让全仓受益，再逐处修直写实底的卡片；能用 LiquidGlassBox 的顶/底胶囊、抽屉保持。不要新造第二套样式。
- M3 colorScheme 的 surface/surfaceContainer* 等也要半透明化或与玻璃口径一致（注意 M3 某些组件对 alpha 的处理，逐个验证对话框/下拉菜单/底部弹窗不出现实白块）。
- 预览缩样（V70ThemeSettingsUi 的手机预览）是预览图，保留其代表真实主题的画法，但若预览卡与真实卡口径不一致需同步说明；强调色圆点/徽标/状态点等小控件实色保留。
- 不碰 chmod 444 锁定文件；不改包名/模块 id；无新增对外连接；凭据不硬编码。

## 逐页逐卡清单（落盘 V712-GLOBAL-GLASS-REPORT.md，逐项打勾）
逐页核查并在报告列表：页面 | 卡片/列表组件 | 改前底色(alpha) | 改后底色(alpha)+描边 | 深/浅截图文件。
至少覆盖：AiChatUi（气泡/状态卡/顶底胶囊）、ChatDrawer、SettingsUi 全部分组、V70ThemeSettingsUi、HomeUi/Library、SearchUi、ChatDiagnosticsPage、KeyPoolDiagnostics、AgentSections、TrustSection、WishPairingSections、TailscaleSection（只读锁定则注明其卡片走的公共组件）、RootUi 各二级页（执行环境/能力清单/诊断）、OssUi、ReplyUi、ChatComponents、DesignSystem 公共组件（MuseCard/按钮/输入/菜单/对话框）。
grep 全仓 `background(`、`containerColor`、`palette.card`、`colorScheme.surface`、`Color.White`、`Color.Black`、`Surface(`、`Card(` 逐处判定：实底改玻璃 / 小控件保留（注明理由）/ 预览保留（注明）。

## 截图逐页验收
扩展截图门（新增 V712ScreenshotTest 或扩 V705ScreenshotTest，不要破坏原有）：至少渲染 设置页、抽屉、聊天主页 三页 × 深/浅 = 6 张，输出 screenshots-v712/{settings,drawer,chat}-{dark,light}.png。JVM 玻璃胶囊白条是已知假象，报告注明；但卡片半透明透出流光在 JVM 图上应可辨（浅色卡不再纯白实块）。能加的页面尽量加（外观页/诊断页），加不了的在报告说明原因并靠清单+代码核查。
注意：截图测试构造页面需要的假数据/控制器，参考 V705ScreenshotTest 与既有单测的构造方式；不要为了截图改生产逻辑。

## 单测与版本
- 更新受影响单测断言（V64DarkHierarchyTest、V70ThemeSettingsTest 等钉住 cardAlpha=1/深色不透明的断言，改成新玻璃口径并说明）；全量单测跑过。
- 版本升 7.1.2（Cargo.toml version 与随之的 versionCode 7102000，核对 build.gradle.kts 的版本校验口径）。
- 本步只改代码+清单+截图测试落盘，不打包（监工下一步单独打包验收）。小步落盘：先公共层（palette/MuseCard/M3 scheme），再逐页直写实底，最后截图测试与单测断言；每步在报告记一笔。

## 追加鞭策（17:01）
- 抽屉里面也没改：ChatDrawer 抽屉面板/会话列表项/分组头逐项改玻璃，清单单独打勾，截图含 drawer 深浅。
- 节点状态展开卡仍实白底（真机图）：HomeStatusCard/节点状态展开卡在浅色下实白，必须半透明玻璃+高光描边，深浅都核；它内层的 palette.card 半透明底/渐变遮罩逐层查，任一层实白都算没改。
- 顶栏文字重叠（真机图）：聊天顶栏标题/副标题/节点状态药丸/新建按钮文字重叠，修避让（标题省略、药丸不压标题、dock 高度与展开卡 topPad 一并核），截图 chat 深浅验收。

## 追加（17:03，性能充裕不缩水）
- 顶栏实时模糊：顶栏通透导致下方文字透上来与顶栏文字重叠。顶栏/底栏玻璃必须真 Haze 实时模糊+折射（内容滚到顶栏下方时模糊），不是静态半透明贴图；聊天列表/设置列表滚动内容要作为 hazeSource 被顶栏采样。深浅都验，报告写明采样链路。
- 玻璃触摸反馈动效：全部可点玻璃元素统一按压反馈——按压缩放（约0.97）+高光流动、松手弹簧回弹（spring 物理），真实玻璃质感。做成公共 Modifier/组件层统一接入（卡片行/按钮/胶囊/抽屉项/设置行），不要逐个手写不一致；不破坏既有点击/长按/震动。
- 节点状态卡间距：展开卡与顶栏约 10px 协调间距（约 4dp 量级，按真机密度换算说明），不重叠也不拉太远；上一轮 104dp 若太远回调，报告写明最终间距数值。
- 出包门槛（用户指令）：逐项清单全打勾 + 深浅逐页截图验收通过才打包；没改好别出包。
- 转场卡顿排查：点二级/三级页面转场动画中间卡顿，查预测返回手势冲突/代码冗余/重组开销（玻璃模糊层转场中重建、首帧大列表重组），修流畅；报告写根因与改法。
- 两机适配：节点卡透明重叠在 MIX4 出现、小米10 不出现但间距过宽。间距自适应约10px（按密度/顶栏实际高度计算，不写死大 topPad），卡片玻璃真模糊不透字（Haze 采样，不许文字透上来重叠）。
- 气泡玻璃：用户消息气泡与 Muse 回复气泡都加液态玻璃质感（半透明+高光描边+模糊，深浅都核，文字可读）。
- 语音条（用户确认本轮一块加）：Muse 回复可附语音条，点按播放、波形+秒数；仅用户要求时才发，平时纯文字。App 侧：消息模型兼容语音附件（音频文件/时长/波形数据）、气泡内语音条 UI（玻璃质感、播放/暂停、进度）、播放器（MediaPlayer/ExoPlayer 既有依赖优先）；云端发送链路能把音频送达 App（走既有私密频道附件机制，不新开对外连接）。做真功能不留样子货；清单单独打勾，截图含语音条气泡（可用假数据渲染验收 UI，真实播放真机验）。

## 审美注入（Anthropic frontend-design skill，2026-12-20 安装）
来源：anthropics/skills `skills/frontend-design`，已装 `~/workspace/custom-skills/frontend-design/SKILL.md`（Apache-2.0）。方向不变：流光+液态玻璃是本 brief 钉死的方向，照做；以下只管避模板感与质感纪律，冲突时 brief 原文优先。
- 大胆只花一处：流光玻璃是记忆点，其余安静克制；删不服务 brief 的装饰（多余渐变洗、统一灰影、处处高光）。
- 避 SaaS 卡片套件：不要所有卡片同一圆角/同一阴影/同一 alpha 不分层级。按层级分圆角与玻璃浓度：顶/底胶囊最透最亮，内容卡次之，分组容器最静；描边强度随层级递减。
- 结构即信息：描边/分隔/分组头只编码真实层级，不做装饰性 eyebrow、全大写标签、编号（非序列不用 01/02）。
- 字体带性格：明确字阶（标题/正文/辅助的权重与字距），行长克制；不靠单字变色/斜体制造重点。
- 动效只回应操作：按压回弹、展开、转场说明发生了什么；非用户触发的漂移/入场克制，不每卡 fade-slide。流光漂移是背景氛围，保持缓慢低对比，不抢文字。
- 两遍法自检：改前先写紧凑令牌计划（4–6 色、字阶、层级圆角/alpha 梯度），对照 brief 查哪处像通用模板默认就改哪处；截图验收时按此自批，报告写明改了什么为什么。
- 文案是设计：中文 plain 表达、动词明确、同一动作全程同名；空/错状态给方向不卖萌。
