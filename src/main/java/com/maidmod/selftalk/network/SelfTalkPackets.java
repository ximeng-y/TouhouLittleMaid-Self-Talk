package com.maidmod.selftalk.network;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.maidmod.selftalk.Config;
import com.maidmod.selftalk.EnvironmentContextMode;
import com.maidmod.selftalk.EnvironmentContextOption;
import com.maidmod.selftalk.EnvironmentContextSettings;
import com.maidmod.selftalk.HistoryContextMode;
import com.maidmod.selftalk.MaidPersonaConfig;
import com.maidmod.selftalk.MaidPersonaHost;
import com.maidmod.selftalk.MaidPersonaRuntime;
import com.maidmod.selftalk.MaidSelfTalkMod;
import com.maidmod.selftalk.PlayerSettingsStore;
import com.maidmod.selftalk.PrebuiltReuseParameters;
import com.maidmod.selftalk.SelfTalkAttachments;
import com.maidmod.selftalk.ServerSettingsService;
import com.maidmod.selftalk.client.MaidPersonaSplitClient;
import com.maidmod.selftalk.client.SelfTalkPlayerSettingsClient;
import com.maidmod.selftalk.persona.PersonaSplitService;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 玩家设置网络包注册与处理（自话 + 互聊）。
 * <p>
 * 由主类通过 {@code modEventBus.addListener(SelfTalkPackets::register)} 手动注册。
 */
public final class SelfTalkPackets {

    /** 单只关闭名单容量上限：防恶意客户端用任意 UUID 无限撑大附件与存档（每次写入还有全量拷贝放大） */
    private static final int MAX_MAID_OVERRIDES = 256;
    /** 自定义 Prompt 服务端存储上限（字符）：界面输入框同步限长，流侧另有 2200 兜底 */
    private static final int MAX_CUSTOM_PROMPT_LENGTH = 2048;
    /** 每玩家每秒最多处理的设置包数（正常 UI 操作远低于此，仅防包风暴） */
    private static final int MAX_CONFIG_PACKETS_PER_SECOND = 20;
    /** 玩家 UUID -> [上次处理的秒, 该秒内处理数]（仅服务端主线程访问；玩家登出时随 removeRateEntry 清理） */
    private static final Map<UUID, long[]> PACKET_RATE = new HashMap<>();

    private SelfTalkPackets() {
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        // v9：环境上下文目录由 32 项扩展至 35 项（新增女仆自身饰品、女仆 Curios 饰品、主人 Curios 饰品），
        // 并新增两个 availability 值（Curios 未安装／女仆 Curios 被关闭）；
        // v10：新增结构化人设草稿的保存请求/结果确认 payload（C2S Save + S2C SaveResponse），
        // 以及新等待气泡 serializer 类型 ID（maid_self_talk:autonomous_waiting）；
        // v11：环境上下文目录由 35 项扩展至 37 项（新增神龛复活、女仆自身击杀），
        // 响应包行数与取值域随之变化，包结构不变；
        // v12：人设保存 payload 扩展为「模式 + 四栏」整份配置并带女仆 UUID，回包同样带 UUID
        // 与服务端确认后的完整配置；
        // v13：新增 AI 拆分人设的请求/结果 payload（C2S SplitRequest + S2C SplitResponse）；
        // v14：新增预制复用设置三包（C2S Request/Set + S2C Response，服务端权威快照协议）；
        // v15：预制复用 Set 增加整数 value 字段与 5~10 号参数操作码，Response 增加管理员身份、
        // 服务器默认参数、个人参数权限、跟随状态与已存个人值字段（issue #108）；
        // 人设保存请求新增 confirmMode 标记（显式保存确认模式 / 仅内容保存由服务端保留当前实际模式），
        // 页面「保存」「保存并退出」接管为本 mod 显式保存入口，离页自动保存不再改变实际模式；
        // v16：预制复用 Set 新增 11 号操作码（「保存并复用预制语音」世界开关，仅管理员，value 0／1），
        // Response 新增 prebuiltAudioEnabled 布尔字段；
        // v17：自定义 Prompt 存储上限 500 → 2048、流上限 600 → 2200；结构化人设由「四栏合计 4096」
        // 改为「每栏各自 4096」，单栏流上限不变，保存校验改为逐栏；
        // 同样不做向后兼容：NeoForge 按版本串强制协商，不匹配版本互相拒绝进服，升级需客户端与服务端同步；
        // v18：新增服务器设置整页三包（C2S Request/Set + S2C Response，49 项固定顺序），
        // 预制复用 Set 撤下 8~11 管理员操作码（管理员写入改由服务器设置 Set 统一提交）
        PayloadRegistrar registrar = event.registrar(MaidSelfTalkMod.MODID).versioned("18");
        registrar.playToServer(SelfTalkConfigRequestPayload.TYPE, SelfTalkConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleConfigRequest);
        registrar.playToServer(SelfTalkConfigSetPayload.TYPE, SelfTalkConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleConfigSet);
        registrar.playToClient(SelfTalkConfigResponsePayload.TYPE, SelfTalkConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleConfigResponse);
        registrar.playToServer(InterChatConfigRequestPayload.TYPE, InterChatConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleInterChatRequest);
        registrar.playToServer(InterChatConfigSetPayload.TYPE, InterChatConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleInterChatSet);
        registrar.playToClient(InterChatConfigResponsePayload.TYPE, InterChatConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleInterChatResponse);
        registrar.playToServer(SleepQuietConfigRequestPayload.TYPE, SleepQuietConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleSleepQuietRequest);
        registrar.playToServer(SleepQuietConfigSetPayload.TYPE, SleepQuietConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleSleepQuietSet);
        registrar.playToClient(SleepQuietConfigResponsePayload.TYPE, SleepQuietConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleSleepQuietResponse);
        registrar.playToServer(CustomPromptConfigRequestPayload.TYPE, CustomPromptConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleCustomPromptRequest);
        registrar.playToServer(CustomPromptConfigSetPayload.TYPE, CustomPromptConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleCustomPromptSet);
        registrar.playToClient(CustomPromptConfigResponsePayload.TYPE, CustomPromptConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleCustomPromptResponse);
        registrar.playToServer(ToolConfigRequestPayload.TYPE, ToolConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleToolRequest);
        registrar.playToServer(ToolConfigSetPayload.TYPE, ToolConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleToolSet);
        registrar.playToClient(ToolConfigResponsePayload.TYPE, ToolConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleToolResponse);
        registrar.playToServer(EnvironmentContextConfigRequestPayload.TYPE,
                EnvironmentContextConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleEnvironmentContextRequest);
        registrar.playToServer(EnvironmentContextConfigSetPayload.TYPE,
                EnvironmentContextConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleEnvironmentContextSet);
        registrar.playToServer(EnvironmentContextNaturalLanguageSetPayload.TYPE,
                EnvironmentContextNaturalLanguageSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleEnvironmentContextNaturalLanguageSet);
        registrar.playToServer(HistoryContextModeSetPayload.TYPE,
                HistoryContextModeSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleHistoryContextModeSet);
        registrar.playToClient(EnvironmentContextConfigResponsePayload.TYPE,
                EnvironmentContextConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleEnvironmentContextResponse);
        registrar.playToServer(MaidPersonaSavePayload.TYPE, MaidPersonaSavePayload.STREAM_CODEC,
                SelfTalkPackets::handlePersonaSave);
        registrar.playToClient(MaidPersonaSaveResponsePayload.TYPE, MaidPersonaSaveResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handlePersonaSaveResponse);
        registrar.playToServer(MaidPersonaSplitRequestPayload.TYPE, MaidPersonaSplitRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handlePersonaSplitRequest);
        registrar.playToClient(MaidPersonaSplitResponsePayload.TYPE, MaidPersonaSplitResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handlePersonaSplitResponse);
        registrar.playToServer(ReuseConfigRequestPayload.TYPE, ReuseConfigRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleReuseConfigRequest);
        registrar.playToServer(ReuseConfigSetPayload.TYPE, ReuseConfigSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleReuseConfigSet);
        registrar.playToClient(ReuseConfigResponsePayload.TYPE, ReuseConfigResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleReuseConfigResponse);
        registrar.playToServer(ServerSettingsRequestPayload.TYPE, ServerSettingsRequestPayload.STREAM_CODEC,
                SelfTalkPackets::handleServerSettingsRequest);
        registrar.playToServer(ServerSettingsSetPayload.TYPE, ServerSettingsSetPayload.STREAM_CODEC,
                SelfTalkPackets::handleServerSettingsSet);
        registrar.playToClient(ServerSettingsResponsePayload.TYPE, ServerSettingsResponsePayload.STREAM_CODEC,
                SelfTalkPackets::handleServerSettingsResponse);
    }

    /** 服务端：响应玩家的自话设置查询（全局值 + 请求女仆的单只有效值；1.1.2 起读世界存档、离线亦可查） */
    private static void handleConfigRequest(SelfTalkConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.maidUuid() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                boolean adminEnabled = Config.PLAYER_OPTION_ENABLED.get();
                boolean globalEnabled = PlayerSettingsStore.isSelfTalkEnabled(serverPlayer.server, serverPlayer.getUUID());
                boolean maidEnabled = globalEnabled && !PlayerSettingsStore.isSelfTalkMaidDisabled(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid());
                context.reply(new SelfTalkConfigResponsePayload(adminEnabled, globalEnabled, maidEnabled));
            }
        });
    }

    /** 服务端：保存玩家自话设置（maidUuid 为空 → 全局开关；非空 → 单只关闭名单） */
    private static void handleConfigSet(SelfTalkConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && allowConfigPacket(serverPlayer.getUUID())) {
                if (payload.maidUuid().isEmpty()) {
                    PlayerSettingsStore.setSelfTalkEnabled(serverPlayer.server, serverPlayer.getUUID(), payload.enabled());
                } else {
                    // 归属校验：仅允许主人操作自己拥有的女仆，防伪造 UUID 污染名单
                    if (!isOwnedMaid(serverPlayer, payload.maidUuid().get())) {
                        return;
                    }
                    // 名单只存关闭项：关闭时新增条目，重新开启时移除，避免名单膨胀。
                    // 容量上限：新增键时校验，防恶意客户端伪造任意 UUID 无限撑大世界存档
                    if (!payload.enabled() && !PlayerSettingsStore.isSelfTalkMaidDisabled(
                            serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get())
                            && PlayerSettingsStore.countMaidOverrides(serverPlayer.server,
                            SelfTalkAttachments.LEVEL_SELF_TALK_MAID_OVERRIDES, serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
                        MaidSelfTalkMod.LOGGER.warn("Player {} self-talk maid override list full ({}), ignored",
                                serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
                        return;
                    }
                    PlayerSettingsStore.setSelfTalkMaidDisabled(serverPlayer.server,
                            serverPlayer.getUUID(), payload.maidUuid().get(), !payload.enabled());
                }
            }
        });
    }

    /** 服务端：响应玩家的互聊设置查询（全局值 + 请求女仆的单只有效值；1.1.2 起读世界存档、离线亦可查） */
    private static void handleInterChatRequest(InterChatConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.maidUuid() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                boolean adminEnabled = Config.PLAYER_OPTION_ENABLED.get();
                boolean globalEnabled = PlayerSettingsStore.isInterChatEnabled(serverPlayer.server, serverPlayer.getUUID());
                boolean maidEnabled = globalEnabled && !PlayerSettingsStore.isInterChatMaidDisabled(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid());
                context.reply(new InterChatConfigResponsePayload(adminEnabled, globalEnabled, maidEnabled));
            }
        });
    }

    /** 服务端：保存玩家互聊设置（maidUuid 为空 → 全局开关；非空 → 单只关闭名单） */
    private static void handleInterChatSet(InterChatConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && allowConfigPacket(serverPlayer.getUUID())) {
                if (payload.maidUuid().isEmpty()) {
                    PlayerSettingsStore.setInterChatEnabled(serverPlayer.server, serverPlayer.getUUID(), payload.enabled());
                } else {
                    // 归属校验：仅允许主人操作自己拥有的女仆，防伪造 UUID 污染名单
                    if (!isOwnedMaid(serverPlayer, payload.maidUuid().get())) {
                        return;
                    }
                    // 名单只存关闭项：关闭时新增条目，重新开启时移除，避免名单膨胀
                    if (!payload.enabled() && !PlayerSettingsStore.isInterChatMaidDisabled(
                            serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get())
                            && PlayerSettingsStore.countMaidOverrides(serverPlayer.server,
                            SelfTalkAttachments.LEVEL_INTER_CHAT_MAID_OVERRIDES, serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
                        MaidSelfTalkMod.LOGGER.warn("Player {} inter-chat maid override list full ({}), ignored",
                                serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
                        return;
                    }
                    PlayerSettingsStore.setInterChatMaidDisabled(serverPlayer.server,
                            serverPlayer.getUUID(), payload.maidUuid().get(), !payload.enabled());
                }
            }
        });
    }

    /**
     * 服务端：响应玩家的「睡觉时安静」设置查询。
     * 该设置不受管理员 Config.PLAYER_OPTION_ENABLED 控制（response 无 admin 字段）。
     * maidEnabled = 全局安静 或 单只名单含该女仆（全局 false 时名单才生效）。
     */
    private static void handleSleepQuietRequest(SleepQuietConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.maidUuid() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                boolean globalEnabled = PlayerSettingsStore.isSleepQuietGlobal(serverPlayer.server, serverPlayer.getUUID());
                boolean maidEnabled = globalEnabled || PlayerSettingsStore.isSleepQuietMaid(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid());
                context.reply(new SleepQuietConfigResponsePayload(globalEnabled, maidEnabled));
            }
        });
    }

    /** 服务端：保存玩家「睡觉时安静」设置（maidUuid 为空 → 全局开关；非空 → 单只安静名单，仅全局 false 时生效） */
    private static void handleSleepQuietSet(SleepQuietConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && allowConfigPacket(serverPlayer.getUUID())) {
                if (payload.maidUuid().isEmpty()) {
                    PlayerSettingsStore.setSleepQuietGlobal(serverPlayer.server, serverPlayer.getUUID(), payload.enabled());
                } else {
                    // 归属校验：仅允许主人操作自己拥有的女仆，防伪造 UUID 污染名单
                    if (!isOwnedMaid(serverPlayer, payload.maidUuid().get())) {
                        return;
                    }
                    // 新增安静条目时校验容量上限（防恶意客户端伪造任意 UUID 无限撑大世界存档）
                    if (payload.enabled() && !PlayerSettingsStore.isSleepQuietMaid(
                            serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get())
                            && PlayerSettingsStore.countMaidOverrides(serverPlayer.server,
                            SelfTalkAttachments.LEVEL_SLEEP_QUIET_MAID_OVERRIDES, serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
                        MaidSelfTalkMod.LOGGER.warn("Player {} sleep-quiet maid override list full ({}), ignored",
                                serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
                        return;
                    }
                    PlayerSettingsStore.setSleepQuietMaid(serverPlayer.server,
                            serverPlayer.getUUID(), payload.maidUuid().get(), payload.enabled());
                }
            }
        });
    }

    /**
     * 服务端：响应玩家的自定义 Prompt 设置查询（全局段 + 请求女仆的单只段 + 覆盖开关）。
     * 返回的是存档原文（未清洗）；清洗只在构造请求注入时做，界面须原样回显玩家输入。
     */
    private static void handleCustomPromptRequest(CustomPromptConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.maidUuid() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                boolean adminEnabled = Config.PLAYER_OPTION_ENABLED.get();
                String globalPrompt = PlayerSettingsStore.getCustomPromptGlobal(
                        serverPlayer.server, serverPlayer.getUUID());
                String maidPrompt = PlayerSettingsStore.getCustomPromptForMaid(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid());
                boolean overrideEnabled = PlayerSettingsStore.isCustomPromptOverrideEnabled(
                        serverPlayer.server, serverPlayer.getUUID());
                context.reply(new CustomPromptConfigResponsePayload(
                        adminEnabled, globalPrompt, maidPrompt, overrideEnabled));
            }
        });
    }

    /**
     * 服务端：保存玩家自定义 Prompt（三种意图互斥，一次只表达一种写入）。
     * maidUuid 空 + prompt → 写全局段；maidUuid 有值 + prompt → 写单只段（校验归属）；
     * override 有值（maidUuid 必须为空）→ 写覆盖开关。
     */
    private static void handleCustomPromptSet(CustomPromptConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer && allowConfigPacket(serverPlayer.getUUID()))) {
                return;
            }
            // 管理员闸门（纵深防御）：关闭玩家自定义配置时拒绝写入，
            // 注入侧另有同闸门兜底（已落盘的 Prompt 不会生效）
            if (!Config.PLAYER_OPTION_ENABLED.get()) {
                return;
            }
            boolean hasPrompt = payload.prompt().isPresent();
            boolean hasOverride = payload.override().isPresent();
            // 意图互斥：prompt 与 override 恰有其一，否则拒绝
            if (hasPrompt == hasOverride) {
                return;
            }
            if (hasOverride) {
                // 覆盖开关是玩家级设置，不接受女仆维度（防歧义包）
                if (payload.maidUuid().isPresent()) {
                    return;
                }
                PlayerSettingsStore.setCustomPromptOverride(
                        serverPlayer.server, serverPlayer.getUUID(), payload.override().get());
                return;
            }
            String prompt = sanitizePromptText(payload.prompt().get());
            if (payload.maidUuid().isEmpty()) {
                PlayerSettingsStore.setCustomPromptGlobal(serverPlayer.server, serverPlayer.getUUID(), prompt);
            } else {
                // 归属校验：仅允许主人操作自己拥有的女仆，防伪造 UUID 污染他人数据
                if (!isOwnedMaid(serverPlayer, payload.maidUuid().get())) {
                    return;
                }
                // Prompt 单只条目数上限（防恶意客户端伪造任意 UUID 无限撑大世界存档）；
                // 已存在条目的改写不计数（与两个布尔名单 handler 的容量检查口径一致）
                if (!prompt.isBlank() && PlayerSettingsStore.getCustomPromptForMaid(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get()).isBlank()
                        && PlayerSettingsStore.countMaidPromptEntries(
                        serverPlayer.server, SelfTalkAttachments.LEVEL_CUSTOM_PROMPT_MAID,
                        serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
                    MaidSelfTalkMod.LOGGER.warn("Player {} custom prompt maid list full ({}), ignored",
                            serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
                    return;
                }
                PlayerSettingsStore.setCustomPromptForMaid(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get(), prompt);
            }
        });
    }

    /** 服务端：响应玩家的 Tool 调用设置查询（两个管理员字段分开返回，界面提示语可区分关闸原因） */
    private static void handleToolRequest(ToolConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.maidUuid() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                boolean adminEnabled = Config.PLAYER_OPTION_ENABLED.get();
                boolean toolAdminEnabled = Config.TOOL_CALL_ENABLED.get();
                boolean globalEnabled = PlayerSettingsStore.isToolCallGlobal(
                        serverPlayer.server, serverPlayer.getUUID());
                boolean maidEnabled = globalEnabled && !PlayerSettingsStore.isToolCallMaidDisabled(
                        serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid());
                context.reply(new ToolConfigResponsePayload(
                        adminEnabled, toolAdminEnabled, globalEnabled, maidEnabled));
            }
        });
    }

    /** 服务端：保存玩家 Tool 调用设置（maidUuid 为空 → 全局开关；非空 → 单只关闭名单） */
    private static void handleToolSet(ToolConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && allowConfigPacket(serverPlayer.getUUID())) {
                // 管理员双闸（纵深防御，与 handleCustomPromptSet 对齐）：任一关闸期间拒绝写入，
                // 防「预埋等开闸」；派发侧 isToolCallEnabledForMaid 另有同条件双闸兜底
                if (!Config.PLAYER_OPTION_ENABLED.get() || !Config.TOOL_CALL_ENABLED.get()) {
                    return;
                }
                if (payload.maidUuid().isEmpty()) {
                    PlayerSettingsStore.setToolCallGlobal(serverPlayer.server, serverPlayer.getUUID(), payload.enabled());
                } else {
                    // 归属校验：仅允许主人操作自己拥有的女仆，防伪造 UUID 污染名单
                    if (!isOwnedMaid(serverPlayer, payload.maidUuid().get())) {
                        return;
                    }
                    // 名单只存关闭项：关闭时新增条目，重新开启时移除，避免名单膨胀。
                    // 容量上限：新增键时校验，防恶意客户端伪造任意 UUID 无限撑大世界存档
                    if (!payload.enabled() && !PlayerSettingsStore.isToolCallMaidDisabled(
                            serverPlayer.server, serverPlayer.getUUID(), payload.maidUuid().get())
                            && PlayerSettingsStore.countMaidOverrides(serverPlayer.server,
                            SelfTalkAttachments.LEVEL_TOOL_CALL_MAID_OVERRIDES, serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
                        MaidSelfTalkMod.LOGGER.warn("Player {} tool-call maid override list full ({}), ignored",
                                serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
                        return;
                    }
                    PlayerSettingsStore.setToolCallMaidDisabled(serverPlayer.server,
                            serverPlayer.getUUID(), payload.maidUuid().get(), !payload.enabled());
                }
            }
        });
    }

    /**
     * 服务端：响应玩家环境上下文设置查询（权威全量快照）。
     * <p>
     * 管理员不允许编辑时<b>照样返回完整快照</b>供查看（界面需显示已存偏好并说明为何不可改）；
     * 被限流丢弃的请求不回包，不能借「回包」绕过限流扩大流量。
     */
    private static void handleEnvironmentContextRequest(EnvironmentContextConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.sessionId() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                context.reply(EnvironmentContextConfigResponsePayload.snapshot(
                        serverPlayer.server, serverPlayer.getUUID(), payload.sessionId(), payload.seq()));
            }
        });
    }

    /**
     * 服务端：保存环境上下文单项模式（纵深防御，不信任客户端）。
     * <p>
     * 逐项复检管理权限、合法 key、合法 mode 与服务端功能可用性：任一条不过就只回快照、不改存档。
     * 同值 Set 也回快照（客户端据此清掉「同步中」），但存储层删键/写键是幂等的，无额外标脏。
     * <p>
     * 这里刻意<b>不</b>把「管理员禁用／提供者未注册」当作非法 key：这些偏好必须保留，功能恢复后继续生效。
     */
    private static void handleEnvironmentContextSet(EnvironmentContextConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer) || payload.sessionId() == null
                    || !allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            EnvironmentContextOption option = EnvironmentContextOption.byKey(payload.contextKey());
            EnvironmentContextMode mode = EnvironmentContextMode.fromId(payload.modeId());
            if (option != null && mode != null
                    && Config.PLAYER_OPTION_ENABLED.get()
                    && EnvironmentContextSettings.availabilityOf(option).configurable()) {
                PlayerSettingsStore.setEnvironmentContextMode(
                        serverPlayer.server, serverPlayer.getUUID(), option, mode);
            }
            context.reply(EnvironmentContextConfigResponsePayload.snapshot(
                    serverPlayer.server, serverPlayer.getUUID(), payload.sessionId(), payload.seq()));
        });
    }

    /**
     * 服务端：保存「环境信息自然语言化」总开关（纵深防御，不信任客户端）。
     * <p>
     * 与 35 项设置共用同一个浮层会话：玩家 UUID 一律取连接上的 {@code ServerPlayer}，
     * 包内不携带玩家或女仆 UUID；限流沿用 {@link #allowConfigPacket}。
     * 管理员允许时保存，不允许时只回快照、<b>不</b>改存档——玩家原来的 true 必须保留。
     * 除被限流直接丢弃外，一律回完整环境上下文快照（与 35 项设置同一份，客户端整包应用）。
     */
    private static void handleEnvironmentContextNaturalLanguageSet(
            EnvironmentContextNaturalLanguageSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer) || payload.sessionId() == null
                    || !allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            if (Config.PLAYER_OPTION_ENABLED.get()) {
                PlayerSettingsStore.setEnvironmentContextNaturalLanguageEnabled(
                        serverPlayer.server, serverPlayer.getUUID(), payload.enabled());
            }
            context.reply(EnvironmentContextConfigResponsePayload.snapshot(
                    serverPlayer.server, serverPlayer.getUUID(), payload.sessionId(), payload.seq()));
        });
    }

    /**
     * 服务端：保存历史上下文模式（纵深防御，不信任客户端）。
     * <p>
     * 与环境上下文共用同一个浮层会话与同一套限流；玩家 UUID 一律取连接上的 {@code ServerPlayer}，
     * 包内不携带玩家或女仆 UUID。非法模式值不保存、只回当前权威快照。
     * 管理员允许时保存，不允许时只回快照、<b>不</b>改存档——玩家原来的选择必须保留。
     */
    private static void handleHistoryContextModeSet(HistoryContextModeSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer) || payload.sessionId() == null
                    || !allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            HistoryContextMode mode = HistoryContextMode.fromId(payload.modeId());
            if (mode != null && Config.PLAYER_OPTION_ENABLED.get()) {
                PlayerSettingsStore.setHistoryContextMode(serverPlayer.server, serverPlayer.getUUID(), mode);
            }
            context.reply(EnvironmentContextConfigResponsePayload.snapshot(
                    serverPlayer.server, serverPlayer.getUUID(), payload.sessionId(), payload.seq()));
        });
    }

    /**
     * Prompt 写入清洗：长度截断 2048、去除 NUL 与 CR（防超大包与控制字符污染存档）。
     * 段标签/零宽字符的剥除不在此处——那是请求注入时的职责（SegmentTags.stripTagsFromPlayerInput），
     * 界面与存档保留玩家原文。
     */
    private static String sanitizePromptText(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.replace("\0", "").replace("\r", "");
        if (cleaned.length() > MAX_CUSTOM_PROMPT_LENGTH) {
            cleaned = cleaned.substring(0, MAX_CUSTOM_PROMPT_LENGTH);
        }
        return cleaned;
    }

    /** 校验女仆是否存在且属于该玩家（防伪造 UUID 写入他人女仆或不存在实体的条目） */
    private static boolean isOwnedMaid(ServerPlayer player, UUID maidUuid) {
        return player.serverLevel().getEntity(maidUuid) instanceof EntityMaid maid
                && player.getUUID().equals(maid.getOwnerUUID());
    }

    /** 每玩家每秒限流：防恶意客户端包风暴（正常设置界面操作远低于该频率；人设拆分链共用） */
    public static boolean allowConfigPacket(UUID playerUuid) {
        long second = System.currentTimeMillis() / 1000;
        long[] entry = PACKET_RATE.get(playerUuid);
        if (entry == null) {
            PACKET_RATE.put(playerUuid, new long[]{second, 1});
            return true;
        }
        if (entry[0] != second) {
            entry[0] = second;
            entry[1] = 1;
            return true;
        }
        if (entry[1] >= MAX_CONFIG_PACKETS_PER_SECOND) {
            MaidSelfTalkMod.LOGGER.warn("Player {} exceeded config packet rate limit", playerUuid);
            return false;
        }
        entry[1]++;
        return true;
    }

    /** 玩家登出时清理限流条目，防长期多人服务端内存缓慢增长 */
    public static void removeRateEntry(UUID playerUuid) {
        PACKET_RATE.remove(playerUuid);
    }

    /** 客户端：收到自话设置响应 */
    private static void handleConfigResponse(SelfTalkConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onConfigResponse(payload));
    }

    /** 客户端：收到互聊设置响应 */
    private static void handleInterChatResponse(InterChatConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onInterChatConfigResponse(payload));
    }

    /** 客户端：收到「睡觉时安静」设置响应 */
    private static void handleSleepQuietResponse(SleepQuietConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onSleepQuietConfigResponse(payload));
    }

    /** 客户端：收到自定义 Prompt 设置响应 */
    private static void handleCustomPromptResponse(CustomPromptConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onCustomPromptConfigResponse(payload));
    }

    /** 客户端：收到 Tool 调用设置响应 */
    private static void handleToolResponse(ToolConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onToolConfigResponse(payload));
    }

    /**
     * 服务端：女仆人设配置保存（模式 + 四栏，整份替换）。
     * <p>
     * 与其它设置包共用每秒限流，但<b>一律回包</b>：结果码把这个请求为何没写进去如实告诉客户端，
     * 页面不会把「包已发出」当成保存成功。实体查找与写入都在服务端主线程执行
     * （{@code enqueueWork}）；四栏原文直存不做清洗，只按合计长度校验。
     */
    private static void handlePersonaSave(MaidPersonaSavePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer)) {
                return;
            }
            MaidPersonaSaveResponsePayload response = savePersona(serverPlayer, payload);
            if (response != null) {
                context.reply(response);
            }
        });
    }

    /** 实际写入路径：按顺序校验后按保存意图构造配置并整份替换宿主，返回固定结果码对应回包（null = 无法匹配的请求，丢弃） */
    private static MaidPersonaSaveResponsePayload savePersona(ServerPlayer player, MaidPersonaSavePayload payload) {
        UUID requestId = payload.requestId();
        UUID maidUuid = payload.maidUuid();
        if (requestId == null) {
            // 请求 id 缺失则回包无从匹配，直接丢弃（页面在等待超时后自行解除，不会误判为成功）
            return null;
        }
        int entityId = payload.entityId();
        if (!allowConfigPacket(player.getUUID())) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_RATE_LIMITED);
        }
        if (!(player.serverLevel().getEntity(entityId) instanceof EntityMaid maid)) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_NOT_LOADED);
        }
        // 双重身份校验：实体 id 只在单连接、单维度内有效，必须同时核对 UUID，
        // 否则实体 id 复用（旧女仆卸载、新女仆顶上同一 id）会让请求改到另一只女仆身上
        if (maidUuid == null || !maid.getUUID().equals(maidUuid)) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_NOT_LOADED);
        }
        if (!maid.isOwnedBy(player)) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_NOT_OWNER);
        }
        // 拆分在途：本 mod 的模式/四栏保存与整理互斥。页面已锁，这里是绕过客户端门禁的第二道；
        // 拒绝时不触碰已存人设，客户端保留编辑内容与旧基线（不调 replace/onConfigChanged）
        if (PersonaSplitService.isSplitting(maidUuid)) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_BUSY);
        }
        // 按保存意图构造最终配置：显式保存采用请求配置；内容保存读取处理请求当时的服务端配置
        // 合并新四栏，不使用客户端传来的模式
        MaidPersonaConfig config = payload.confirmMode()
                ? payload.toConfig()
                : MaidPersonaHost.configOf(maid).withDraft(payload.toDraft());
        if (!config.draft().withinLimit()) {
            // 长度按四栏各自上限判定（模式标签是固定短值）
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_TOO_LONG);
        }
        // 整份替换：模式与四栏一次写入，不逐栏写入，也不触碰原版整段人设
        if (!MaidPersonaHost.replace(maid, config)) {
            return MaidPersonaSaveResponsePayload.failure(requestId, entityId, maidUuid,
                    MaidPersonaSaveResponsePayload.RESULT_UNAVAILABLE);
        }
        // 配置已变：清理人设索引与在链召回结果，并作废旧快照的在途规划
        MaidPersonaRuntime.onConfigChanged(maid);
        return MaidPersonaSaveResponsePayload.ok(requestId, entityId, maidUuid, config);
    }


    /** 客户端：收到草稿保存结果（会话匹配在页面内完成，非当前页面直接丢弃） */
    private static void handlePersonaSaveResponse(MaidPersonaSaveResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onPersonaSaveResponse(payload));
    }

    /** 服务端：AI 拆分人设请求（校验与任务管理在 PersonaSplitService，失败同样回固定结果码） */
    private static void handlePersonaSplitRequest(MaidPersonaSplitRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer) {
                PersonaSplitService.handleSplitRequest(serverPlayer, payload.requestId(),
                        payload.entityId(), payload.maidUuid(), payload.sourceText());
            }
        });
    }

    /** 客户端：收到 AI 拆分结果（登记与身份匹配在整理缓存内完成，未登记的响应直接丢弃） */
    private static void handlePersonaSplitResponse(MaidPersonaSplitResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> MaidPersonaSplitClient.onSplitResponse(payload));
    }

    /** 客户端：收到环境上下文设置响应（会话/序号校验在客户端浮层内完成） */
    private static void handleEnvironmentContextResponse(EnvironmentContextConfigResponsePayload payload,
                                                         IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onEnvironmentContextResponse(payload));
    }

    /**
     * 服务端：响应玩家的预制复用设置查询（已存偏好快照：全局默认 + 单只三态 + 管理员闸门）。
     * <p>
     * 与环境上下文共用 {@link #allowConfigPacket} 限流；读路径无副作用，女仆维度
     * <b>不做</b>归属校验——非本人女仆在存档中本就无条目，自然读到「跟随默认」。
     */
    private static void handleReuseConfigRequest(ReuseConfigRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.sessionId() != null
                    && allowConfigPacket(serverPlayer.getUUID())) {
                context.reply(ReuseConfigResponsePayload.snapshot(
                        serverPlayer, payload.sessionId(), payload.seq(), payload.maidUuid()));
            }
        });
    }

    /**
     * 服务端：保存预制复用设置（绝对操作码 0~7，纵深防御，不信任客户端）。
     * <p>
     * 管理员禁用时<b>不改写任何已存偏好</b>（防「预埋等开闸」），仍回权威快照让界面
     * 显示原偏好与关闸状态。全局操作（0/1）要求女仆维度为空，单只操作（2/3/4）要求
     * 女仆 UUID 非空；形状不符的歧义包直接丢弃不回包。
     * <p>
     * 归属校验失败、容量已满、非法操作码这三种「形状合法但未写入」的情况<b>照常回权威快照</b>：
     * 它们都<b>不触碰任何已存偏好</b>，而界面停在「同步中」比收到一份没改过的快照更糟——
     * 客户端也无从区分丢包与拒绝。新增覆盖条目前校验容量上限；删除条目（恢复继承）不计数。
     * <p>
     * 旧 8~11 管理员操作码已在 v18 撤下：管理员改为经服务器设置整页 Set 一次提交，
     * 旧操作码既不写任何字段也不报错，照常回当前权威快照。
     */
    private static void handleReuseConfigSet(ReuseConfigSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer) || payload.sessionId() == null
                    || !allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            int opcode = payload.opcode();
            UUID maidUuid = payload.maidUuid();
            if (opcode == ReuseConfigSetPayload.OP_GLOBAL_OFF || opcode == ReuseConfigSetPayload.OP_GLOBAL_ON) {
                // 全局操作不接受女仆维度（防歧义包）
                if (maidUuid != null) {
                    return;
                }
                if (Config.PLAYER_OPTION_ENABLED.get()) {
                    PlayerSettingsStore.setPrebuiltReuseEnabled(
                            serverPlayer.server, serverPlayer.getUUID(), opcode == ReuseConfigSetPayload.OP_GLOBAL_ON);
                }
            } else if (opcode == ReuseConfigSetPayload.OP_MAID_INHERIT
                    || opcode == ReuseConfigSetPayload.OP_MAID_OFF
                    || opcode == ReuseConfigSetPayload.OP_MAID_ON) {
                // 单只操作必须带女仆 UUID；缺 UUID 属形状不符，直接丢弃不回包
                if (maidUuid == null) {
                    return;
                }
                if (isOwnedMaid(serverPlayer, maidUuid)
                        && canWritePrebuiltOverride(serverPlayer, maidUuid, opcode)
                        && Config.PLAYER_OPTION_ENABLED.get()) {
                    Boolean override = switch (opcode) {
                        case ReuseConfigSetPayload.OP_MAID_ON -> Boolean.TRUE;
                        case ReuseConfigSetPayload.OP_MAID_OFF -> Boolean.FALSE;
                        default -> null;
                    };
                    PlayerSettingsStore.setPrebuiltReuseMaidOverride(
                            serverPlayer.server, serverPlayer.getUUID(), maidUuid, override);
                }
            } else if (opcode == ReuseConfigSetPayload.OP_FOLLOW_SERVER) {
                int value = payload.value();
                if (maidUuid != null || (value != 0 && value != 1)) {
                    return;
                }
                // 原总闸关闭时玩家设置一律不可写；未开放个人参数时跟随状态无意义
                if (!Config.PLAYER_OPTION_ENABLED.get()
                        || !PlayerSettingsStore.arePrebuiltReusePlayerParametersAllowed(serverPlayer.server)) {
                    return;
                }
                PlayerSettingsStore.setPrebuiltReuseFollowingServer(
                        serverPlayer.server, serverPlayer.getUUID(), value == 1);
            } else if (opcode == ReuseConfigSetPayload.OP_PLAYER_MIN_ELIGIBLE
                    || opcode == ReuseConfigSetPayload.OP_PLAYER_HIT_CHANCE) {
                int value = payload.value();
                if (maidUuid != null) {
                    return;
                }
                boolean validValue = opcode == ReuseConfigSetPayload.OP_PLAYER_MIN_ELIGIBLE
                        ? PrebuiltReuseParameters.isValidMinEligibleEntries(value)
                        : PrebuiltReuseParameters.isValidHitChancePercent(value);
                if (!validValue) {
                    return;
                }
                if (!Config.PLAYER_OPTION_ENABLED.get()
                        || !PlayerSettingsStore.arePrebuiltReusePlayerParametersAllowed(serverPlayer.server)
                        || PlayerSettingsStore.isPrebuiltReuseFollowingServer(
                                serverPlayer.server, serverPlayer.getUUID())) {
                    // 数值写入本身不得隐式取消跟随
                    return;
                }
                if (opcode == ReuseConfigSetPayload.OP_PLAYER_MIN_ELIGIBLE) {
                    PlayerSettingsStore.setPrebuiltReusePlayerMinEligible(
                            serverPlayer.server, serverPlayer.getUUID(), value);
                } else {
                    PlayerSettingsStore.setPrebuiltReusePlayerHitChance(
                            serverPlayer.server, serverPlayer.getUUID(), value);
                }
            }
            // 旧 8~11 管理员操作码已在 v18 撤下：仅服务器设置整页 Set 可写，旧操作码直接忽略且照常回快照
            // 非法操作码 / 被拒绝的请求同样回权威快照，防客户端同步悬挂
            context.reply(ReuseConfigResponsePayload.snapshot(
                    serverPlayer, payload.sessionId(), payload.seq(), payload.maidUuid()));
        });
    }

    /**
     * 单只覆盖写入前的容量校验：仅在<b>新增条目</b>（恢复继承不新增；已有条目改值也不新增）时
     * 检查上线，防恶意客户端伪造任意 UUID 无限撑大世界存档。
     */
    private static boolean canWritePrebuiltOverride(ServerPlayer serverPlayer, UUID maidUuid, int opcode) {
        if (opcode == ReuseConfigSetPayload.OP_MAID_INHERIT) {
            return true;
        }
        if (PlayerSettingsStore.getPrebuiltReuseMaidOverride(
                serverPlayer.server, serverPlayer.getUUID(), maidUuid) != null) {
            return true;
        }
        if (PlayerSettingsStore.countPrebuiltReuseMaidOverrides(
                serverPlayer.server, serverPlayer.getUUID()) >= MAX_MAID_OVERRIDES) {
            MaidSelfTalkMod.LOGGER.warn("Player {} prebuilt reuse maid list full ({}), ignored",
                    serverPlayer.getUUID(), MAX_MAID_OVERRIDES);
            return false;
        }
        return true;
    }

    /** 客户端：收到预制复用设置响应（会话/序号校验在客户端浮层内完成） */
    private static void handleReuseConfigResponse(ReuseConfigResponsePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onReuseConfigResponse(payload));
    }

    /** 服务端：响应服务器设置的完整快照查询 */
    private static void handleServerSettingsRequest(ServerSettingsRequestPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (player instanceof ServerPlayer serverPlayer && payload.isValid()
                    && allowConfigPacket(serverPlayer.getUUID())) {
                context.reply(ServerSettingsResponsePayload.snapshot(
                        serverPlayer, payload.getSessionId(), payload.getSeq(),
                        ServerSettingsService.RESULT_OK_QUERY));
            }
        });
    }

    /** 服务端：整页保存服务器设置（只接收变化字段的绝对目标值，结构非法整包丢弃） */
    private static void handleServerSettingsSet(ServerSettingsSetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Player player = context.player();
            if (!(player instanceof ServerPlayer serverPlayer) || !payload.isValid()
                    || !allowConfigPacket(serverPlayer.getUUID())) {
                return;
            }
            int result = ServerSettingsService.save(serverPlayer, payload.getTargets());
            context.reply(ServerSettingsResponsePayload.snapshot(
                    serverPlayer, payload.getSessionId(), payload.getSeq(), result));
        });
    }

    /** 客户端：收到服务器设置快照与保存结果 */
    private static void handleServerSettingsResponse(ServerSettingsResponsePayload payload,
                                                     IPayloadContext context) {
        context.enqueueWork(() -> SelfTalkPlayerSettingsClient.onServerSettingsResponse(payload));
    }
}
