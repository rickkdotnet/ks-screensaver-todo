# Screensaver To-do

Show upcoming calendar events and open to-dos from [Home Assistant](https://www.home-assistant.io/) together on a [Kiosk Satellite](https://kiosksatellite.com/) screensaver. Requires Kiosk Satellite 2026.12.29 or later, Android 8.0 (API 26) or later, and a working Home Assistant connection configured in Kiosk Satellite.

A standalone plugin based on [Screensaver Agenda by jtscott](https://github.com/jtscott/ks-screensaver-agenda).

![Screensaver To-do showing demo calendar events and to-dos](docs/screenshot.jpg)

## Features

- One date-grouped timeline for calendar events and open to-dos, including all-day events and to-dos with or without a deadline.
- Up to six calendars and six to-do lists, with per-source labels, icons, colors, and title filters.
- Adjustable date range, clock format, layout, and appearance.
- Optional Home Assistant visibility switch and a configurable Kiosk Satellite tap action.
- Live updates through Kiosk Satellite’s existing Home Assistant connection, with no separate token or helper.

## Installation

[![Install in Kiosk Satellite](https://kiosksatellite.com/img/badges/plugin-add.svg)](https://kiosksatellite.com/redirect/plugin/?repository=rickkdotnet/ks-screensaver-todo)

Review and trust the plugin in Kiosk Satellite, then enable it in Plugin Manager.

The plugin ID is `screensaver-todo`.

## Setup

1. Under **To-do**, add up to six Home Assistant `todo.*` lists. Leave it empty if you only want calendar events.
2. Under **Agenda**, add up to six Home Assistant calendars. Both sections support per-source labels, colors, and filters.
3. Under **General**, set the clock format and what happens when neither section has anything to display.
4. Under **Display**, optionally select a **Visibility switch** (`switch.*` or `input_boolean.*`): the card is allowed only while it is on. Optionally select a **Tap action** from Kiosk Satellite's action picker. With no action set, touches pass through; previews never run actions.
5. Use **Show preview** to check the layout. Use **Layout** to adjust the position, scale and maximum width.

## Data and behavior

The plugin uses Kiosk Satellite's existing Home Assistant connection to read the selected lists and calendars and subscribe to changes. No separate token, helper or external service is needed. Calendars are also refreshed every minute while the overlay is eligible to show. If a to-do subscription fails, the plugin falls back to minute polling. A failed read retains the last successful data for that source during the current display session and shows a warning. A user-configured tap action is executed by Kiosk Satellite.

## Build and test

With Python 3, JDK 17+ and Android SDK platform 35 plus build-tools installed, set `JAVA_HOME` and `ANDROID_HOME` and run:

```sh
bash tools/release.sh
```

The script downloads the pinned Kiosk Satellite SDK and builder, runs the JVM tests, builds and validates the plugin ZIP, and checks its SHA-256. The artifacts are in `dist/`. To test the ZIP on a kiosk, use **Plugin Manager → Developer Tools → Install from ZIP**. The GitHub release workflow requires a stable release tag matching `v<version>` in `kiosk-satellite-plugin.json`.

## About

I vibe-coded this hobby project for my own setup. I’m sharing it mainly for inspiration and so other people don’t have to reinvent the wheel.

I’ll consider issues and pull requests, but I’m a chaotic hobbyist, not a professional developer. Please don’t count on quick replies, fixes, or regular releases.

## Credits and license

The adapted `Agenda.java`, `AgendaEvent.java`, and `AgendaSettings.java` retain the original Apache-2.0 licensing. The original agenda layout and countdown were inspired by [Calendar Card Pro](https://github.com/alexpfau/calendar-card-pro).

Licensed under [Apache License 2.0](LICENSE). This is an independent plugin, not an official Kiosk Satellite or Home Assistant project.