# FoLastStanding

[![Discord](https://img.shields.io/badge/Support-Discord-5865f2?logo=discord&logoColor=white)](https://discord.gg/kEF77QCfu7)

A configurable last player standing event for Paper servers.

*Developed by Carrotio.*

## Features

- Runs scheduled or manually started PvP events with a registration queue and countdown boss bar.
- Supports player inventories or up to three selectable event kits, with previews and original inventory restoration.
- Configures the arena, shrinking border, grace period, block rollback, and survivor return point.
- Provides placement rewards, a player blacklist, and an in-game admin editor.
- Offers editable messages, sounds, player menus, and Discord webhook announcements.

## Setup

Set the arena center and radius in the editor or with `/folaststandingadmin arena set`. Set the survivor destination with `/folaststandingadmin setreturn`, then configure the schedule, rules, and rewards. The arena world must be loaded. Multiverse-Core is an optional integration.

For help or issue reports, join the [Carrotio Discord server](https://discord.gg/kEF77QCfu7).

<details>
<summary><strong>Commands and permissions</strong></summary>

### Commands

- `/laststanding <join|leave|status|help>` — Join or leave the queue and view event status.
- `/folaststandingadmin <editor|arena|setreturn|start|stop|status|reload|version>` — Manage the event. Alias: `/laststandingadmin`.
- `/folaststandingadmin <blacklist|unblacklist> <player>` — Manage the event blacklist.

### Permissions

- `folaststanding.admin` — Administration, including blacklist management. Default: operator.
- `folaststanding.blacklist` — Blacklist management only. Default: false.

</details>

<details>
<summary><strong>Configuration</strong></summary>

- `config.yml` — Schedule, arena, rules, inventory mode, blacklist, rewards, and webhook settings.
- `kits.yml` — Event kits managed through the editor.
- `messages.yml` — Player and admin messages.
- `sounds.yml` — Configurable sounds.
- `guis/*.yml` — Player kit selector and preview layouts.

</details>

## Source and license

This source is provided under the [Carrotio All Rights Reserved license](LICENSE). FoPluginCore is a separate dependency; its implementation is not included in this repository.
