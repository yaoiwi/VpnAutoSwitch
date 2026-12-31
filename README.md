<h1 align="center">VpnAutoSwitch</h1>

<p align="center">打开应用自动连接 VPN，划掉应用自动断开</p>
<p align="center">一个只注入 system_server 的 LSPosed 模块</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/LSPosed-system__server-7B68EE?style=flat-square" alt="LSPosed" />
  <img src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Compose-1.13-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Compose" />
  <img src="https://img.shields.io/badge/Miuix-0.9.4-FF6B00?style=flat-square" alt="Miuix" />
  <img src="https://img.shields.io/badge/Release-2.2.5-brightgreen?style=flat-square" alt="Release" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="License" />
</p>

<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/简体中文-当前-2F6BFF?style=flat-square" alt="简体中文" /></a>
  <a href="README_EN.md"><img src="https://img.shields.io/badge/English-Switch-6E7781?style=flat-square" alt="English" /></a>
</p>

---

## ✨ 功能简介

| **🎯 按应用联动** | **🛡️ 打开即关闭** |
| --- | --- |
| 打开目标应用自动连接 VPN<br>划掉应用任务、主进程结束自动断开<br>锁屏超过设定时间也会断开<br>支持定时暂停，到点自动恢复 | 打开银行、支付、内网应用时<br>若 VPN 已连接立即断开，退出前不再自动连 |
| **📶 按 Wi-Fi 规则** | **🔍 一键自检** |
| 指定 Wi-Fi 强制开启或关闭 VPN<br>优先级高于目标应用与网络类型开关<br>单个应用也可单独设网络条件 | 检查模块心跳、LSPosed 作用域、客户端状态<br>当前命中规则、always-on 与最近失败<br>报告可一键分享，带上机型与系统版本 |
| **🧩 多组规则** | **🪶 轻量 · 离线** |
| 一个组对应一个客户端：科学上网、内网穿透各走各的<br>一组也可以只绑一条 Wi-Fi，连上就走旁路由<br>可按星期与时段生效，到点自动切组<br>切组先关再开，不会两个客户端互抢隧道 | R8 后约 1.8 MB、单 dex<br>不联网、不上传，配置只保存在本机 |
| **⏰ 按时段** | **🔌 自动化接口** |
| 工作日 9:00–18:00 自动连，下班自动断<br>支持跨午夜与星期选择，窗口内无需打开目标应用<br>Wi-Fi 规则还能按 BSSID 只认指定路由器 | 设口令后用 Tasker / MacroDroid 广播开关 VPN<br>状态变化对外发广播，便于串起自动化<br>客户端启动方式可探测，新客户端也能适配 |
| **🔋 低电量保护** | **🧭 稳得住** |
| 电量偏低且没充电时自动断开 VPN，帮你省电<br>回升或插上充电器后自动恢复，阈值可调<br>带滞回，不会在临界点反复开关 | 隧道本轮从无到有才记为启动成功<br>客户端磁贴断开不会被误判成断流重连<br>状态报告区分真实故障与空闲快照 |

---

## 📖 使用文档

1. 打开 [Release](https://github.com/yaoiwi/VpnAutoSwitch/releases/latest)，下载 `VpnAutoSwitch-2.2.5.apk`（覆盖安装即可，配置会保留）。也可以在 **LSPosed 管理器 → 仓库** 里搜「VPN 自动开关」，装完之后能直接收到更新。
2. 打开 **LSPosed 管理器 → 模块**，启用本模块，**作用域只勾选「系统框架」**，然后重启手机。
3. 打开 App：
   - 「目标应用」选择需要自动连接 VPN 的应用；
   - 「打开时关闭 VPN」选择银行、支付等需要断网的应用（可留空）；
   - 「VPN 应用」选择你的客户端，打开「启用模块」；
   - 「客户端适配」可以检测客户端的启动方式，并测试外部控制 / VpnService。
4. 验证：打开目标应用出现 VPN 图标；从最近任务划掉应用，图标消失。
5. 可选：下拉快捷设置点「编辑」，把 **VPN 自动开关** 磁贴拖进面板。点按暂停 / 恢复自动联动；模块未运行时点按会打开 App。

### 进阶用法

- **按时段开关**：设置 → 网络条件 → 按时段自动开关。填起止时间（如 `09:00`–`18:00`，早于起点表示跨午夜）、勾选生效星期（不选=每天）。窗口内无需打开目标应用也会连上；打开「离开时段就断开」后变成「只在这个时段用」。
- **同名 Wi-Fi 按路由器区分**：指定 Wi-Fi 名单里填 `名称|BSSID`（如 `HomeWiFi|AA:BB:CC:DD:EE:FF`），BSSID 是路由器 MAC，只有这台路由器命中。只填名称保持原来的行为。
- **Tasker / MacroDroid**：设置 → 自动化接口 → 设一个口令（配置里只保存 SHA-256 摘要，界面可显示 / 隐藏 / 复制 / 清除）。第三方广播 `com.vpnautoswitch.module.action.EXTERNAL_ON` / `EXTERNAL_OFF` / `EXTERNAL_QUERY` / `EXTERNAL_PAUSE` / `EXTERNAL_RESUME` / `EXTERNAL_SWITCH_GROUP`（切组时带 extra `group=<组 id / 组名 / default / auto>`），都带 `external_token=<口令>`；`EXTERNAL_PAUSE` 可带 extra `pause_minutes=<分钟>` 定时暂停（0 或不带为一直暂停）。模块状态变化会发 `com.vpnautoswitch.action.VPN_STATE_CHANGED`（extra：`state_on` / `state_rule` / `state_since` / `state_paused`，设置口令后还会带 `state_pkg` / `state_reason` / `state_group` / `state_group_name` / `state_forced_group` / `state_charging` / `state_battery`）。口令为空时整个接口关闭。
- **探测客户端启动方式**：设置 → 自动化接口 → 探测客户端启动方式。点「开始探测」后切到客户端手动连一次，回来点「读取结果」，模块会记住这次用的启动入口，下次自动连接优先用它。适配新客户端时很有用。
- **低电量自动断开**：设置 → 网络条件 → 低电量自动断开。开启后，电量不高于阈值（默认 20%，可调 5%~50%）且没在充电时会自动断开 VPN；回升到阈值 +5% 或插上充电器后自动恢复。带滞回，不会在临界点反复开关。
- **退出后自动断开（实验性）**：设置 → 退出后自动断开。默认关闭。开启总开关后，还要在「生效应用」列表里勾选目标应用——只有勾选的应用才会生效，未勾选（包括从未设置过）的应用不会自动断开。被勾选的应用退到后台、进程还活着时，等待设定秒数后自动断开 VPN（默认 10 秒，可在「断开等待时间」里选 3–120 秒）；期间切回前台会取消计时。分屏、小窗、画中画仍算在场，带前台服务的应用也会继续算在场；不同 ROM 对小窗的进程分级不一致时可能误断，先在真机上试过再长期开。**这仍是实验性功能，可能有 bug；没有实际需要的用户最好不要开启。**

- **仅在充电时自动连接**：设置 → 网络条件。开启后未插电时保持断开、不自动连接，插上充电器后恢复规则匹配；低电量保护与它共用同一次电池状态读取。
- **通知栏与磁贴**：常驻状态通知带「立即断开 / 立即连接」按钮；长按快捷磁贴打开菜单，可直接开关 VPN 或切换规则组（组 id / 名称 / 默认组 / 自动）。这两处的手动断开同样会压住自动重连，重新打开目标应用后恢复。
- **诊断包与单组导出**：自检页「完整诊断包」把报告、全量日志与脱敏配置（不含口令摘要与通知密钥）并成一份分享给维护者；规则组详情页可单独导出 / 分享该组的应用清单、Wi-Fi 条件与客户端包名。
- **定时暂停**：长按快捷磁贴的菜单里可选「暂停 15 分钟 / 暂停 1 小时 / 暂停到明早 7 点」，到点自动恢复；暂停期间磁贴、通知栏与首页会显示剩余时间或恢复时刻。
- **规则组按时段生效**：规则组详情页的「时段生效」可设起止时间与星期（支持跨午夜）。窗口内没有 Wi-Fi 或本组应用命中时，自动使用这一组；Wi-Fi 与组内应用命中仍然优先。到窗口边界会自动切换，和全局「按时段自动开关」相互独立。
- **桌面快捷方式**：长按应用图标可选择「立即连接 / 立即断开 / 暂停 1 小时 / 切换到某规则组」，点按后先弹确认框再执行，防止误触。
- **规则模拟器与单组导入**：规则组页底部「规则模拟器」可按前台应用、网络类型、SSID、充电、电量与时间推演会命中哪一组、被哪条规则挡住；「导入规则组」可粘贴另一台设备导出的单组文本，生成一个新 id 的规则组（不覆盖已有组）。
- **界面语言**：默认跟随系统，可在「设置 → 界面与动画 → 语言」里切换「跟随系统 / 简体中文 / English」。一键自检、诊断报告、首页状态卡、常驻状态通知（含暂停/恢复按钮）、快捷设置磁贴与模块侧 Toast 都会随语言切换；模块写入的运行日志保持中文，方便对照排查。

> 手动在磁贴或客户端里断开后，模块不会立刻重连，只有真正重新打开目标应用才会恢复（时段窗口内则由窗口边界决定）。
> 设置页「诊断 → 一键自检」可以定位大部分不生效问题。

遇到问题请提交 [Issue](https://github.com/yaoiwi/VpnAutoSwitch/issues)。

完整更新日志见 [CHANGELOG.md](CHANGELOG.md)（应用内只显示最近 3 条）。

---

## 🔨 构建

需要 JDK 17 与 Android SDK 37：

```bash
./gradlew :app:test
./gradlew :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

---

## ⚠️ 注意事项

| 限制 | 说明 |
| --- | --- |
| 客户端要能被自动拉起 | 优先使用系统「始终开启的 VPN」；Clash 系走外部控制、重启 `VpnService` 或快捷磁贴。都不支持时需在客户端里打开「自动连接」，可先用「客户端适配」测试可用方式 |
| 手动连上的 VPN 需要强制停止 | 清除常驻设置不会断开手动连接，1.2 秒后仍连着会结束客户端进程（可在「高级」关闭） |
| 「划掉」默认即断开 | 从最近任务划掉目标应用后，即使前台服务让进程还活着也会断开；可在「高级」关闭「划掉任务即断开」，关闭后只有主进程结束才断开。任务回调不可用时仍按进程结束断开 |
| 划掉后何时断开 | 同时选了多个目标时才有区别，三档可选：只断正在用的那个、划掉任意一个就断（默认）、所有目标都退出后才断。有目标还停在前台时不会断 |
| 与系统常驻 VPN 共用设置 | 模块开启期间该设置指向你的客户端，关闭时恢复原值；只对主用户生效，深度定制 ROM 可能需要按日志适配 |
| 透明代理不在范围内 | 判断「开着没有」依赖系统的 VPN 记录与 `TRANSPORT_VPN`。TPROXY / TUN2SOCKS / BPF2SOCKS 走 iptables 策略路由，两者都不产生，模块无法确认它到底开没开——判据不准会反复拉起或该关时没关。这类客户端通常自带广播控制（如 AsteriskNG 的 `PROXY_START` / `PROXY_STOP`），可以用 MacroDroid、Tasker 按应用触发 |

---

## ⭐ Star History

[![Star History Chart](https://api.star-history.com/svg?repos=yaoiwi/VpnAutoSwitch&type=Date)](https://star-history.com/#yaoiwi/VpnAutoSwitch&Date)

---

## 📄 许可证

本项目基于 [Apache License 2.0](LICENSE) 开源，欢迎提交 Issue 与 Pull Request。
第三方组件的版权与许可见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)（随 APK 与 Release 一并分发，应用内可在「关于 → 第三方许可全文」查看）。

<p align="center">Made with ❤️ for Android users</p>

<p align="center">
  <a href="https://github.com/yaoiwi/VpnAutoSwitch/stargazers">
    <img src="https://img.shields.io/github/stars/yaoiwi/VpnAutoSwitch?style=social" alt="Stars" />
  </a>
</p>
