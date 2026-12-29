# 公测标签、`sourceCommit` 与发布渠道边界

## 背景与现象

复核某个公测版本（如 `3.3.6-beta.6`、`3.3.6-beta.9`）的代码来源时，若直接 `git checkout v3.3.6-beta.9`（不带主仓前缀判断）或切到分发仓标签，可能拿到的是分发记录提交，而不是编译出 APK 的 Android 源码。另一类高风险误操作是在主仓 `HIT-A/HITA_Android` 发布时顺手勾选 Pre-release 发 Beta/RC，结果旧正式版客户端收到了测试包。

## 根因与证据

1. **分发与源码分离**：公测 Pre-release 和 APK 都放在分发仓 `HIT-A/HITA_Android_Beta`，新标签指向该仓的分发记录；实际编译源码由主仓提交 `sourceCommit` 标识，写在 Pre-release 正文和分发仓 `update.json` 中。已核实对照：
   - `3.3.6-beta.6`（构建号 `2026122601`）源码为 `27c4827be8ab503b06c62fa5e39a68a711cae725`，其预发布标签指向整合前分发记录。
   - `3.3.6-beta.7`（`2026122701`）源码 `26c429ae3d702a9960dbcefdc8776a5df45f06e6`。
   - `3.3.6-beta.8`（`2026122702`）源码 `20a9c3e8ae4bef0e64d51c80568ff80de63268ed`。
   - `3.3.6-beta.9`（`2026122801`）源码 `c4e7247123fdb36bbcd28bbf083034595f2d5f02`。
2. **正式渠道只认主仓 Releases，但旧客户端按仓库级列表挑预发布**：主仓当前 `UpdatePolicy.stableVersion` 虽硬编码过滤 `draft=false`、`prerelease=false` 且标签无预发布后缀的正式版，但旧版本客户端使用更早逻辑；在主仓勾选 Pre-release 可能触发旧客户端误推（`docs/app-update.md` 与 `README.md` 明确警示）。
3. **Beta 开关硬编码控制**：`UPDATE_ALLOW_PRERELEASE` 自 beta.1（`5a4a7a4e`）已删除，正式渠道是否含预发布不可由 BuildConfig 开关切换；公测是否生效取决于分发仓 `main/update.json` 的 `enabled` 字段与用户主动订阅（每次加入生成新 UUID）。

## 影响范围

版本复现、公测发布与正式发版准备、客户端升级测试、回退包定位。

## 解决方案与预防

- 复现安装包或核对构建来源时，一律按分发仓 Pre-release 正文 / `update.json` 里的 `sourceCommit` 完整 SHA 检出主仓源码。
- Beta/RC 只在分发仓 `HIT-A/HITA_Android_Beta` 建 Pre-release；主仓 Releases 只发正式版（`vX.Y.Z`，标签不加后缀）。保留既有标签、附件和清单历史，不原地替换已发布包。
- beta 版与正式版的实际发布动作由 **r 老师**执行；Agent 只做核验和准备（详见 `AGENTS.md` / `CLAUDE.md` 开发者守则）。
- 发布前同步维护 `docs/app-update.md` 的 `sourceCommit` 对照表和本仓 `docs/releases/`（正式版）说明（守则 1）。

## 验证方式

```bash
# 核对清单当前推荐
curl -sL https://raw.githubusercontent.com/HIT-A/HITA_Android_Beta/main/update.json
# 核对源码提交存在
git cat-file -t <sourceCommit>
```

核对 Release 元数据可用 `gh release view v<版本> --repo HIT-A/HITA_Android_Beta --json tagName,publishedAt,isPrerelease,assets`。

## 关键词

`sourceCommit`, `HITA_Android_Beta`, Pre-release, `update.json`, `UPDATE_ALLOW_PRERELEASE`, `StableUpdate`, `v3.3.6-beta.9`
