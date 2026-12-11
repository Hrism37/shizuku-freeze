# 冻结开关（自用）

基于 **Shizuku** 授权的「一键冻结 / 一键恢复」工具：在控制中心点快捷开关，按预设动作组合顺序执行；
再点一次按逆序执行反向动作恢复。共 3 个快捷开关，各自绑定一组可编辑的动作组合。
当前支持三类动作：**冻结/恢复应用**、**开关通知使用权**、**开关无障碍服务**。

- 包名：`com.example.freeze`
- 技术栈：Kotlin + Jetpack Compose + Material3，minSdk 26 / targetSdk 37 / compileSdk 37.2
- 设备目标：荣耀平板 GT Pro（Android 17，未 root，Shizuku 无线调试激活）
- 仅自用，不上架

> 这是自用工具，会以 shell 身份修改系统状态（禁用应用、改通知使用权、改无障碍服务）。**误操作可能导致应用/系统功能异常**，请先读完本文再使用。

---

## 1. 它做什么

| 能力 | 实现 |
|---|---|
| 冻结应用 | `PackageManager.setApplicationEnabledSetting(..., COMPONENT_ENABLED_STATE_DISABLED_USER)`（shell 命令 `pm disable-user`） |
| 恢复应用 | `COMPONENT_ENABLED_STATE_DEFAULT`（shell 命令 `pm default-state`，**不是** `pm enable`） |
| 撤销/授予通知使用权 | 读改写 `Settings.Secure.enabled_notification_listeners`，只增删目标组件，绝不整体覆盖；失败时降级 `cmd notification allow_listener / disallow_listener` |
| 开关无障碍服务 | 读改写 `Settings.Secure.enabled_accessibility_services`，只增删目标 `<包名>/<服务类>`；启用时补总开关 `accessibility_enabled=1`，关闭时只在列表删空后把总开关置 0 |
| 磁贴状态 | 执行后回读真实状态；Shizuku 未就绪时磁贴不可用 |
| 配置 | 3 个槽位，可改名称（≤18 字）、图标、启用开关、动作增删排序；JSON 导入导出 |
| 日志 | 全量本地日志（时间/槽位/动作/目标/结果/错误摘要），可查看、可清空 |

一次点击的判定逻辑：先回读所有动作的真实状态——**全部已达标**则按逆序执行反向动作（恢复）；
否则按配置顺序执行（生效）。每条动作执行前也会单独判断，已满足则记「无需变更」。

---

## 2. 安装与初始化

### 2.1 安装 APK

- GitHub Actions 每次 push 都会构建 debug APK（Artifacts 里的 `app-debug`）；
- 需要正式签名包时用 `assembleRelease`（见第 6 节「签名与发布」）。

安装：

```bash
adb install -r app-debug.apk
# 或直接把 APK 拷到平板点击安装
```

### 2.2 开发者选项与无线调试

1. 设置 → 关于平板电脑 → 连点「版本号」7 次，开启开发者选项。
2. 设置 → 系统 → 开发者选项 → 打开「无线调试」（Android 17 上即「无线调试」开关）。
3. 保持平板联网（Wi-Fi 即可，无需连电脑）。

### 2.3 激活 Shizuku 并授权本应用

1. 安装并打开 [Shizuku](https://shizuku.rikka.app/)。
2. 在 Shizuku 里选择「通过无线调试启动」→ 按提示在开发者选项里配对（配对码 + 端口）→ 启动服务。
3. 首次启动成功后，Shizuku 会显示「服务已启动」。
4. 打开「冻结开关」→ 应用会**直接连接 Shizuku 并尝试绑定通道**。1.2.0 起应用内不再有「请求授权」按钮：若状态显示被拒绝，到 Shizuku 应用里给本应用授权一次，再点「重新检测」即可（适配部分 Android 17 设备上 Shizuku 授权流程异常）。
5. 状态变为「已连接（Shizuku API vN）」即就绪。

> 重启设备、关闭无线调试、或在系统里停止 Shizuku 后，需要重新打开 Shizuku 激活；
> 应用与磁贴会在未就绪时显示不可用并提示，不会崩溃。

### 2.4 把 3 个快捷开关拖进控制中心

- 应用内点「添加到控制中心」（Android 13+ 会调用系统 `requestAddTileService` 请求添加）；
- 部分厂商系统会忽略该请求，此时**手动添加**：下拉控制中心 → 点「编辑」→ 找到「冻结开关」的
  3 个快捷开关（槽位 1/2/3）→ 拖到常用区域。

磁贴名称、图标、点击行为由应用内配置决定，改完配置后磁贴会自动刷新；
**长按**控制中心里的磁贴会直接打开配置界面并定位到该槽位。

---

## 3. 配置动作组合

每个槽位 = 一个「动作组合」（Profile），动作按顺序执行：

| 动作类型 | 说明 |
|---|---|
| 冻结应用 FREEZE_APP | `pm disable-user --user 0 <包名>` |
| 恢复应用 UNFREEZE_APP | `pm default-state --user 0 <包名>` |
| 撤销通知监听 NOTIF_LISTENER_REVOKE | 从 `enabled_notification_listeners` 删除 `<包名>/<类名>` |
| 授予通知监听 NOTIF_LISTENER_GRANT | 往 `enabled_notification_listeners` 增加 `<包名>/<类名>` |
| 启用无障碍服务 ACCESSIBILITY_ENABLE | 往 `enabled_accessibility_services` 增加 `<包名>/<服务类>`，并确保 `accessibility_enabled=1` |
| 关闭无障碍服务 ACCESSIBILITY_DISABLE | 从 `enabled_accessibility_services` 只删目标条目；列表删空时才置 `accessibility_enabled=0` |

- 反向动作由类型自动推导，不需要配两遍：FREEZE ⇄ UNFREEZE，REVOKE ⇄ GRANT，
ACCESSIBILITY_ENABLE ⇄ ACCESSIBILITY_DISABLE。
- 每条动作右侧有勾选框，控制它**是否参与逆向**：勾上（默认）时再次点击磁贴会执行它的反向动作；
  不勾的条目在恢复时整条跳过，保持原状、不产生任何命令。这样同一个组合里可以混放
  「需要还原」和「只需执行一次」的动作。
- 一条动作失败不会中断后续动作；执行完会回读校验，以真实状态更新磁贴与日志。
- 同一槽位正在执行时，重复点击会被忽略（防连点）。
- 通知监听类动作必须选到**具体组件**（应用内会列出该应用的 NotificationListenerService）；
  应用没有声明通知监听服务时会明确提示「该应用未声明通知监听服务」，不会静默成功。
- 无障碍类动作同样必须选到具体组件（列出声明了 `BIND_ACCESSIBILITY_SERVICE` 的服务）；
  应用没有声明无障碍服务时提示「该应用未声明无障碍服务」，不会静默成功。
- 无障碍的启用/关闭只动目标条目：其它应用已启用的无障碍服务原样保留；
  关闭时只有在列表被删空后才关总开关，避免连带关掉其它无障碍功能。

### 默认配置与「预置组合」

默认三个槽位是空的（名为「冻结 1/2/3」、图标分别为雪花/恢复/盾牌），真实目标由你在界面里选。
数据结构定义在 `app/src/main/java/com/example/freeze/model/PresetProfiles.kt`：

```kotlin
data class PresetTemplate(val slotId: Int, val profile: TileProfile)
fun presetTemplates(): List<PresetTemplate> = emptyList()
```

想预置组合时，在 `presetTemplates()` 里返回 `TileProfile`（可用 `blankProfile(...).copy(actions = listOf(...))`，
动作见 `model/Action.kt`），首次启动或清除数据后会使用它。

### 配置导出 / 导入

导出 JSON 带 `schemaVersion`（当前为 1），格式示例：

```json
{
  "schemaVersion": 1,
  "riskAcknowledged": true,
  "profiles": [
    {
      "id": 1,
      "name": "冻结 1",
      "enabled": true,
      "iconKey": "freeze",
      "actions": [
        {
          "type": "FREEZE_APP",
          "packageName": "com.example.someapp",
          "systemAppConfirmed": false
        },
        {
          "type": "NOTIF_LISTENER_REVOKE",
          "packageName": "com.example.listenerapp",
          "component": "com.example.listenerapp/.ListenerService"
        },
        {
          "type": "ACCESSIBILITY_ENABLE",
          "packageName": "com.example.a11yapp",
          "component": "com.example.a11yapp/.MyAccessibilityService"
        }
      ]
    }
  ]
}
```

---

## 4. 安全护栏

- **硬编码黑名单**（`core/SafetyGuard.kt`，逐项注释依据）：本应用自身、`android`、
  `com.android.systemui`、`com.android.settings`、`com.android.shell`、包安装器、
  权限控制器、Shizuku/Sui 自身等。命中直接拒绝执行，界面也会拦。
- **系统预装应用**允许冻结，但添加动作时弹**二次确认**，确认后写 `systemAppConfirmed=true`；
  执行时若未确认则拒绝。冻结后可能导致系统功能异常，需按第 5 节手动恢复。
- **通知使用权**只做增量增删；写 secure settings 前先读取原值，删除后若列表为空则不写空值，
  改走 `cmd notification` 降级路径，并在底部弹提示（Toast/Snackbar）。
- **无障碍服务**同样只做增量增删：绝不整体覆盖 `enabled_accessibility_services`；
  关闭动作只在列表为空时才关闭总开关，不影响其它无障碍服务。
- 首次进入应用展示一次性风险说明，确认后才可使用。
- 全量本地日志，含错误摘要；不联网、不上传。

---

## 5. 常见失败排查

| 现象 | 可能原因 | 处理 |
|---|---|---|
| 磁贴灰色不可用 | Shizuku 未运行/未授权/掉线 | 打开 Shizuku 重新激活 → 应用内「重新检测」；若提示被拒绝，到 Shizuku 里给本应用授权 |
| 点磁贴提示「Shizuku 未运行（无线调试重启后需重新激活）」 | 重启/关闭无线调试导致 Shizuku 服务停止 | 重新用无线调试启动 Shizuku |
| 点磁贴没反应或提示「执行中」 | 该槽位上一轮还在执行 | 等几秒再点；连点会被防抖忽略 |
| 动作失败「回读未生效」 | 命令执行了但系统未生效（厂商限制/包名不对） | 查看日志里的原始错误；用 `adb shell pm list packages -d` 核对 |
| 通知监听动作失败 | 组件名不对、secure settings 写入被拒 | 重新选组件；查看日志是否走了 `cmd notification` 降级路径 |
| 「该应用未声明通知监听服务」 | 选的应用确实没有 NotificationListenerService | 换应用；这是正确提示，不是 bug |
| 添加磁贴按钮没反应 | 厂商系统忽略 `requestAddTileService` | 下拉控制中心 → 编辑 → 手动拖动 |
| 长按磁贴不打开配置 | 系统未发送 `ACTION_QS_TILE_PREFERENCES` | 从桌面图标打开应用配置 |
| 冻结后应用从桌面消失 | 正常现象（`DISABLED_USER`） | 用本应用「立即恢复」或第 6 节 adb 命令恢复 |

导出诊断信息：

```bash
adb shell pm list packages -d --user 0
adb shell settings get secure enabled_notification_listeners
adb shell dumpsys package com.example.freeze | head -50
```

---

## 6. 误冻结后如何恢复（重要）

优先在应用里点对应槽位的「立即恢复」，或再点一次磁贴（若磁贴可用）。

如果应用界面也打不开（例如把关键系统组件冻结了），用 adb 或 Shizuku 终端执行：

```bash
# 恢复被冻结的应用（DEFAULT）
adb shell pm default-state --user 0 <包名>
# 注意：不要用 pm enable（那是 ENABLED，不是 DEFAULT），恢复请用 default-state

# 查看当前被禁用的应用
adb shell pm list packages -d --user 0

# 恢复通知监听（先读原值，手工加回目标条目，避免写空）
adb shell settings get secure enabled_notification_listeners
adb shell settings put secure enabled_notification_listeners "<原值>:<包名/类名>"

# 恢复无障碍服务（先读原值，手工加回目标条目，避免写空）
adb shell settings get secure enabled_accessibility_services
adb shell settings put secure enabled_accessibility_services "<原值>:<包名/服务类>"
adb shell settings put secure accessibility_enabled 1
```

没有电脑时：用 Shizuku 授权过的终端类应用（如 Termux + Shizuku 方案）执行同样的 `pm` 命令，
或重新激活 Shizuku 后打开本应用恢复。

> 关键原则：恢复应用只用 `pm default-state`（或 `enable` 到 DEFAULT），**不要**用 `pm disable` 的对应反向猜测；
> 通知监听列表是「冒号分隔」的整串，写回前一定保留其他条目。

---

## 7. 构建、签名与发布

### 7.1 云端构建（推荐）

工作流：`.github/workflows/build.yml`

- push 到 `main` / 手动 `workflow_dispatch` 触发；
- Ubuntu runner + JDK 17 + Android SDK：`platforms;android-37.2`、`build-tools;37.0.0`；
- Gradle 9.9.3 + AGP 9.5.3 + Kotlin 2.4.10 + Compose BOM 2026.12.00；
- 产物：`app-debug`（Artifacts）；配置了签名 Secrets 后同时产出 `app-release`。

### 7.2 Release 签名

1. 本地生成 keystore（只生成一次，务必备份）：

```bash
keytool -genkeypair -v -keystore freeze-release.jks -alias freeze \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass '<你的密码>' -keypass '<你的密码>' \
  -dname "CN=Freeze Self Use, OU=Personal, O=Personal, L=Local, C=CN"
```

2. 在 GitHub 仓库 Settings → Secrets and variables → Actions 添加：

| Secret | 内容 |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 freeze-release.jks` 的输出 |
| `KEYSTORE_PASSWORD` | keystore 密码 |
| `KEY_ALIAS` | `freeze` |
| `KEY_PASSWORD` | key 密码 |

3. 工作流会解码 keystore 到临时文件并设置 `KEYSTORE_PATH` 等环境变量，
   `app/build.gradle.kts` 检测到环境变量后用 release 签名；否则回退 debug 签名。

### 7.3 本地构建（可选，需 JDK 17 + Android SDK 37.2）

```bash
./gradlew :app:assembleDebug
```

> 本机（平板上的 Ubuntu 环境）内存有限，重编译建议放 GitHub Actions，避免被系统杀掉。

---

## 8. 代码结构

```
app/src/main/java/com/example/freeze/
├── FreezeApp.kt               # Application：注册 Shizuku binder/授权监听
├── AppGraph.kt                # 手工依赖图
├── MainActivity.kt            # 配置界面入口（Compose）
├── LogActivity.kt             # 日志页
├── TilePreferencesActivity.kt # 长按磁贴跳转（QS_TILE_PREFERENCES）
├── shell/                     # 唯一 Shizuku 封装层
│   ├── ShellRunner.kt         # 统一执行入口接口
│   ├── ShizukuShellGateway.kt # 连接/鉴权/pingBinder/UserService 绑定
│   ├── ShellService.kt        # 以 shell uid 运行的 UserService（AIDL）
│   └── GatewayText.kt         # 状态文案
├── model/                     # Action 密封类、TileProfile、默认配置
├── data/                      # ConfigStore / LogStore / AppCatalog
├── core/SafetyGuard.kt        # 黑名单 + 系统应用二次确认
├── engine/                    # 状态查询器、执行器、注册表、ProfileRunner
├── tile/                      # TileService 基类 + 3 个子类 + 磁贴桥
└── ui/                        # Compose 界面（AppRoot/AddActionDialog/LogScreen/Theme）
```

特权操作全部收敛在 `shell/ShizukuShellGateway`：连接、鉴权、`pingBinder` 存活检测、
统一 `exec(command, timeoutMs)`；业务层只依赖 `ShellRunner` 接口，不直接碰 Shizuku API。

---

## 9. 已知限制

- 依赖 Shizuku（未 root 的 shell 身份）；Shizuku 停掉时所有特权操作不可用。
- targetSdk 37 在最小宽度 ≥600dp 的屏幕上会忽略方向锁定/不可调整大小设置，本应用布局自适应，不设置方向限制。
- 通知监听权限与冻结行为都是系统级改动，厂商系统（MagicOS 等）可能有额外限制，需按第 5 节排查。
- 仅单用户；不支持工作资料、多用户、定时任务、自动恢复。
