# TLM Self-Talk

给 Touhou Little Maid（车万女仆）添加「自言自语 / 欢迎语 / 互相对话」的附属 Mod。

## 功能

- **女仆自言自语**：主人在线/主人离线但附近有玩家时，女仆会随机自言自语
- **欢迎语**：主人上线时女仆会向主人打招呼，不限距离，加载区块里的女仆都能触发
- **女仆互相对话**：女仆会随机地与其附近的女仆聊天
- **无人设不说话**：无人设的女仆不触发、不自动生成，避免自动生成人设带来的 token 消耗
- **结构化人设**：人设页支持整段与结构化两种模式；结构化模式分为身份、性格、背景、爱好四栏，支持按情景需要选择性注入人设
- **上下文控制**：自言自语记录超过配置的条数上限时，聊天只参考最近一次，防止上下文膨胀。聊天界面中的旧记录仍会保留
- **随机注入游戏情境**：随机注入位置 / 附近实体 / 装备等情境信息，提高自话随机性
- **环境感知**：女仆会留意附近的死亡、玩家受伤、自身受伤/着火/缺氧，以及自己的神龛复活与击杀，并带入下一次自言自语或互聊
- **偷听玩家聊天**：女仆有机会记住附近玩家说过的话，并在以后的聊天中提起
- **自定义 Prompt**：可为自己的女仆自定义触发自言自语/互聊时的提示词，支持全部女仆设置与单只女仆独立设置
- **Tool 调用**：默认关闭，开启后，女仆可能在自言自语/互聊中自行切换状态、获取环境信息等。**会带来额外的token消耗**
- **暂停与恢复主动发言**：女仆可通过工具暂时保持安静，也能提前恢复发言，期间仍可回应主人
- **玩家单独开关**：每个玩家可单独开关女仆的自言自语与互聊；房主和服务器管理员可在「服务器设置」中控制总开关
- **触发冷却**：可配置的随机触发间隔区间
- **睡觉时安静**：允许让女仆睡觉时保持安静，不触发自言自语/互聊
- **聊天可见**：自话与互聊对附近玩家可见
- **预制内容（实验性）**：见 [预制内容使用文档](https://github.com/ximeng-y/TouhouLittleMaid-Self-Talk/blob/neoforge-1.21.1/docs/custom-prebuild-message/zh_cn.md)

## 环境要求

| 加载器 | Minecraft | Java | Touhou Little Maid |
| --- | --- | --- | --- |
| NeoForge | 1.21.1 | 21 | 1.5.3 |
| Forge | 1.20.1 | 17 | 1.5.3 |

## 安装

1. 安装 mod：下载对应版本的 jar（客户端与服务端均需安装，且使用同一平台、同一版本）
2. 自动聊天默认开启，更新后保留原有设置。可在「女仆设置」→「服务器设置」中调整「启用自动聊天」。「女仆互聊」仍默认关闭，需单独开启。

## 使用

### 配置

管理员可在「女仆设置」→「服务器设置」中调整全局配置：

- **状态 1 / 状态 2**：主人在线 / 离线时的开关、最小与最大触发间隔（秒，填入式、带范围校验）、玩家半径、自话保留条数
- **欢迎语**：主人上线后的打招呼触发窗口
- **Tool 调用**：默认关闭，开启后允许女仆在自话/互聊中调用工具
- **环境感知**：控制女仆是否留意附近的死亡、玩家受伤、自身受伤/着火/缺氧，以及自己击杀的生物
- **偷听玩家聊天**：默认开启，可调整偷听范围和概率
- **暂停与恢复主动发言**：默认开启，允许女仆主动决定沉默一段时间

「女仆互聊」设置：

- **基础**：总开关（默认关闭）、最小与最大触发间隔（秒）、玩家距离（格）、女仆间距离（格）
- **上下文与连续对话**：保留轮数（问/答算一轮，超限后仅保留最近一条消息）、连续概率（每轮回答后按此概率继续）、最大链长（一次互聊的消息条数上限，连续概率拉满时的兜底）

### 玩家独立设置

对着女仆打开 AI 聊天输入界面（通常是按 T 键），点左侧 💬 按钮打开女仆设置：

- **自言自语 / 互聊**：支持单独关闭自言自语/互聊
- **睡觉安静**：开启后，女仆睡觉时不再触发自言自语/互聊
- **自定义 Prompt**：支持为「全部女仆」和「这只女仆」分别填写提示词
- **Tool调用**：全局与单只开关，开启后这只女仆的自言自语/互聊可以调用工具
- **上下文设置**：可逐项选择环境信息进入随机池、必定进入或必定不进入；历史上下文可选全量、精简或检索模式
- **思考气泡**：只控制你看到的自话/互聊等待、工具提示与思考气泡，不影响最终回答、欢迎语与普通聊天
- **预制内容（实验性）**：默认关闭，开启后，会自动保存内容作为预制来源，符合条件时会尝试使用预制回复；自定义预制内容见 [预制内容使用文档](https://github.com/ximeng-y/TouhouLittleMaid-Self-Talk/blob/neoforge-1.21.1/docs/custom-prebuild-message/zh_cn.md)

## 许可

[MIT](LICENSE)

---

# TLM Self-Talk (English)

A mod that adds **self-talk / welcome greetings / maid-to-maid chats** to Touhou Little Maid maids.

## Features

- **Maid self-talk**: The maid randomly talks to herself when the owner is online, or when the owner is offline but other players are nearby
- **Welcome greetings**: The maid greets her owner when they log in — no distance limit; any maid in loaded chunks can trigger
- **Maid-to-maid chat**: A maid will randomly strike up a conversation with maids near her
- **No persona, no talking**: Maids without a persona never trigger and none is auto-generated, avoiding the token cost of auto-generating a persona
- **Structured persona**: The persona page supports whole persona and structured persona modes; the structured mode has four sections (identity, personality, background, hobbies) and can selectively inject persona sections as the situation requires
- **Context control**: When self-talk history exceeds the configured limit, the maid only refers to the latest entry to keep the context from growing too large. Earlier entries remain visible in chat
- **Random in-game context**: Randomly injects context such as location / nearby entities / equipment to make self-talk more varied
- **Environment awareness**: Maids notice nearby deaths, player injuries, their own injuries / burning / drowning, and their own shrine revivals and kills, and bring them into the next self-talk or inter-chat
- **Overhearing player chat**: Maids may remember what nearby players said and bring it up in later chats
- **Custom Prompt**: Customize the prompts used for self-talk / maid-to-maid chats for your own maids; supports both an all-maids setting and independent per-maid settings
- **Tool calls**: Off by default. When enabled, maids may switch states, fetch environment info, etc. on their own during self-talk / maid-to-maid chats. **Incurs extra token cost**
- **Pause and resume automatic chat**: Maids can use tools to stay quiet for a while and resume early. They can still reply to their owner while paused
- **Per-player switch**: Each player can toggle self-talk and maid-to-maid chat for individual maids; hosts and server administrators can control the master switch in Server Settings
- **Trigger cooldown**: A configurable random interval range between triggers
- **Quiet while sleeping**: Allows maids to stay quiet while sleeping — self-talk and inter-chat won't trigger while they sleep
- **Visible in chat**: Self-talk and maid-to-maid chats are visible to nearby players
- **Prebuilt content (experimental)**: see the [prebuilt content guide](https://github.com/ximeng-y/TouhouLittleMaid-Self-Talk/blob/neoforge-1.21.1/docs/custom-prebuild-message/en_us.md)

## Requirements

| Loader | Minecraft | Java | Touhou Little Maid |
| --- | --- | --- | --- |
| NeoForge | 1.21.1 | 21 | 1.5.3 |
| Forge | 1.20.1 | 17 | 1.5.3 |

## Installation

1. Install the mod: download the jar for your version (both client and server must install it, using the same platform and version)
2. Automatic chat is on by default, and updates keep your existing setting. To change it, open Maid Settings → Server Settings → "Enable Automatic Chat". Maid Inter-Chat remains off by default and has its own setting.

## Usage

### Configuration

Administrators can configure global settings in Maid Settings → Server Settings:

- **State 1 / State 2**: enable switch, min/max trigger interval (seconds, typed input with range validation), player radius, and self-talk keep count for owner online / offline
- **Welcome**: the greeting trigger window after the owner logs in
- **Tool Calls**: off by default; when on, maids may call tools during self-talk / inter-chat
- **Environment Awareness**: controls whether maids notice nearby deaths, player injuries, their own injuries / burning / drowning, and creatures they kill themselves
- **Overhearing Player Chat**: on by default; configure the hearing range and probabilities
- **Pause and Resume Automatic Chat**: on by default; maids can choose to stay quiet for a while

In the "Maid Inter-Chat" section:

- **Basics**: master switch (off by default), min/max trigger interval (seconds), player range (blocks), and maid range (blocks)
- **Context & chain**: keep rounds (a Q/A counts as one round; only the latest message remains when exceeded), chain probability (chance to continue after each reply), max chain length (hard cap on messages per session, guarding against maxed-out chain probability)

### Per-player settings

Open the maid's AI chat input screen (usually by pressing T) and click the 💬 button on the left to open the Maid Settings:

- **Self-talk / Inter-chat**: turn self-talk / inter-chat off individually
- **Sleep Quiet**: when on, self-talk / inter-chat no longer trigger while the maid is sleeping
- **Custom Prompt**: fill in separate prompts for all maids and for this maid
- **Tool**: global and per-maid switches; when enabled, this maid's self-talk / inter-chat can call tools
- **Context Settings**: choose per entry whether environment info enters the random pool, is always included, or is never included; history context can be full, compact, or retrieval mode
- **Thinking Bubbles**: controls only the waiting, tool-status and reasoning bubbles you see during self-talk / inter-chat; final replies, welcome messages and normal chat are unaffected
- **Prebuilt content (experimental)**: off by default; when on, generated content is automatically saved as a prebuilt source and reused when conditions match; see the [prebuilt content guide](https://github.com/ximeng-y/TouhouLittleMaid-Self-Talk/blob/neoforge-1.21.1/docs/custom-prebuild-message/en_us.md) for custom prebuilt content

## License

[MIT](LICENSE)
