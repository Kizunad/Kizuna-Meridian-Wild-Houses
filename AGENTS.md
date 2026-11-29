# 仓库协作约定

- 本仓负责 Minecraft Java 版 26.2 的野外聚落：柴家村（荒村）和饮马驿站（官道驿站）的结构模板、世界生成和位置登记。剧情、生人、交易等内容由各自的内容附属调用本仓的只读查询，本仓不依赖剧情或任何 Meridian 内容仓。
- 模板放在 `src/main/resources/data/meridian_wild_houses/structure/`，改模板后同步核对结构 JSON 里的门位和驿站各屋范围（单测 `TemplateCatalogTest` 会查）。地名、人名照规划 40 的版权边界一律原创，不得出现原著地名。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- 生成几率、间距、屋数、坡度、避让范围都写在 `data/meridian_wild_houses/worldgen/` 的 JSON 里，不在代码里写死。登记只增不删，只在服务端主线程读写。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。代码按读取、校验、计算、请求、结果展开，命名、换行和注释密度与相邻代码保持一致。
- 文档唯一编辑源为 `docs/wiki/`，README 仅作入口。交付执行单测、Fabric GameTest、Xvfb 客户端实拍、文档引用检查和 `git diff --check`。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0，保留第三方许可。

## 构建和测试

构建、测试一律走工作区的 `kz`（`~/Code/Kizuna-remote-session/scripts/kz`），不直接运行 `./gradlew`。细则以 `~/Code/Kizuna-remote-session/handoff/codex-worker-rules.md` 为准，动手前先读。

- 单测、构建和服务端 GameTest：`kz test ~/Code/<本仓的 worktree>`
- 要带上别的仓的 worktree 一起测：每个加一次 `--with ~/Code/<那个仓的 worktree>`
- 客户端实拍：`kz client ~/Code/<本仓的 worktree> settlements`
- 要自己写 Gradle 参数时：`kz gradle ~/Code/<本仓的 worktree> -- <参数>`
- 不提交、不推送；在自己的 worktree（`~/Code/wt-*`）里改，不改主目录。
