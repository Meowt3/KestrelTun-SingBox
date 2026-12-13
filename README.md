<div align="center">

<img src="https://raw.githubusercontent.com/Meowt3/KestrelTun-SingBox/main/snapshots/icon.png" alt="KestrelTun-SingBox" width="96" />

# KestrelTun-SingBox

**Open-source native Android proxy & routing client powered by single-process `sing-box` (`libbox` v1.14.9) with native `stack: system` TUN.**

[![Build APK](https://img.shields.io/github/actions/workflow/status/Meowt3/KestrelTun-SingBox/build-apk.yml?style=flat-square&logo=github&label=build)](https://github.com/Meowt3/KestrelTun-SingBox/actions/workflows/build-apk.yml)
[![Android](https://img.shields.io/badge/Android-10%2B%20%7C%20Universal-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Meowt3/KestrelTun-SingBox/releases/latest)
[![Core](https://img.shields.io/badge/sing--box-v1.14.9%20libbox-blue?style=flat-square)](https://github.com/SagerNet/sing-box)
[![License](https://img.shields.io/github/license/Meowt3/KestrelTun-SingBox?style=flat-square&label=license)](LICENSE)

</div>

---

## Overview

**KestrelTun-SingBox** is a full core rewrite of [KestrelTun](https://github.com/Meowt3/KestrelTun) running **[sing-box](https://github.com/SagerNet/sing-box) (`libbox.aar`)** in-process inside Android `VpnService` with native `stack: system` TUN — eliminating both the external `libmihomo.so` process and `hev-socks5-tunnel`.

- **Single-process native TUN**: lower overhead, higher Wi-Fi throughput, better background resilience on Android 10–15+, and native network reset on Wi-Fi ↔ LTE switches.
- **Universal subscription import**: native **sing-box JSON**, **Clash / Mihomo YAML** (auto-converted), **Base64**, and direct URI links.
- **Full feature parity**: 64-slot parallel `PingEngine` & auto-tunneling, instant server switching via built-in `clash_api`, binary `.srs` rule-sets (AdBlock, RU Bypass, Gemini Bypass), QUIC blocking, Split Tunneling, Allow LAN, Material 3 Expressive UI, and Samsung Modes & Routines dynamic shortcuts.
