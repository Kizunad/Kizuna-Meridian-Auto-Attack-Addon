# 仓库协作约定

- 本仓负责 Minecraft Java 版 26.2 的自动攻击：玩家打开开关后，战斗架势里左键由客户端选目标，服务端用功法框架的 `TechniqueSelector`（生物选式的同一个 `choose`）替玩家挑一式，再走战斗界面数字键同一条施放路径。
- 自动攻击只替玩家挑式和按键：能不能出、费用、冷却、伤害、承接全由功法服务和身体宿主裁定。不加伤害、不打折、不改费用，不另写评分。
- 给玩家造选式情境的 `SelectorReadout` 留在本仓，只读功法库和 Framework 的公开接口；不改功法库，不依赖 Humanoid。
- 只用战斗界面仓的公开口子（左键占用、锁定目标、按键回执、`CombatFabric.press`），不读它的内部类；左键互斥由战斗界面的左键登记处理，不直接问连招开没开。
- 设置页是连招窗口里的一页（入口 `meridian_combo_page`），只用连招仓 `client.api` 包。连招只在客户端装，本仓两端都装，所以对连招和 Inventory UI 只编译时依赖、不写进 `depends`：写了专用服务器起不来。
- 第一人称不改玩家视角（用户定），只有越肩才请求转向。
- 本地设置 `AutoAttackSettings` 只会缩小客户端选目标的范围，服务端不信任也不读取它。
- 选目标规则 `TargetChoice` 是纯 Java，带单测；服务端开关是游戏规则 `meridian_auto_attack:auto_attack`。
- Human 只在测试源码集作编译依赖（GameTest 里开脉、补真元），主代码不引用。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。文档唯一编辑源为 `docs/wiki/`，README 仅作入口。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0，保留第三方许可。

## 构建和测试

构建、测试一律走工作区的 `kz`（`~/Code/Kizuna-remote-session/scripts/kz`），不直接运行 `./gradlew`。细则以 `~/Code/Kizuna-remote-session/handoff/codex-worker-rules.md` 为准，动手前先读。

- 单测、GameTest 与构建：`kz test ~/Code/<本仓的 worktree>`（要带战斗界面的 worktree 时加 `--with`）
- 客户端测试：`kz client ~/Code/<本仓的 worktree> auto-attack`
- 不提交、不推送；在自己的 worktree（`~/Code/wt-*`）里改，不改主目录。
