<div align="center">

<img src="https://raw.githubusercontent.com/Meowt3/KestrelTun-SingBox/main/snapshots/icon.png" alt="KestrelTun-SingBox" width="96" />

# KestrelTun-SingBox

**Открытый нативный Android-клиент для маршрутизации трафика и работы с прокси-серверами на однопроцессном ядре `sing-box` (`libbox` v1.14.9) с нативным TUN (`stack: system`).**

[![Сборка APK](https://img.shields.io/github/actions/workflow/status/Meowt3/KestrelTun-SingBox/build-apk.yml?style=flat-square&logo=github&label=сборка)](https://github.com/Meowt3/KestrelTun-SingBox/actions/workflows/build-apk.yml)
[![Android](https://img.shields.io/badge/Android-10%2B%20%7C%20Universal-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Meowt3/KestrelTun-SingBox/releases/latest)
[![Ядро](https://img.shields.io/badge/sing--box-v1.14.9%20libbox-blue?style=flat-square)](https://github.com/SagerNet/sing-box)
[![Лицензия](https://img.shields.io/github/license/Meowt3/KestrelTun-SingBox?style=flat-square&label=лицензия)](LICENSE)

</div>

---

## О проекте

**KestrelTun-SingBox** — версия [KestrelTun](https://github.com/Meowt3/KestrelTun), полностью переписанная под однопроцессное ядро **[sing-box](https://github.com/SagerNet/sing-box) (`libbox.aar`)** с нативным системным TUN-стеком (`stack: system`), без отдельного процесса `libmihomo.so` и без прослойки `hev-socks5-tunnel`.

- **Один процесс и прямой `tunFd`**: выше пиковая скорость на Wi-Fi, ниже расход батареи и стабильнее работа в фоне на Android 10–15+.
- **Полная совместимость подписок**: понимает нативный **sing-box JSON**, **Clash / Mihomo YAML** (автоматическая конвертация), **Base64** и прямые URI-ссылки.
- **Все функции KestrelTun сохранены**: 64-слотовый параллельный `PingEngine` и автотуннелинг, мгновенное переключение серверов через встроенный `clash_api`, AdBlock / RU Bypass / Gemini Bypass (`.srs` rule-sets), блок QUIC, Split Tunneling, Allow LAN, Material 3 Expressive и динамические ярлыки для Samsung Modes & Routines.

## Поддерживаемые протоколы

| Категория | Протоколы и транспорты |
| --- | --- |
| **Современные протоколы** | `VLESS` (Reality, TLS, XTLS-Vision, WS, HTTPUpgrade, gRPC, h2), `Hysteria` / `Hysteria2`, `TUIC` |
| **Классические и туннели** | `WireGuard` (нативные `endpoints` в sing-box 1.14), `Trojan`, `VMess`, `Shadowsocks`, `SOCKS5`, `HTTP` |
| **Форматы конфигураций** | `sing-box` JSON, Clash / Mihomo YAML, списки Base64, прямые URI-ссылки |

## Архитектура

| Компонент | Реализация |
| --- | --- |
| **Ядро и TUN** | [SagerNet/sing-box](https://github.com/SagerNet/sing-box) `v1.14.9` (`libbox.aar`, `stack: system`, один процесс) |
| **Правила** | Бинарные `.srs` ([SagerNet/sing-geosite](https://github.com/SagerNet/sing-geosite), [SagerNet/sing-geoip](https://github.com/SagerNet/sing-geoip)) |
| **Интерфейс** | Нативный Android — Kotlin, Jetpack Compose, Material 3 (`com.kestreltun.singbox`) |
| **Сборка** | GitHub Actions автоматически собирает `libbox.aar` (с кэшированием), прогоняет unit-тесты и публикует APK |
