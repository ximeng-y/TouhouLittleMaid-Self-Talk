package com.maidmod.selftalk;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;

/**
 * 服务器设置字段目录（协议 v18，固定 49 项，ID 即协议顺序）。
 * <p>
 * 双端共用：定义字段类型、控件、默认值、合法范围与编解码顺序，并负责服务端读写。
 * 不引用任何客户端类。界面分类与翻译由客户端按字段 key 关联，排序变化不能改变协议 ID。
 * <p>
 * 0～44 直接绑定同名 {@link Config} 字段；45～48 绑定 {@link PlayerSettingsStore} 世界设置。
 * 27、43、44 在配置与协议中是 0～1 的 double，编辑态按百分数展示；范围与默认值按界面单位书写。
 * 已停用的旧键 {@code prebuilt_reuse.hitChancePercent} 与 {@code prebuilt_reuse.minEligibleEntries}
 * 不进入本表，仅保留文件兼容。
 */
public enum ServerSetting {
    ENABLED(0, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    PLAYER_OPTION_ENABLED(1, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    TOOL_CALL_ENABLED(2, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, true, false),
    SELF_TALK_PAUSE_TOOL_ENABLED(3, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, true, true),
    STATE1_ENABLED(4, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    STATE1_MIN_INTERVAL(5, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    STATE1_MAX_INTERVAL(6, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    STATE1_PLAYER_RANGE(7, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    STATE1_KEEP_SELF_TALK_COUNT(8, Type.INT, Control.SLIDER, 1, 50, false, false, false),
    STATE2_ENABLED(9, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    STATE2_MIN_INTERVAL(10, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    STATE2_MAX_INTERVAL(11, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    STATE2_PLAYER_RANGE(12, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    STATE2_KEEP_SELF_TALK_COUNT(13, Type.INT, Control.SLIDER, 1, 50, false, false, false),
    WELCOME_ENABLED(14, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    WELCOME_WINDOW_TICKS(15, Type.INT, Control.SLIDER, 20, 72000, false, false, false),
    MAX_TRIGGER_PER_SECOND(16, Type.INT, Control.NUMBER, 1, 20, false, false, false),
    SELF_TALK_MIN_INTERVAL(17, Type.INT, Control.NUMBER, 1, 3600, false, false, false),
    SELF_TALK_MAX_INTERVAL(18, Type.INT, Control.NUMBER, 1, 3600, false, false, false),
    DEFER_QUEUE_MAX(19, Type.INT, Control.NUMBER, 1, 10, false, false, false),
    SELF_TALK_LANGUAGE(20, Type.STRING, Control.TEXT, 0, 0, false, false, false),
    INTER_CHAT_ENABLED(21, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    INTER_CHAT_MIN_INTERVAL(22, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    INTER_CHAT_MAX_INTERVAL(23, Type.INT, Control.NUMBER, 10, 86400, false, false, false),
    INTER_CHAT_PLAYER_RANGE(24, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    INTER_CHAT_MAID_RANGE(25, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    INTER_CHAT_KEEP_ROUNDS(26, Type.INT, Control.SLIDER, 1, 50, false, false, false),
    INTER_CHAT_CHAIN_PROBABILITY(27, Type.DOUBLE, Control.NUMBER, 0, 100, true, false, false),
    INTER_CHAT_MAX_CHAIN_ROUNDS(28, Type.INT, Control.SLIDER, 1, 50, false, false, false),
    INTER_CHAT_PAIR_LOCK_SECONDS(29, Type.INT, Control.NUMBER, 10, 600, false, false, false),
    EVENT_CONTEXT_ENABLED(30, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    EVENT_CONTEXT_RANGE(31, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    EVENT_CONTEXT_MAX_BUFFERED(32, Type.INT, Control.SLIDER, 1, 20, false, false, false),
    EVENT_CONTEXT_HURT_ENABLED(33, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    EVENT_CONTEXT_SELF_ENABLED(34, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    EVENT_CONTEXT_HURT_MAX_AGE_SECONDS(35, Type.INT, Control.NUMBER, 1, 600, false, false, false),
    CHAT_HISTORY_MAX_STORED(36, Type.INT, Control.NUMBER, 1, 100000, false, true, false),
    PREBUILT_MIN_MATCHING_CONTEXTS(37, Type.INT, Control.NUMBER, 1, 64, false, false, false),
    PREBUILT_MAX_ENTRIES_PER_SOURCE(38, Type.INT, Control.NUMBER, 1, 100000, false, true, false),
    MAID_IDENTITY_ENABLED(39, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, true, true),
    MAID_IDENTITY_TOOL_ENABLED(40, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, true, true),
    OVERHEARD_ENABLED(41, Type.BOOLEAN, Control.TOGGLE, 0, 0, false, false, false),
    OVERHEARD_HEARING_RADIUS(42, Type.DOUBLE, Control.NUMBER, 1, 512, false, false, false),
    OVERHEARD_ACQUIRE_PROBABILITY(43, Type.DOUBLE, Control.NUMBER, 0, 100, true, false, false),
    OVERHEARD_INJECT_PROBABILITY(44, Type.DOUBLE, Control.NUMBER, 0, 100, true, false, false),
    SERVER_MIN(45, Type.INT, Control.NUMBER, 1, PrebuiltReuseParameters.MIN_ELIGIBLE_MAX, false, false, false),
    SERVER_CHANCE(46, Type.INT, Control.NUMBER, 0, PrebuiltReuseParameters.HIT_CHANCE_MAX, false, false, false),
    ALLOW_PERSONAL(47, Type.BOOLEAN, Control.CHECKBOX, 0, 0, false, false, false),
    AUDIO(48, Type.BOOLEAN, Control.CHECKBOX, 0, 0, false, false, false);

    /** 字段存储类型 */
    public enum Type {
        BOOLEAN, INT, DOUBLE, STRING
    }

    /** 界面控件形态 */
    public enum Control {
        TOGGLE, NUMBER, SLIDER, CHECKBOX, TEXT
    }

    /** 语言代码输入/传输上限；合法语言标签最长 8 字符，运行时另有格式回退 */
    public static final int MAX_TEXT_LENGTH = 64;
    /** 字段总数（协议 ID 0～48） */
    public static final int COUNT = 49;
    /** 间隔上下限校验对：{最短 ID, 最长 ID}，倒置错误标在最长间隔字段 */
    public static final int[][] INTERVAL_PAIRS = {
            {5, 6}, {10, 11}, {22, 23}, {17, 18}
    };

    private static final ServerSetting[] BY_ID = new ServerSetting[COUNT];

    static {
        for (ServerSetting setting : values()) {
            BY_ID[setting.id] = setting;
        }
    }

    private final int id;
    private final Type type;
    private final Control control;
    private final double min;
    private final double max;
    private final boolean percent;
    private final boolean warning;
    private final boolean restart;

    ServerSetting(int id, Type type, Control control, double min, double max,
                  boolean percent, boolean warning, boolean restart) {
        this.id = id;
        this.type = type;
        this.control = control;
        this.min = min;
        this.max = max;
        this.percent = percent;
        this.warning = warning;
        this.restart = restart;
    }

    public int id() {
        return id;
    }

    /** 字段标识（与 {@link Config} 字段或界面 key 同名），用于翻译与界面分类 */
    public String key() {
        return name();
    }

    public Type type() {
        return type;
    }

    public Control control() {
        return control;
    }

    /** 界面单位的最小值（百分数字段为 0～100） */
    public double min() {
        return min;
    }

    /** 界面单位的最大值（百分数字段为 0～100） */
    public double max() {
        return max;
    }

    public boolean percent() {
        return percent;
    }

    /** 是否有金黄色警告段（对应翻译 .warning 键） */
    public boolean hasWarning() {
        return warning;
    }

    /** 启动时读取、修改后需重启服务器才生效 */
    public boolean restartRequired() {
        return restart;
    }

    public boolean isNumber() {
        return type == Type.INT || type == Type.DOUBLE;
    }

    public static ServerSetting byId(int id) {
        return id >= 0 && id < COUNT ? BY_ID[id] : null;
    }

    public static ServerSetting byKey(String key) {
        for (ServerSetting setting : values()) {
            if (setting.key().equals(key)) {
                return setting;
            }
        }
        return null;
    }

    /** 存储侧最小值（百分数字段为界面值除以 100） */
    public double storedMin() {
        return percent ? min / 100.0D : min;
    }

    /** 存储侧最大值（百分数字段为界面值除以 100） */
    public double storedMax() {
        return percent ? max / 100.0D : max;
    }

    /**
     * 默认值（存储侧口径）。COMMON 取配置定义默认值；世界值取固定默认。
     */
    public Object defaultValue() {
        return switch (this) {
            case ENABLED -> Config.ENABLED.getDefault();
            case PLAYER_OPTION_ENABLED -> Config.PLAYER_OPTION_ENABLED.getDefault();
            case TOOL_CALL_ENABLED -> Config.TOOL_CALL_ENABLED.getDefault();
            case SELF_TALK_PAUSE_TOOL_ENABLED -> Config.SELF_TALK_PAUSE_TOOL_ENABLED.getDefault();
            case STATE1_ENABLED -> Config.STATE1_ENABLED.getDefault();
            case STATE1_MIN_INTERVAL -> Config.STATE1_MIN_INTERVAL.getDefault();
            case STATE1_MAX_INTERVAL -> Config.STATE1_MAX_INTERVAL.getDefault();
            case STATE1_PLAYER_RANGE -> Config.STATE1_PLAYER_RANGE.getDefault();
            case STATE1_KEEP_SELF_TALK_COUNT -> Config.STATE1_KEEP_SELF_TALK_COUNT.getDefault();
            case STATE2_ENABLED -> Config.STATE2_ENABLED.getDefault();
            case STATE2_MIN_INTERVAL -> Config.STATE2_MIN_INTERVAL.getDefault();
            case STATE2_MAX_INTERVAL -> Config.STATE2_MAX_INTERVAL.getDefault();
            case STATE2_PLAYER_RANGE -> Config.STATE2_PLAYER_RANGE.getDefault();
            case STATE2_KEEP_SELF_TALK_COUNT -> Config.STATE2_KEEP_SELF_TALK_COUNT.getDefault();
            case WELCOME_ENABLED -> Config.WELCOME_ENABLED.getDefault();
            case WELCOME_WINDOW_TICKS -> Config.WELCOME_WINDOW_TICKS.getDefault();
            case MAX_TRIGGER_PER_SECOND -> Config.MAX_TRIGGER_PER_SECOND.getDefault();
            case SELF_TALK_MIN_INTERVAL -> Config.SELF_TALK_MIN_INTERVAL.getDefault();
            case SELF_TALK_MAX_INTERVAL -> Config.SELF_TALK_MAX_INTERVAL.getDefault();
            case DEFER_QUEUE_MAX -> Config.DEFER_QUEUE_MAX.getDefault();
            case SELF_TALK_LANGUAGE -> Config.SELF_TALK_LANGUAGE.getDefault();
            case INTER_CHAT_ENABLED -> Config.INTER_CHAT_ENABLED.getDefault();
            case INTER_CHAT_MIN_INTERVAL -> Config.INTER_CHAT_MIN_INTERVAL.getDefault();
            case INTER_CHAT_MAX_INTERVAL -> Config.INTER_CHAT_MAX_INTERVAL.getDefault();
            case INTER_CHAT_PLAYER_RANGE -> Config.INTER_CHAT_PLAYER_RANGE.getDefault();
            case INTER_CHAT_MAID_RANGE -> Config.INTER_CHAT_MAID_RANGE.getDefault();
            case INTER_CHAT_KEEP_ROUNDS -> Config.INTER_CHAT_KEEP_ROUNDS.getDefault();
            case INTER_CHAT_CHAIN_PROBABILITY -> Config.INTER_CHAT_CHAIN_PROBABILITY.getDefault();
            case INTER_CHAT_MAX_CHAIN_ROUNDS -> Config.INTER_CHAT_MAX_CHAIN_ROUNDS.getDefault();
            case INTER_CHAT_PAIR_LOCK_SECONDS -> Config.INTER_CHAT_PAIR_LOCK_SECONDS.getDefault();
            case EVENT_CONTEXT_ENABLED -> Config.EVENT_CONTEXT_ENABLED.getDefault();
            case EVENT_CONTEXT_RANGE -> Config.EVENT_CONTEXT_RANGE.getDefault();
            case EVENT_CONTEXT_MAX_BUFFERED -> Config.EVENT_CONTEXT_MAX_BUFFERED.getDefault();
            case EVENT_CONTEXT_HURT_ENABLED -> Config.EVENT_CONTEXT_HURT_ENABLED.getDefault();
            case EVENT_CONTEXT_SELF_ENABLED -> Config.EVENT_CONTEXT_SELF_ENABLED.getDefault();
            case EVENT_CONTEXT_HURT_MAX_AGE_SECONDS -> Config.EVENT_CONTEXT_HURT_MAX_AGE_SECONDS.getDefault();
            case CHAT_HISTORY_MAX_STORED -> Config.CHAT_HISTORY_MAX_STORED.getDefault();
            case PREBUILT_MIN_MATCHING_CONTEXTS -> Config.PREBUILT_MIN_MATCHING_CONTEXTS.getDefault();
            case PREBUILT_MAX_ENTRIES_PER_SOURCE -> Config.PREBUILT_MAX_ENTRIES_PER_SOURCE.getDefault();
            case MAID_IDENTITY_ENABLED -> Config.MAID_IDENTITY_ENABLED.getDefault();
            case MAID_IDENTITY_TOOL_ENABLED -> Config.MAID_IDENTITY_TOOL_ENABLED.getDefault();
            case OVERHEARD_ENABLED -> Config.OVERHEARD_ENABLED.getDefault();
            case OVERHEARD_HEARING_RADIUS -> Config.OVERHEARD_HEARING_RADIUS.getDefault();
            case OVERHEARD_ACQUIRE_PROBABILITY -> Config.OVERHEARD_ACQUIRE_PROBABILITY.getDefault();
            case OVERHEARD_INJECT_PROBABILITY -> Config.OVERHEARD_INJECT_PROBABILITY.getDefault();
            case SERVER_MIN -> PrebuiltReuseParameters.DEFAULT_MIN_ELIGIBLE_ENTRIES;
            case SERVER_CHANCE -> PrebuiltReuseParameters.DEFAULT_HIT_CHANCE_PERCENT;
            case ALLOW_PERSONAL, AUDIO -> Boolean.FALSE;
        };
    }

    /**
     * 读取权威当前值（服务端主线程调用，返回存储侧口径）。
     * 语言字段若旧文件含超长非法串（超过输入与传输上限），下发时改用其有效回退值；
     * 保存其他项时该键保持原样不动。
     */
    public Object read(MinecraftServer server) {
        return switch (this) {
            case ENABLED -> Config.ENABLED.get();
            case PLAYER_OPTION_ENABLED -> Config.PLAYER_OPTION_ENABLED.get();
            case TOOL_CALL_ENABLED -> Config.TOOL_CALL_ENABLED.get();
            case SELF_TALK_PAUSE_TOOL_ENABLED -> Config.SELF_TALK_PAUSE_TOOL_ENABLED.get();
            case STATE1_ENABLED -> Config.STATE1_ENABLED.get();
            case STATE1_MIN_INTERVAL -> Config.STATE1_MIN_INTERVAL.get();
            case STATE1_MAX_INTERVAL -> Config.STATE1_MAX_INTERVAL.get();
            case STATE1_PLAYER_RANGE -> Config.STATE1_PLAYER_RANGE.get();
            case STATE1_KEEP_SELF_TALK_COUNT -> Config.STATE1_KEEP_SELF_TALK_COUNT.get();
            case STATE2_ENABLED -> Config.STATE2_ENABLED.get();
            case STATE2_MIN_INTERVAL -> Config.STATE2_MIN_INTERVAL.get();
            case STATE2_MAX_INTERVAL -> Config.STATE2_MAX_INTERVAL.get();
            case STATE2_PLAYER_RANGE -> Config.STATE2_PLAYER_RANGE.get();
            case STATE2_KEEP_SELF_TALK_COUNT -> Config.STATE2_KEEP_SELF_TALK_COUNT.get();
            case WELCOME_ENABLED -> Config.WELCOME_ENABLED.get();
            case WELCOME_WINDOW_TICKS -> Config.WELCOME_WINDOW_TICKS.get();
            case MAX_TRIGGER_PER_SECOND -> Config.MAX_TRIGGER_PER_SECOND.get();
            case SELF_TALK_MIN_INTERVAL -> Config.SELF_TALK_MIN_INTERVAL.get();
            case SELF_TALK_MAX_INTERVAL -> Config.SELF_TALK_MAX_INTERVAL.get();
            case DEFER_QUEUE_MAX -> Config.DEFER_QUEUE_MAX.get();
            case SELF_TALK_LANGUAGE -> readLanguage();
            case INTER_CHAT_ENABLED -> Config.INTER_CHAT_ENABLED.get();
            case INTER_CHAT_MIN_INTERVAL -> Config.INTER_CHAT_MIN_INTERVAL.get();
            case INTER_CHAT_MAX_INTERVAL -> Config.INTER_CHAT_MAX_INTERVAL.get();
            case INTER_CHAT_PLAYER_RANGE -> Config.INTER_CHAT_PLAYER_RANGE.get();
            case INTER_CHAT_MAID_RANGE -> Config.INTER_CHAT_MAID_RANGE.get();
            case INTER_CHAT_KEEP_ROUNDS -> Config.INTER_CHAT_KEEP_ROUNDS.get();
            case INTER_CHAT_CHAIN_PROBABILITY -> Config.INTER_CHAT_CHAIN_PROBABILITY.get();
            case INTER_CHAT_MAX_CHAIN_ROUNDS -> Config.INTER_CHAT_MAX_CHAIN_ROUNDS.get();
            case INTER_CHAT_PAIR_LOCK_SECONDS -> Config.INTER_CHAT_PAIR_LOCK_SECONDS.get();
            case EVENT_CONTEXT_ENABLED -> Config.EVENT_CONTEXT_ENABLED.get();
            case EVENT_CONTEXT_RANGE -> Config.EVENT_CONTEXT_RANGE.get();
            case EVENT_CONTEXT_MAX_BUFFERED -> Config.EVENT_CONTEXT_MAX_BUFFERED.get();
            case EVENT_CONTEXT_HURT_ENABLED -> Config.EVENT_CONTEXT_HURT_ENABLED.get();
            case EVENT_CONTEXT_SELF_ENABLED -> Config.EVENT_CONTEXT_SELF_ENABLED.get();
            case EVENT_CONTEXT_HURT_MAX_AGE_SECONDS -> Config.EVENT_CONTEXT_HURT_MAX_AGE_SECONDS.get();
            case CHAT_HISTORY_MAX_STORED -> Config.CHAT_HISTORY_MAX_STORED.get();
            case PREBUILT_MIN_MATCHING_CONTEXTS -> Config.PREBUILT_MIN_MATCHING_CONTEXTS.get();
            case PREBUILT_MAX_ENTRIES_PER_SOURCE -> Config.PREBUILT_MAX_ENTRIES_PER_SOURCE.get();
            case MAID_IDENTITY_ENABLED -> Config.MAID_IDENTITY_ENABLED.get();
            case MAID_IDENTITY_TOOL_ENABLED -> Config.MAID_IDENTITY_TOOL_ENABLED.get();
            case OVERHEARD_ENABLED -> Config.OVERHEARD_ENABLED.get();
            case OVERHEARD_HEARING_RADIUS -> Config.OVERHEARD_HEARING_RADIUS.get();
            case OVERHEARD_ACQUIRE_PROBABILITY -> Config.OVERHEARD_ACQUIRE_PROBABILITY.get();
            case OVERHEARD_INJECT_PROBABILITY -> Config.OVERHEARD_INJECT_PROBABILITY.get();
            case SERVER_MIN -> PlayerSettingsStore.getPrebuiltReuseServerMinEligible(server);
            case SERVER_CHANCE -> PlayerSettingsStore.getPrebuiltReuseServerHitChance(server);
            case ALLOW_PERSONAL -> PlayerSettingsStore.arePrebuiltReusePlayerParametersAllowed(server);
            case AUDIO -> PlayerSettingsStore.isPrebuiltAudioEnabled(server);
        };
    }

    private static String readLanguage() {
        String raw = Config.SELF_TALK_LANGUAGE.get();
        if (raw == null) {
            return "zh_cn";
        }
        return raw.length() <= MAX_TEXT_LENGTH ? raw : SelfTalkContexts.sanitizeLanguage(raw);
    }

    /**
     * 写入权威值（服务端主线程调用，存储侧口径）。调用方负责提前完成全量校验与权限校验。
     */
    public void write(MinecraftServer server, Object value) {
        switch (this) {
            case ENABLED -> setBool(Config.ENABLED, value);
            case PLAYER_OPTION_ENABLED -> setBool(Config.PLAYER_OPTION_ENABLED, value);
            case TOOL_CALL_ENABLED -> setBool(Config.TOOL_CALL_ENABLED, value);
            case SELF_TALK_PAUSE_TOOL_ENABLED -> setBool(Config.SELF_TALK_PAUSE_TOOL_ENABLED, value);
            case STATE1_ENABLED -> setBool(Config.STATE1_ENABLED, value);
            case STATE1_MIN_INTERVAL -> setInt(Config.STATE1_MIN_INTERVAL, value);
            case STATE1_MAX_INTERVAL -> setInt(Config.STATE1_MAX_INTERVAL, value);
            case STATE1_PLAYER_RANGE -> setDouble(Config.STATE1_PLAYER_RANGE, value);
            case STATE1_KEEP_SELF_TALK_COUNT -> setInt(Config.STATE1_KEEP_SELF_TALK_COUNT, value);
            case STATE2_ENABLED -> setBool(Config.STATE2_ENABLED, value);
            case STATE2_MIN_INTERVAL -> setInt(Config.STATE2_MIN_INTERVAL, value);
            case STATE2_MAX_INTERVAL -> setInt(Config.STATE2_MAX_INTERVAL, value);
            case STATE2_PLAYER_RANGE -> setDouble(Config.STATE2_PLAYER_RANGE, value);
            case STATE2_KEEP_SELF_TALK_COUNT -> setInt(Config.STATE2_KEEP_SELF_TALK_COUNT, value);
            case WELCOME_ENABLED -> setBool(Config.WELCOME_ENABLED, value);
            case WELCOME_WINDOW_TICKS -> setInt(Config.WELCOME_WINDOW_TICKS, value);
            case MAX_TRIGGER_PER_SECOND -> setInt(Config.MAX_TRIGGER_PER_SECOND, value);
            case SELF_TALK_MIN_INTERVAL -> setInt(Config.SELF_TALK_MIN_INTERVAL, value);
            case SELF_TALK_MAX_INTERVAL -> setInt(Config.SELF_TALK_MAX_INTERVAL, value);
            case DEFER_QUEUE_MAX -> setInt(Config.DEFER_QUEUE_MAX, value);
            case SELF_TALK_LANGUAGE -> setString(Config.SELF_TALK_LANGUAGE, value);
            case INTER_CHAT_ENABLED -> setBool(Config.INTER_CHAT_ENABLED, value);
            case INTER_CHAT_MIN_INTERVAL -> setInt(Config.INTER_CHAT_MIN_INTERVAL, value);
            case INTER_CHAT_MAX_INTERVAL -> setInt(Config.INTER_CHAT_MAX_INTERVAL, value);
            case INTER_CHAT_PLAYER_RANGE -> setDouble(Config.INTER_CHAT_PLAYER_RANGE, value);
            case INTER_CHAT_MAID_RANGE -> setDouble(Config.INTER_CHAT_MAID_RANGE, value);
            case INTER_CHAT_KEEP_ROUNDS -> setInt(Config.INTER_CHAT_KEEP_ROUNDS, value);
            case INTER_CHAT_CHAIN_PROBABILITY -> setDouble(Config.INTER_CHAT_CHAIN_PROBABILITY, value);
            case INTER_CHAT_MAX_CHAIN_ROUNDS -> setInt(Config.INTER_CHAT_MAX_CHAIN_ROUNDS, value);
            case INTER_CHAT_PAIR_LOCK_SECONDS -> setInt(Config.INTER_CHAT_PAIR_LOCK_SECONDS, value);
            case EVENT_CONTEXT_ENABLED -> setBool(Config.EVENT_CONTEXT_ENABLED, value);
            case EVENT_CONTEXT_RANGE -> setDouble(Config.EVENT_CONTEXT_RANGE, value);
            case EVENT_CONTEXT_MAX_BUFFERED -> setInt(Config.EVENT_CONTEXT_MAX_BUFFERED, value);
            case EVENT_CONTEXT_HURT_ENABLED -> setBool(Config.EVENT_CONTEXT_HURT_ENABLED, value);
            case EVENT_CONTEXT_SELF_ENABLED -> setBool(Config.EVENT_CONTEXT_SELF_ENABLED, value);
            case EVENT_CONTEXT_HURT_MAX_AGE_SECONDS -> setInt(Config.EVENT_CONTEXT_HURT_MAX_AGE_SECONDS, value);
            case CHAT_HISTORY_MAX_STORED -> setInt(Config.CHAT_HISTORY_MAX_STORED, value);
            case PREBUILT_MIN_MATCHING_CONTEXTS -> setInt(Config.PREBUILT_MIN_MATCHING_CONTEXTS, value);
            case PREBUILT_MAX_ENTRIES_PER_SOURCE -> setInt(Config.PREBUILT_MAX_ENTRIES_PER_SOURCE, value);
            case MAID_IDENTITY_ENABLED -> setBool(Config.MAID_IDENTITY_ENABLED, value);
            case MAID_IDENTITY_TOOL_ENABLED -> setBool(Config.MAID_IDENTITY_TOOL_ENABLED, value);
            case OVERHEARD_ENABLED -> setBool(Config.OVERHEARD_ENABLED, value);
            case OVERHEARD_HEARING_RADIUS -> setDouble(Config.OVERHEARD_HEARING_RADIUS, value);
            case OVERHEARD_ACQUIRE_PROBABILITY -> setDouble(Config.OVERHEARD_ACQUIRE_PROBABILITY, value);
            case OVERHEARD_INJECT_PROBABILITY -> setDouble(Config.OVERHEARD_INJECT_PROBABILITY, value);
            case SERVER_MIN -> PlayerSettingsStore.setPrebuiltReuseServerMinEligible(server, (Integer) value);
            case SERVER_CHANCE -> PlayerSettingsStore.setPrebuiltReuseServerHitChance(server, (Integer) value);
            case ALLOW_PERSONAL -> PlayerSettingsStore.setPrebuiltReusePlayerParametersAllowed(server, (Boolean) value);
            case AUDIO -> PlayerSettingsStore.setPrebuiltAudioEnabled(server, (Boolean) value);
        }
    }


    private static void setBool(net.neoforged.neoforge.common.ModConfigSpec.BooleanValue spec, Object value) {
        spec.set((Boolean) value);
    }

    private static void setInt(net.neoforged.neoforge.common.ModConfigSpec.IntValue spec, Object value) {
        spec.set((Integer) value);
    }

    private static void setDouble(net.neoforged.neoforge.common.ModConfigSpec.DoubleValue spec, Object value) {
        spec.set((Double) value);
    }

    private static void setString(net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<String> spec, Object value) {
        spec.set((String) value);
    }
    /** 该字段是否由 COMMON 配置承载（false 为当前世界设置） */
    public boolean isCommon() {
        return id <= 44;
    }

    /** 单个值的类型、有限性与范围校验（存储侧口径） */
    public boolean isValidValue(Object value) {
        return switch (type) {
            case BOOLEAN -> value instanceof Boolean;
            case INT -> value instanceof Integer i
                    && i >= (int) Math.ceil(storedMin()) && i <= (int) Math.floor(storedMax());
            case DOUBLE -> value instanceof Double d
                    && Double.isFinite(d) && d >= storedMin() && d <= storedMax();
            case STRING -> value instanceof String s && s.length() <= MAX_TEXT_LENGTH;
        };
    }

    /** 按固定 ID 类型写入一个值（Set 条目与快照共用） */
    public void encodeValue(FriendlyByteBuf buf, Object value) {
        switch (type) {
            case BOOLEAN -> buf.writeBoolean((Boolean) value);
            case INT -> buf.writeVarInt((Integer) value);
            case DOUBLE -> buf.writeDouble((Double) value);
            case STRING -> buf.writeUtf((String) value, MAX_TEXT_LENGTH);
        }
    }

    /** 按固定 ID 类型读取一个值（异常由调用方捕获并按结构非法处理） */
    public Object decodeValue(FriendlyByteBuf buf) {
        return switch (type) {
            case BOOLEAN -> {
                int raw = buf.readUnsignedByte();
                if (raw != 0 && raw != 1) {
                    throw new IllegalArgumentException("illegal boolean " + raw);
                }
                yield raw == 1;
            }
            case INT -> buf.readVarInt();
            case DOUBLE -> buf.readDouble();
            case STRING -> buf.readUtf(MAX_TEXT_LENGTH);
        };
    }
}
