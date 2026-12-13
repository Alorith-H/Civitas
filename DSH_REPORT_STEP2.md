# DSH 第 2 步短报告

- 状态：完成。
- 新增纯逻辑包：`src/main/java/com/civitas/ai/core/`（无 Minecraft/NeoForge import，默认 `ControlMode.LEGACY`）。
- 新增测试：`src/logic/java/com/civitas/ai/core/LogicCoreTests.java`；`build.gradle` 新增 `logic` sourceSet、`logicCore` 任务。
- 测试：
  - `.\gradlew.bat --offline logicCore`：退出 0，10/10 组、433 条断言通过。
  - `.\gradlew.bat --offline regression`：退出 0，回归全部通过。
  - `.\gradlew.bat --offline check`：退出 0。
- 未做：未接世界、未移动实体、未认领真实任务、未改存档、未切换 NEW；未开始第 3 步导航/攀爬；未 commit/push；未开客户端；未读写 API key。
- 旧改动：6 个 Java 文件与 `make-civitas-warm.py` 的 SHA-256 前后一致，未提交改动原样保留。
- 详细报告：`docs/Civitas-AI重构-第2步报告.md`。
