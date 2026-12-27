package com.maidmod.selftalk.network;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.maidmod.selftalk.MaidSelfTalkMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 玩家自话/互聊设置网络包注册与共享处理工具（Forge 1.20.1 SimpleChannel）。
 * <p>
 * 由主类在无参构造器中直接调用 {@link #register()} 注册（与 TLM NetworkHandler 同构，
 * 注册先于任何包收发，无需等待事件时机）。
 */
public final class SelfTalkPackets {

    // v8：新增「历史上下文模式」的 C2S 消息（序号 19），并给环境上下文快照增加一个模式字段。
    // v9：环境上下文目录由 32 项扩展至 35 项（新增女仆自身饰品、女仆 Curios 饰品、主人 Curios 饰品），
    // 并新增两个 availability 值（Curios 未安装／女仆 Curios 被关闭）；包本身不变，但行数与取值域都变了；
    // v10：新增结构化人设草稿的保存请求/结果确认消息（序号 20、21），并新增等待气泡 serializer 类型 ID
    // （maid_self_talk:autonomous_waiting），两端必须同版才能正确解码实体数据中的该类型气泡；
    // v11：环境上下文目录由 35 项扩展至 37 项（新增神龛复活、女仆自身击杀），
    // 快照行数与取值域随之变化，包结构不变；
    // v12：人设保存消息扩展为「模式 + 四栏」整份配置并带女仆 UUID，回包同样带 UUID
    // 与服务端确认后的完整配置；
    // v13：新增 AI 拆分人设的请求/结果消息（序号 22、23）；
    // v14：新增预制复用设置三包（C2S Request/Set + S2C Response，服务端权威快照协议）；
    // v15：预制复用 Set 增加整数 value 字段与 5~10 号参数操作码，Response 增加管理员身份、
    // 服务器默认参数、个人参数权限、跟随状态与已存个人值字段（issue #108）；
    // 人设保存请求新增 confirmMode 标记（显式保存确认模式 / 仅内容保存由服务端保留当前实际模式），
    // 页面「保存」「保存并退出」接管为本 mod 显式保存入口，离页自动保存不再改变实际模式；
    // v16：预制复用 Set 新增 11 号操作码（「保存并复用预制语音」世界开关，仅管理员，value 0／1），
    // Response 新增 prebuiltAudioEnabled 布尔字段；
    // v17：自定义 Prompt 存储上限 500 → 2048、流上限 600 → 2200；结构化人设由「四栏合计 4096」
    // 改为「每栏各自 4096」，单栏流上限不变，保存校验改为逐栏；
    // v18：新增服务器设置整页读取与一次保存三包（C2S Request/Set + S2C Response，序号 27、28、29），
    // 预制复用 Set 撤下管理员操作码 8～11；
    // 不做向后兼容（既定决策），升版让不匹配版本在协商期被拒绝（服务端与旧版客户端互不兼容）
    private static final String PROTOCOL_VERSION = "18";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MaidSelfTalkMod.MODID, "main"),
            () -> PROTOCOL_VERSION, PROTOCOL_VERSION::equals, PROTOCOL_VERSION::equals);

    /** 每玩家每秒最多处理的设置包数（正常 UI 操作远低于此，仅防包风暴） */
    private static final int MAX_CONFIG_PACKETS_PER_SECOND = 20;
    /** 自定义 Prompt 服务端存储上限（字符）：界面输入框同步限长，流侧另有 2200 兜底 */
    private static final int MAX_CUSTOM_PROMPT_LENGTH = 2048;
    /** 玩家 UUID -> [上次处理的秒, 该秒内处理数]（仅服务端主线程访问；玩家登出时随 removeRateEntry 清理） */
    private static final Map<UUID, long[]> PACKET_RATE = new HashMap<>();

    private static int nextId = 0;

    private SelfTalkPackets() {
    }

    public static void register() {
        CHANNEL.registerMessage(nextId++, SelfTalkConfigRequestMessage.class,
                SelfTalkConfigRequestMessage::encode, SelfTalkConfigRequestMessage::decode,
                SelfTalkConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, SelfTalkConfigSetMessage.class,
                SelfTalkConfigSetMessage::encode, SelfTalkConfigSetMessage::decode,
                SelfTalkConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, SelfTalkConfigResponseMessage.class,
                SelfTalkConfigResponseMessage::encode, SelfTalkConfigResponseMessage::decode,
                SelfTalkConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextId++, InterChatConfigRequestMessage.class,
                InterChatConfigRequestMessage::encode, InterChatConfigRequestMessage::decode,
                InterChatConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, InterChatConfigSetMessage.class,
                InterChatConfigSetMessage::encode, InterChatConfigSetMessage::decode,
                InterChatConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, InterChatConfigResponseMessage.class,
                InterChatConfigResponseMessage::encode, InterChatConfigResponseMessage::decode,
                InterChatConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextId++, SleepQuietConfigRequestMessage.class,
                SleepQuietConfigRequestMessage::encode, SleepQuietConfigRequestMessage::decode,
                SleepQuietConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, SleepQuietConfigSetMessage.class,
                SleepQuietConfigSetMessage::encode, SleepQuietConfigSetMessage::decode,
                SleepQuietConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, SleepQuietConfigResponseMessage.class,
                SleepQuietConfigResponseMessage::encode, SleepQuietConfigResponseMessage::decode,
                SleepQuietConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextId++, CustomPromptConfigRequestMessage.class,
                CustomPromptConfigRequestMessage::encode, CustomPromptConfigRequestMessage::decode,
                CustomPromptConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, CustomPromptConfigSetMessage.class,
                CustomPromptConfigSetMessage::encode, CustomPromptConfigSetMessage::decode,
                CustomPromptConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, CustomPromptConfigResponseMessage.class,
                CustomPromptConfigResponseMessage::encode, CustomPromptConfigResponseMessage::decode,
                CustomPromptConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextId++, ToolConfigRequestMessage.class,
                ToolConfigRequestMessage::encode, ToolConfigRequestMessage::decode,
                ToolConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ToolConfigSetMessage.class,
                ToolConfigSetMessage::encode, ToolConfigSetMessage::decode,
                ToolConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ToolConfigResponseMessage.class,
                ToolConfigResponseMessage::encode, ToolConfigResponseMessage::decode,
                ToolConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // 原 0~14 之后追加：Request=15、Set=16、Response=17
        CHANNEL.registerMessage(nextId++, EnvironmentContextConfigRequestMessage.class,
                EnvironmentContextConfigRequestMessage::encode, EnvironmentContextConfigRequestMessage::decode,
                EnvironmentContextConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, EnvironmentContextConfigSetMessage.class,
                EnvironmentContextConfigSetMessage::encode, EnvironmentContextConfigSetMessage::decode,
                EnvironmentContextConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, EnvironmentContextConfigResponseMessage.class,
                EnvironmentContextConfigResponseMessage::encode, EnvironmentContextConfigResponseMessage::decode,
                EnvironmentContextConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // 原 0~17 之后追加为 18：环境信息自然语言化总开关（与 35 项设置共用同一浮层会话）
        CHANNEL.registerMessage(nextId++, EnvironmentContextNaturalLanguageSetMessage.class,
                EnvironmentContextNaturalLanguageSetMessage::encode, EnvironmentContextNaturalLanguageSetMessage::decode,
                EnvironmentContextNaturalLanguageSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // 原 0~18 之后追加为 19：历史上下文模式总开关（与 35 项设置共用同一浮层会话）
        CHANNEL.registerMessage(nextId++, HistoryContextModeSetMessage.class,
                HistoryContextModeSetMessage::encode, HistoryContextModeSetMessage::decode,
                HistoryContextModeSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        // 原 0~19 之后追加为 20、21：结构化人设草稿保存请求与结果确认
        // （追加在列表末尾，不重排既有序号，避免与旧版客户端的消息 id 错位）
        CHANNEL.registerMessage(nextId++, MaidPersonaSaveMessage.class,
                MaidPersonaSaveMessage::encode, MaidPersonaSaveMessage::decode,
                MaidPersonaSaveMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, MaidPersonaSaveResponseMessage.class,
                MaidPersonaSaveResponseMessage::encode, MaidPersonaSaveResponseMessage::decode,
                MaidPersonaSaveResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // 原 0~21 之后追加为 22、23：AI 拆分人设请求与结果
        CHANNEL.registerMessage(nextId++, MaidPersonaSplitRequestMessage.class,
                MaidPersonaSplitRequestMessage::encode, MaidPersonaSplitRequestMessage::decode,
                MaidPersonaSplitRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, MaidPersonaSplitResponseMessage.class,
                MaidPersonaSplitResponseMessage::encode, MaidPersonaSplitResponseMessage::decode,
                MaidPersonaSplitResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // 原 0~23 之后追加为 24、25、26：预制复用设置的请求/保存/权威快照
        CHANNEL.registerMessage(nextId++, ReuseConfigRequestMessage.class,
                ReuseConfigRequestMessage::encode, ReuseConfigRequestMessage::decode,
                ReuseConfigRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ReuseConfigSetMessage.class,
                ReuseConfigSetMessage::encode, ReuseConfigSetMessage::decode,
                ReuseConfigSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ReuseConfigResponseMessage.class,
                ReuseConfigResponseMessage::encode, ReuseConfigResponseMessage::decode,
                ReuseConfigResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // 原 0~26 之后追加为 27、28、29：服务器设置整页读取与一次保存
        CHANNEL.registerMessage(nextId++, ServerSettingsRequestMessage.class,
                ServerSettingsRequestMessage::encode, ServerSettingsRequestMessage::decode,
                ServerSettingsRequestMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ServerSettingsSetMessage.class,
                ServerSettingsSetMessage::encode, ServerSettingsSetMessage::decode,
                ServerSettingsSetMessage::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextId++, ServerSettingsResponseMessage.class,
                ServerSettingsResponseMessage::encode, ServerSettingsResponseMessage::decode,
                ServerSettingsResponseMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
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

    /**
     * Prompt 写入清洗：长度截断 2048、去除 NUL 与 CR（防超大包与控制字符污染存档）。
     * 段标签/零宽字符的剥除不在此处——那是请求注入时的职责（SegmentTags.stripTagsFromPlayerInput），
     * 界面与存档保留玩家原文。
     */
    static String sanitizePromptText(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.replace("\0", "").replace("\r", "");
        if (cleaned.length() > MAX_CUSTOM_PROMPT_LENGTH) {
            cleaned = cleaned.substring(0, MAX_CUSTOM_PROMPT_LENGTH);
        }
        return cleaned;
    }

    /**
     * 目标女仆是否存在且属于该玩家：客户端发送的是女仆实体 UUID，校验其主人是否为发送者本人。
     * 服务端只读主人自己的持久化设置，非本人的单只设置请求一律丢弃
     * （TLM 聊天界面本身无归属校验，任何玩家都可对任意女仆打开，故必须在此拦截）
     */
    static boolean isOwnedMaid(ServerPlayer player, UUID maidUuid) {
        if (!(player.serverLevel().getEntity(maidUuid) instanceof EntityMaid maid)) {
            return false;
        }
        return player.getUUID().equals(maid.getOwnerUUID());
    }
}
