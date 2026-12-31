<h1 align="center">VpnAutoSwitch</h1>

<p align="center">Connect the VPN when an app opens, disconnect when it is swiped away</p>
<p align="center">An LSPosed module that hooks system_server only</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/LSPosed-system__server-7B68EE?style=flat-square" alt="LSPosed" />
  <img src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Compose-1.13-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Compose" />
  <img src="https://img.shields.io/badge/Miuix-0.9.4-FF6B00?style=flat-square" alt="Miuix" />
  <img src="https://img.shields.io/badge/Release-2.2.1-brightgreen?style=flat-square" alt="Release" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square" alt="License" />
</p>

<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/简体中文-Switch-6E7781?style=flat-square" alt="简体中文" /></a>
  <a href="README_EN.md"><img src="https://img.shields.io/badge/English-Current-2F6BFF?style=flat-square" alt="English" /></a>
</p>

---

## ✨ Features

| **🎯 Per-app automation** | **🛡️ Disconnect on open** |
| --- | --- |
| Connect the VPN when a target app opens<br>Disconnect when its task is removed or its main process dies<br>Optionally disconnect after the screen stays off for a while<br>Timed pause resumes automatically | Instantly drop the VPN when banking, payment<br>or intranet apps open, and keep it off until they exit |
| **📶 Wi-Fi rules** | **🔍 Built-in self-check** |
| Force the VPN on or off for specific SSIDs<br>Takes priority over app rules and network type<br>Per-app network conditions override the global ones | Inspect module heartbeat, LSPosed scope, client status<br>current rule, always-on target and last failure<br>Report shares as text, with device and ROM details |
| **🧩 Rule groups** | **🪶 Lightweight · offline** |
| One group per client: proxy apps on Clash, NAS apps on another<br>A group can also bind to a single Wi-Fi and route everything through a side router<br>Groups can be limited to weekdays and time windows<br>Switching closes the old client first, so the two never fight over the tunnel | About 1.8 MB after R8, single dex<br>No network access, no telemetry, config stays on device |
| **⏰ Time schedule** | **🔌 Automation hooks** |
| Connect during work hours, disconnect after<br>Supports cross-midnight windows and weekday selection, no target app needed inside the window<br>Wi-Fi rules can match a specific router by BSSID | Set a token and toggle the VPN via Tasker / MacroDroid broadcasts<br>State changes are broadcast for automation chains<br>Client launch method can be probed for new clients |
| **🔋 Low-battery guard** | **🧭 Stays reliable** |
| Disconnect the VPN when battery runs low and is unplugged<br>Reconnects automatically once charged or level recovers; threshold is adjustable<br>Hysteresis avoids flip-flopping around the threshold | Only credits a launch mode when the tunnel is built this round<br>Disconnecting via the client's tile is not mistaken for a drop<br>Status reports tell real faults from idle snapshots |

---

## 📖 Usage

1. Open [Releases](https://github.com/yaoiwi/VpnAutoSwitch/releases/latest) and download `VpnAutoSwitch-2.2.1.apk` (upgrading in place keeps your settings). You can also search for it in **LSPosed Manager → Repository**, which keeps it updated automatically.
2. Open **LSPosed Manager → Modules**, enable this module, **select only the "System Framework" scope**, then reboot.
3. Open the app:
   - Pick the apps that should turn the VPN on under **Target apps**;
   - Optionally add banking or payment apps to **Disconnect on open**;
   - Choose your VPN client, then enable the module;
   - **Client adapter** detects available launch modes and can test external control / VpnService.
4. Verify: the VPN icon appears when a target app opens and disappears after swiping it away.
5. Optional: open the quick settings edit page and add the **VPN Auto Switch** tile. Tap to pause or resume automation; if the module is not running, tapping opens the app.

- **Connect only while charging**: Settings → Network conditions. When enabled, the VPN stays off while unplugged and resumes rule matching once a charger is connected; the low-battery guard shares the same battery reading.
- **Notification and tile**: the ongoing notification has **Disconnect now / Connect now** actions; long-press the Quick Settings tile for a menu that toggles the VPN or switches rule groups (id / name / default / auto). Manual disconnects from either entry hold off auto-reconnect until a target app is opened again.
- **Timed pause**: long-press the Quick Settings tile menu and pick Pause 15 minutes / Pause 1 hour / Pause until 7:00 tomorrow; automation resumes automatically. While paused, the tile, notification and Home show the remaining time or resume time. `EXTERNAL_PAUSE` accepts `pause_minutes=<n>` for timed pauses (0 or omitted pauses indefinitely).
- **Rule group schedules**: each group's details page has a schedule (start/end time and weekdays, cross-midnight supported). Inside the window the group is used when no Wi-Fi or in-group app matches; Wi-Fi and in-group app matches still take priority. Switching happens at window boundaries, independent of the global time schedule.
- **Home-screen shortcuts**: long-pressing the app icon offers Connect now / Disconnect now / Pause 1 hour / Switch to a rule group, each confirmed by a dialog to avoid accidental taps.
- **Rule simulator and single-group import**: **Rule simulator** at the bottom of the rule-group page steps through the engine's decision order for a foreground app, network type, SSID, charging state, battery level and time; **Import group** parses exported single-group text from another device into a new group with a fresh id (existing groups are untouched).
- **Diagnostics bundle and single-group export**: **Full diagnostics bundle** on the self-check page combines the report, full logs and a redacted config (no token digest or notification key) into one shareable text; a rule group can be exported or shared on its own with its app list, Wi-Fi rules and client package.
- **UI language**: follows the system by default; switch between System / 简体中文 / English in **Settings → Interface & animation → Language**. Self-check, the diagnostics report, the Home status card, the ongoing status notification (including Pause/Resume), the Quick Settings tile and module-side toasts follow the language; runtime logs written by the module stay in Chinese so they can be matched against log keywords.

> If you disconnect manually from the tile or the VPN client, the module will not reconnect immediately.
> Reopening a target app is required. Most setup issues can be diagnosed from **Settings → Diagnostics → Self-check**.

Please report bugs via [Issues](https://github.com/yaoiwi/VpnAutoSwitch/issues).

The full changelog lives in [CHANGELOG.md](CHANGELOG.md) (the in-app list only shows the latest 3 entries).

---

## 🔨 Build

Requires JDK 17 and Android SDK 37:

```bash
./gradlew :app:test
./gradlew :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`

---

## ⚠️ Notes

| Limitation | Details |
| --- | --- |
| The client must be startable in background | System always-on is preferred; Clash-style clients use external control, a VpnService restart or a quick-settings tile. Otherwise enable auto-connect inside the client; use **Client adapter** to test the available modes |
| Manually connected tunnels need a force stop | Clearing always-on does not tear down a tunnel you started by hand. If it is still up after 1.2 s, the client process is stopped (can be disabled in Advanced) |
| Swiping a task disconnects by default | Removing a target app from recents disconnects even if a foreground service keeps its process alive. Disable **Disconnect on task removal** in Advanced to require the main process to die. If the task callback is unavailable, process death still triggers disconnect |
| Choose when a swipe disconnects | With several targets selected, pick one of three: only the one in use, any target (default), or only after the last target exits. A target still in the foreground never closes the session |
| Experimental: disconnect after leaving | Settings → Disconnect after leaving (off by default). After turning on the master switch, tick target apps under Active apps — only ticked apps trigger; unticked apps (including never-configured ones) do nothing. When a ticked app goes to the background while its process stays alive, the VPN disconnects after the configured delay (default 10 s, 3–120 s); returning to the screen cancels the timer. Split screen, floating windows and picture-in-picture still count as on-screen, and apps with a foreground service also keep counting as present. OEMs classify floating windows differently, so false disconnects are possible. This remains experimental and may contain bugs — if you do not actually need it, it is best to leave it off |
| Shares the system always-on VPN setting | While active, that setting points to your client and is restored on exit. Main user only; heavily customized ROMs may need log-based adjustments |
| Transparent proxies are out of scope | Deciding whether the VPN is up relies on the system VPN record and `TRANSPORT_VPN`. TPROXY / TUN2SOCKS / BPF2SOCKS use iptables policy routing and produce neither, so the module cannot confirm whether they are running — a wrong guess means relaunching in a loop or missing a shutdown. Such clients usually expose broadcast control (AsteriskNG's `PROXY_START` / `PROXY_STOP`); trigger those from MacroDroid or Tasker instead |

---

## ⭐ Star History

[![Star History Chart](https://api.star-history.com/svg?repos=yaoiwi/VpnAutoSwitch&type=Date)](https://star-history.com/#yaoiwi/VpnAutoSwitch&Date)

---

## 📄 License

Licensed under the [Apache License 2.0](LICENSE). Issues and pull requests are welcome.
Third-party copyrights and licenses are listed in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md), bundled with the APK and each Release (also viewable in-app under About → Third-party licenses).

<p align="center">Made with ❤️ for Android users</p>

<p align="center">
  <a href="https://github.com/yaoiwi/VpnAutoSwitch/stargazers">
    <img src="https://img.shields.io/github/stars/yaoiwi/VpnAutoSwitch?style=social" alt="Stars" />
  </a>
</p>
