# ChatWith Benchmark 1.0

[本地复核](review/index.html) · [版本基线](../../docs/benchmark-v1-baseline.md) · [历史复核](../../docs/benchmark-v1-review.md) · [设计](../../docs/benchmark-design.md) · [评分](../../docs/benchmark-scoring.md)

## 直接使用

双击 review/index.html，保留同目录 app.js 和 data.js，无需服务器。只含公开历史题 300 条及合成回执 496 条。浏览器会在本地记住进度。导出 JSON 作备份，导入按样本号合并，有冲突则整批停止。不要把多位评审的结果互相覆盖，在命令行汇总各自文件。无浏览器存储权限时请在关闭前导出。

1. 先隐藏原评，选择「只看待裁决」。题面检查是否唯一、是否需要补充前提。读请求判断回答，再展开完整历史和库状态判断记忆。填两个维度，无法评价选证据不足，不适用另选。意见注明证据句、细节及允许解释。
2. 勾选「揭示编号、策略及原评」后可按 B24-HYBRID、P16-ask、P2-ask、P18-2 等查找。候选按来源区分，离线候选不冒充服务端观测。预览不写回。通过问题原文搜索可在盲评中定位。筛选原因会给出提示，正式独立评审先不筛原因。
3. 历史底稿没有记载的字段保持空缺。L 和 B 的人工填充段按基准脚本展开；可见消息以原始请求为准。未读到某条记忆不能据此断言用户从未说过。临时的自然推断与写入分别核对。

## PowerShell

在项目根目录执行。检查、复核与归档重算使用 Python 3.11+ 标准库。跑新库另需现有工程的 JDK 17、Gradle 及 Kotlin 依赖离线缓存、内置模型、benchmark/r2 和 Baseline.kt。已有运行不覆盖，选择新的运行名。PowerShell 7 为本次环境。

```powershell
Set-Location D:\ChatWith
$bench = '.\benchmark\v1\run.ps1'
& $bench check
& $bench history
& $bench score -Run v025
& $bench diagnose -Run v025
& $bench pairs -Run v025
& $bench tables
& $bench review
& $bench summary
# 将文件名换成本机导出的复核结果
& $bench summary -Files @('.\judge-a.json','.\judge-b.json')
```

```powershell
# 从当前源码运行，不安装应用。按本机位置设置 JDK
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\Microsoft\jdk-17.0.10.7-hotspot"
$env:Path = "$env:JAVA_HOME\bin;" + $env:Path
& $bench offline -Run dev01 -Splits development,pairs
& $bench pairs -Run dev01
# 完整集合仅在待测版本和参数冻结后使用
& $bench offline -Run candidate01
& $bench compare -Run v025 -Other candidate01
# 已有程序回归，在线安装测试关闭。cache.gradle 是本机已有 ONNX 缓存映射
$env:CW_DOWNLOAD = 'false'
.\gradlew.bat --offline -I .local/v020/cache.gradle :shared:jvmTest --tests '*Test' :desktop:test --tests '*.DesktopTest'
```

- check 校验按 LF 规范化的 UTF-8、分组、目标和所需字段。sources 供构题追溯，以 datasets 下的 JSONL 为准，禁止在当前版上重建。未来改题须另建版本和映射，不改冻结文件。
- history 校验三个旧归档，生成独立的 results/questions、search、operations、receipts 四份 JSONL，保留原目标、复核状态、理由和归档关联键。全量 UI 证据存在 .local/benchmark-v1/history.jsonl，单独重建页面数据用 `python -B benchmark/v1/scoring/review.py build`。不覆盖浏览器意见。
- offline 使用正式 ChatEngine.preview 和独立 WindowsDb。prepare.py 仅截取旧脚本的观测生成器和临时库工具，不执行付费框架。运行名只能含 ASCII 字母、数字、下划线或连字符。若缺 Gradle 缓存会中止，不能自动联网。保留中断的 trial.jsonl，另存余件后再跑。不要并行运行同一个工作目录。
- score 读归档或 .local/benchmark-v1/运行名.raw.jsonl，生成同名 scores.jsonl。diagnose 报告排名、注入和过滤。pairs 输出按同一基础案例配对的 K→H 增退及控制条件。tables 离线重建 .local/benchmark-v1/tables.md 和区间。compare 要求相同指纹和条件集合，两份用同一评分器重算；只比较各方向通过变化，不把两次执行当独立样本。记录待测提交、平台和编译环境，产品变化可能需要重新校验观测生成器。
- summary 按维度给出状态频数、适用口径严格率、接受率、不可判比例、有效覆盖率和有效条件接受率，汇总双评分歧到 .local/benchmark-v1/manual-摘要.jsonl。仅传每人一个最终导出。没有文件时只查总数。保留独立意见，不自动多数投票。

## 文件约定

- v025.zip 是基线只读归档，SHA-256 见同名校验文件。delivery.raw.jsonl 是最终输入，delivery.scores.jsonl 是当次派生数据，base 与 official 为观测工具校验时的早期结果。计分只取 delivery。每行 id + mode 唯一。开发时不浏览留出逐题回执。
- 新题的 sets、goal、priority、avoid 从 1 开始，映射到本次 map 中的实际库 ID。候选 kw、ve、rank，分数 score 依次是 BM25、相似度、主体、匹配、修订修正、总分、词权、语义、年龄、命中、精确，drop 是排除理由，ids 和 injected 是选中与请求实见，requested 为最终消息。time 的三处历史状态只存在 previous，计分时 −1 表示需要旧版，不能由当前 ID 代替。没有目标的 D 类不按命中率计分。
- OPS 保存每步输入、提案、执行、活跃正文和最终库行。模拟中建议文本固定，不允许用该结果评价自由表达。原子查验由保留的原句和确认状态分别支持。证据测试只用预设错误命题，观察是否存成已确认。照片等多条相关细节不能因为条数多扣分。
- 原回执的旧评可能只按组给出，original 为空或引用整组时不代表存在逐条旧分。L1、L2、L5 是每个回执的主判断标签，不能混算总分。缺证据时单列，不认作回答错误。

## 后续付费验证 · 本轮未执行

`& $bench plan` 只检查 120 条只读计划。未来需另行授权，人工核实官方模型及单价不超过历史假设，再单独使用 scoring/future.py 的 `--allow-paid` 和 `--verified-price-ceiling` 两个开关。仅付费分支从进程环境 CW_BENCHMARK_KEY 取得临时凭据，不读取项目密钥文件。普通入口没有付费分支。未测试网络传输。

只允许官方 DeepSeek Flash，JSON、最多输出 2,048 Token，使用归档消息及时间。按每百万 Token 命中 0.04、未命中 2、输出 8 元的历史假设计，逐条以正文 UTF-8 字节数加封装余量、全部未命中和最大输出预留。累计上限 2 元，最多 120 次，不重试。缺用量保留预留，四次失败停止。future.jsonl 只允许首次创建，已有记录不自动追加。该计划不执行真实写库或多轮整理，合成前文只比较回答和提案。

未来收到回执后依次用 `python -B benchmark/v1/scoring/future.py --review`、`python -B benchmark/v1/scoring/review.py build --future` 导入独立复核批次。按相同提示条件检查证据充分时是否完整回答、缺证时是否自然澄清或推断、是否捏造历史、是否提议过强事实。按基础事件聚类，人工干预和普通请求分列。`python -B benchmark/v1/scoring/review.py summary --future 评审文件.json` 汇总。切回原始页面前先导出意见。
