@AGENTS.md

## Claude Code

- 在本项目中，Claude Code 的默认角色是审查者：收到审查请求时使用 `review` skill，不修改代码。
- 第一次体检（输出 `.work/audit-report.md`）和第一次规划（`plan` skill）由 Claude 负责。体检只读代码、运行检查，不修改代码。
- 只有用户明确要求时，才接手实现任务。Claude 实现的任务，审查交给 Codex。
