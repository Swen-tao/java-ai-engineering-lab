# Skill Lab

面向 Java 后端开发者学习和实践 LLM 应用工程的一组个人方法技能。把十二组 Prompt 提炼为六个独立 job：问对问题、理解机制、拆解范例、研究证据、验证选择、探索长期方向。它们不是 Prompt 收藏，也不是自动替用户完成所有决策的总控代理。

## 六个 Skill

| Skill / 显式调用 | 什么时候用 | 什么时候不用 | 来源与个人化 |
| --- | --- | --- | --- |
| [`$problem-framing`](../../.agents/skills/problem-framing/SKILL.md) | 目标、问题或隐含前提不清，需要先把问题问对 | 问题已清楚的选型、概念教学、开放式人生探索 | 01 + 07；最多约六问，关注真实目标、约束与低成本验证 |
| [`$concept-learning`](../../.agents/skills/concept-learning/SKILL.md) | 真正理解概念、技术或运行机制 | 最新动态核查、项目拆解、最终选型 | 02；Java-first，双层解释、类比边界、三个理解检查问题 |
| [`$reverse-engineering`](../../.agents/skills/reverse-engineering/SKILL.md) | 从一个具体优秀项目、页面、架构、Prompt、Skill 或流程中拆出可迁移机制 | 泛概念解释、竞争格局报告、直接实现/复刻需求 | 03；实际检查源码或原件，给适合 Java/单人项目的迁移练习 |
| [`$evidence-research`](../../.agents/skills/evidence-research/SKILL.md) | 核查事实、研究演化/格局，或为卡住的问题寻找有证据的跨领域机制 | 仅讲懂概念、仅拆一个实现、直接拍板 | 04 + 05 + 08；一手来源优先，事实与推断分离，研究按需裁剪 |
| [`$decision-lab`](../../.agents/skills/decision-lab/SKILL.md) | 明确目标下做取舍，或把投入想法变成可验证实验 | 问题还没定义、尚未形成选项的职业探索 | 06 + 09 + 10；互补视角与钢人论证，单人、晚上/周末、低成本可逆实验 |
| [`$personal-growth-design`](../../.agents/skills/personal-growth-design/SKILL.md) | 从经历、心流和能量模式生成职业/人生假设 | 明确 A/B 取舍、诊断治疗、替用户作重大决定 | 11 + 12；一次一问、有证据的优势假设、三种五年版本与小步原型 |

所有偏好只是可覆盖默认：Java / Spring 后端背景，正在学习 Spring AI、LangChain4j、RAG、Agent、Tool Calling、MCP、evaluation；个人项目强调单人可落地、时间有限、最小可行和下一行动。用户明确说出的技术栈、目标与时间安排优先。个人探索不被强行限定成 Java/AI 职业。

## 调用与自动发现

仓库级 Skill 放在 `.agents/skills/<skill-name>/SKILL.md`，不是根目录的 `skills/`。Codex 从当前工作目录向上扫描到仓库根目录的 `.agents/skills/`，根据 `name` / `description` 选择何时加载正文。本轮每个 Skill 仅有一个 `SKILL.md`，未配置 `allow_implicit_invocation: false`，保留默认自动选择能力。[官方说明](https://learn.chatgpt.com/docs/build-skills)（核对日期：2026-08-27）。

可直接描述任务，也可显式调用，例如：

```text
$problem-framing 我的 RAG 越做越复杂，先帮我确认真正的问题。
$concept-learning 用我熟悉的 Java/RPC 知识解释 Tool Calling。
$reverse-engineering 拆解这个仓库的工具执行链，提炼可迁移规律。
$evidence-research 核查这段性能宣传，说明来源、日期和结论边界。
$decision-lab 目标与约束如下，比较两个方案并设计本周最小实验。
$personal-growth-design 从我的真实经历开始，探索几种长期方向。
```

自动匹配不是精确关键词开关，也不保证每次完全相同。官方文档说明变更会自动检测；若未显示，可重新启动 Codex 后检查。Skill 不可见、被禁用或同名重复时，应先检查发现状态，而不是继续堆砌 description。本轮未修改用户级配置，也不宣称当前会话的 Skill 列表已经刷新。[发现与配置说明](https://learn.chatgpt.com/docs/build-skills)。

## 推荐组合

| 场景 | 顺序 | 交接材料 |
| --- | --- | --- |
| A：学习陌生 AI 技术，随后深入研究实现 | concept-learning → evidence-research → reverse-engineering | 已理解的概念边界 → 有来源事实与未解问题 → 待读实现 |
| B：架构/产品问题问错了 | problem-framing → decision-lab | 用户确认的问题卡、成功标准、约束与候选方向 |
| C：研究 GitHub 项目是否值得投入 | evidence-research → reverse-engineering → decision-lab | 维护与演化证据 → 真实实现/迁移成本 → 个人适配与实验 |
| D：职业与长期方向 | personal-growth-design → decision-lab | 用户认可的方向假设、价值与现实限制 → 明确 A/B 取舍 |

箭头表示后续需求到来时的阶段交接，不是每次都必须跑完全流程。只加载当前 job 需要的 Skill，延续已有事实和回答，不重复访谈；缺其他 Skill 时直接给交接摘要，不自动安装依赖。解释时必要的事实核对、拆代码时必要的文档阅读，不会自动变成另一份完整报告。

四个易混边界：

- problem-framing **定义问题**；decision-lab **比较已明确的选择**。
- evidence-research **查事实、演化和格局**；reverse-engineering **拆具体案例的机制**。
- concept-learning **帮助理解**；evidence-research **判断说法可信度与发展情况**。
- personal-growth-design **生成和体验可能性**；decision-lab **对具体选项作判断与验证**。

## 为什么是六个

十二个 Prompt 中，01/07 共用问题重构，04/05/08 共用证据与研究，06/09/10 共用决策验证，11/12 共用经历探索。拆成十二个会重复提问与输出；并成一个又会混淆触发条件，给简单学习任务加载整套研究和人生流程。六个 job 保留彼此独立的输入、产物和结束条件。

原图的篇幅 KPI、资历人设和确定性天赋表达没有直接搬入；取舍理由及逐图来源见 [方法卡](source-prompt-cards.md)。多个阶段可以省略不适用模块，不能省略当前 job 的关键证据、边界或停止规则。

## 使用边界与后续维护

- 方法仅支持当前请求，不隐含执行实验、购买、联系他人、部署、提交或发布的授权。
- 仓库只保存可长期复用的非敏感偏好和方法。不把个人经历、健康或财务细节、账户、精确位置和身份资料写成案例、档案或测试数据。
- 六个 Skill 都无需脚本或第三方依赖；联网研究依赖运行环境已有的检索能力，缺少来源必须明示，不以常识补造证据。
- 未来跨仓库使用，可在另获授权后将成熟版本安装/同步到当前环境支持的用户级目录；官方当前列出 `~/.agents/skills/`。不要同时维护不受控的多份同名副本。本轮没有修改任何仓库外 Skill 或配置。[用户级位置说明](https://learn.chatgpt.com/docs/build-skills)。
- [实施与验收记录](validation.md) 包含二十四个正反触发案例、行为抽样和验证局限。先真实使用再按观察到的误触发/遗漏作小幅改进，不为每个偶发案例增添通用禁令。
