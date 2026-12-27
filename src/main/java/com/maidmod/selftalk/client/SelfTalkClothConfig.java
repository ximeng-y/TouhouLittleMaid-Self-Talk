package com.maidmod.selftalk.client;

import com.github.tartaricacid.touhoulittlemaid.api.event.client.AddClothConfigEvent;
import com.maidmod.selftalk.Config;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import me.shedaniel.clothconfig2.impl.builders.SubCategoryBuilder;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 管理员全局配置界面（Cloth Config）。
 * <p>
 * 通过 TLM 的公开扩展点 {@link AddClothConfigEvent} 挂到「AI 全局设置」分类下，
 * 结构为「女仆自言自语」父分类，子页按功能划分（态 1／态 2／欢迎语／自话提示词／
 * 互聊／环境感知／女仆身份／主动发言暂停），实际清单以 {@code onAddClothConfig} 内挂载为准。
 * <b>注意：</b>本类引用了 cloth 客户端类，只能在安装了 cloth-config 时加载，
 * 因此不使用 @EventBusSubscriber 自动注册，改由主类在运行时判断后反射注册。
 */
@OnlyIn(Dist.CLIENT)
public final class SelfTalkClothConfig {

    private SelfTalkClothConfig() {
    }

    @SubscribeEvent
    public static void onAddClothConfig(AddClothConfigEvent event) {
        ConfigBuilder root = event.getRoot();
        ConfigEntryBuilder entryBuilder = event.getEntryBuilder();
        // 挂到 TLM 的 AI 全局设置分类下
        ConfigCategory globalAi = root.getOrCreateCategory(
                Component.translatable("config.touhou_little_maid.global_ai"));

        // 父分类：女仆自言自语
        SubCategoryBuilder main = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.title"))
                .setExpanded(true)
                .setTooltip(Component.translatable("config.maid_self_talk.title.tooltip"));
        main.add(entryBuilder.startBooleanToggle(Component.translatable("config.maid_self_talk.enabled"),
                        Config.ENABLED.get())
                .setDefaultValue(Config.ENABLED.getDefault())
                .setTooltip(Component.translatable("config.maid_self_talk.enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.ENABLED, v))
                .build());
        main.add(entryBuilder.startBooleanToggle(Component.translatable("config.maid_self_talk.player_option_enabled"),
                        Config.PLAYER_OPTION_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.player_option_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.PLAYER_OPTION_ENABLED, v))
                .build());
        main.add(entryBuilder.startBooleanToggle(Component.translatable("config.maid_self_talk.tool_call_enabled"),
                        Config.TOOL_CALL_ENABLED.get())
                .setDefaultValue(false)
                .setTooltip(Component.translatable("config.maid_self_talk.tool_call_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.TOOL_CALL_ENABLED, v))
                .build());

        // 子页：态 1 / 态 2（默认值与 Config 定义保持一致，重置默认时不会写入错误值）
        main.add(stateCategory(entryBuilder, "config.maid_self_talk.state_owner_online",
                Config.STATE1_ENABLED, Config.STATE1_MIN_INTERVAL, Config.STATE1_MAX_INTERVAL,
                Config.STATE1_PLAYER_RANGE, Config.STATE1_KEEP_SELF_TALK_COUNT,
                true, 60, 300, 16.0, 5).build());
        main.add(stateCategory(entryBuilder, "config.maid_self_talk.state_owner_offline",
                Config.STATE2_ENABLED, Config.STATE2_MIN_INTERVAL, Config.STATE2_MAX_INTERVAL,
                Config.STATE2_PLAYER_RANGE, Config.STATE2_KEEP_SELF_TALK_COUNT,
                true, 120, 600, 32.0, 3).build());

        // 子页：欢迎语
        SubCategoryBuilder welcome = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.welcome"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.welcome.tooltip"));
        welcome.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.welcome.enabled"),
                        Config.WELCOME_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.welcome.enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.WELCOME_ENABLED, v))
                .build());
        welcome.add(entryBuilder.startIntSlider(
                        Component.translatable("config.maid_self_talk.welcome.window_ticks"),
                        Config.WELCOME_WINDOW_TICKS.get(), 20, 72000)
                .setDefaultValue(600)
                .setTooltip(Component.translatable("config.maid_self_talk.welcome.window_ticks.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.WELCOME_WINDOW_TICKS, v))
                .build());
        main.add(welcome.build());

        // 子页：自话提示词
        // 注意：自话提示词、主人在身边提示词、欢迎提示词已硬编码于 SelfTalkPrompts（1.0.1 起），
        // 不可配置；本子页仅开放输出语言一项
        SubCategoryBuilder prompt = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.prompt"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.prompt.tooltip"));
        prompt.add(entryBuilder.startStrField(
                        Component.translatable("config.maid_self_talk.prompt.language"),
                        Config.SELF_TALK_LANGUAGE.get())
                .setTooltip(Component.translatable("config.maid_self_talk.prompt.language.tooltip"))
                .setSaveConsumer(v -> saveStr(Config.SELF_TALK_LANGUAGE, v))
                .build());
        main.add(prompt.build());

        // 子页：互聊（默认值与 Config 定义保持一致）
        SubCategoryBuilder interChat = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.inter_chat"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.tooltip"));
        interChat.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.inter_chat.enabled"),
                        Config.INTER_CHAT_ENABLED.get())
                .setDefaultValue(false)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.INTER_CHAT_ENABLED, v))
                .build());
        interChat.add(entryBuilder.startIntField(
                        Component.translatable("config.maid_self_talk.inter_chat.min_interval"),
                        Config.INTER_CHAT_MIN_INTERVAL.get())
                .setMin(10).setMax(86400)
                .setDefaultValue(300)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.min_interval.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.INTER_CHAT_MIN_INTERVAL, v))
                .build());
        interChat.add(entryBuilder.startIntField(
                        Component.translatable("config.maid_self_talk.inter_chat.max_interval"),
                        Config.INTER_CHAT_MAX_INTERVAL.get())
                .setMin(10).setMax(86400)
                .setDefaultValue(600)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.max_interval.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.INTER_CHAT_MAX_INTERVAL, v))
                .build());
        interChat.add(entryBuilder.startDoubleField(
                        Component.translatable("config.maid_self_talk.inter_chat.player_range"),
                        Config.INTER_CHAT_PLAYER_RANGE.get())
                .setMin(1.0).setMax(512.0)
                .setDefaultValue(16.0)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.player_range.tooltip"))
                .setSaveConsumer(v -> saveDouble(Config.INTER_CHAT_PLAYER_RANGE, v))
                .build());
        interChat.add(entryBuilder.startDoubleField(
                        Component.translatable("config.maid_self_talk.inter_chat.maid_range"),
                        Config.INTER_CHAT_MAID_RANGE.get())
                .setMin(1.0).setMax(512.0)
                .setDefaultValue(8.0)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.maid_range.tooltip"))
                .setSaveConsumer(v -> saveDouble(Config.INTER_CHAT_MAID_RANGE, v))
                .build());
        interChat.add(entryBuilder.startIntSlider(
                        Component.translatable("config.maid_self_talk.inter_chat.keep_rounds"),
                        Config.INTER_CHAT_KEEP_ROUNDS.get(), 1, 50)
                .setDefaultValue(5)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.keep_rounds.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.INTER_CHAT_KEEP_ROUNDS, v))
                .build());
        interChat.add(entryBuilder.startDoubleField(
                        Component.translatable("config.maid_self_talk.inter_chat.chain_probability"),
                        Config.INTER_CHAT_CHAIN_PROBABILITY.get())
                .setMin(0.0).setMax(1.0)
                .setDefaultValue(0.3)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.chain_probability.tooltip"))
                .setSaveConsumer(v -> saveDouble(Config.INTER_CHAT_CHAIN_PROBABILITY, v))
                .build());
        interChat.add(entryBuilder.startIntSlider(
                        Component.translatable("config.maid_self_talk.inter_chat.max_chain_rounds"),
                        Config.INTER_CHAT_MAX_CHAIN_ROUNDS.get(), 1, 50)
                .setDefaultValue(10)
                .setTooltip(Component.translatable("config.maid_self_talk.inter_chat.max_chain_rounds.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.INTER_CHAT_MAX_CHAIN_ROUNDS, v))
                .build());
        main.add(interChat.build());

        // 子页：环境感知（默认值与 Config 定义保持一致，重置默认时不会写入错误值）
        SubCategoryBuilder eventContext = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.event_context"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.tooltip"));
        eventContext.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.event_context.enabled"),
                        Config.EVENT_CONTEXT_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.EVENT_CONTEXT_ENABLED, v))
                .build());
        eventContext.add(entryBuilder.startDoubleField(
                        Component.translatable("config.maid_self_talk.event_context.range"),
                        Config.EVENT_CONTEXT_RANGE.get())
                .setMin(1.0).setMax(512.0)
                .setDefaultValue(32.0)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.range.tooltip"))
                .setSaveConsumer(v -> saveDouble(Config.EVENT_CONTEXT_RANGE, v))
                .build());
        eventContext.add(entryBuilder.startIntSlider(
                        Component.translatable("config.maid_self_talk.event_context.max_buffered"),
                        Config.EVENT_CONTEXT_MAX_BUFFERED.get(), 1, 20)
                .setDefaultValue(5)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.max_buffered.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.EVENT_CONTEXT_MAX_BUFFERED, v))
                .build());
        eventContext.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.event_context.hurt_enabled"),
                        Config.EVENT_CONTEXT_HURT_ENABLED.get())
                .setDefaultValue(false)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.hurt_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.EVENT_CONTEXT_HURT_ENABLED, v))
                .build());
        eventContext.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.event_context.self_enabled"),
                        Config.EVENT_CONTEXT_SELF_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.self_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.EVENT_CONTEXT_SELF_ENABLED, v))
                .build());
        eventContext.add(entryBuilder.startIntField(
                        Component.translatable("config.maid_self_talk.event_context.hurt_max_age"),
                        Config.EVENT_CONTEXT_HURT_MAX_AGE_SECONDS.get())
                .setMin(1).setMax(600)
                .setDefaultValue(60)
                .setTooltip(Component.translatable("config.maid_self_talk.event_context.hurt_max_age.tooltip"))
                .setSaveConsumer(v -> saveInt(Config.EVENT_CONTEXT_HURT_MAX_AGE_SECONDS, v))
                .build());
        main.add(eventContext.build());

        SubCategoryBuilder maidIdentity = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.maid_identity"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.maid_identity.tooltip"));
        maidIdentity.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.maid_identity.enabled"),
                        Config.MAID_IDENTITY_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.maid_identity.enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.MAID_IDENTITY_ENABLED, v))
                .build());
        maidIdentity.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.maid_identity.tool_enabled"),
                        Config.MAID_IDENTITY_TOOL_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.maid_identity.tool_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.MAID_IDENTITY_TOOL_ENABLED, v))
                .build());
        main.add(maidIdentity.build());

        SubCategoryBuilder selfTalkPause = entryBuilder.startSubCategory(
                        Component.translatable("config.maid_self_talk.self_talk_pause"))
                .setExpanded(false)
                .setTooltip(Component.translatable("config.maid_self_talk.self_talk_pause.tooltip"));
        selfTalkPause.add(entryBuilder.startBooleanToggle(
                        Component.translatable("config.maid_self_talk.self_talk_pause.tool_enabled"),
                        Config.SELF_TALK_PAUSE_TOOL_ENABLED.get())
                .setDefaultValue(true)
                .setTooltip(Component.translatable("config.maid_self_talk.self_talk_pause.tool_enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(Config.SELF_TALK_PAUSE_TOOL_ENABLED, v))
                .build());
        main.add(selfTalkPause.build());

        globalAi.addEntry(main.build());
    }

    private static SubCategoryBuilder stateCategory(ConfigEntryBuilder entryBuilder, String key,
                                                    ForgeConfigSpec.BooleanValue enabled,
                                                    ForgeConfigSpec.IntValue minInterval,
                                                    ForgeConfigSpec.IntValue maxInterval,
                                                    ForgeConfigSpec.DoubleValue range,
                                                    ForgeConfigSpec.IntValue keepCount,
                                                    boolean defaultEnabled, int defaultMin, int defaultMax,
                                                    double defaultRange, int defaultKeep) {
        SubCategoryBuilder builder = entryBuilder.startSubCategory(Component.translatable(key))
                .setExpanded(false)
                .setTooltip(Component.translatable(key + ".tooltip"));
        builder.add(entryBuilder.startBooleanToggle(Component.translatable(key + ".enabled"),
                        enabled.get())
                .setDefaultValue(defaultEnabled)
                .setTooltip(Component.translatable(key + ".enabled.tooltip"))
                .setSaveConsumer(v -> saveBool(enabled, v))
                .build());
        builder.add(entryBuilder.startIntField(Component.translatable(key + ".min_interval"),
                        minInterval.get())
                .setMin(10).setMax(86400)
                .setDefaultValue(defaultMin)
                .setTooltip(Component.translatable(key + ".min_interval.tooltip"))
                .setSaveConsumer(v -> saveInt(minInterval, v))
                .build());
        builder.add(entryBuilder.startIntField(Component.translatable(key + ".max_interval"),
                        maxInterval.get())
                .setMin(10).setMax(86400)
                .setDefaultValue(defaultMax)
                .setTooltip(Component.translatable(key + ".max_interval.tooltip"))
                .setSaveConsumer(v -> saveInt(maxInterval, v))
                .build());
        builder.add(entryBuilder.startDoubleField(Component.translatable(key + ".player_range"),
                        range.get())
                .setMin(1.0).setMax(512.0)
                .setDefaultValue(defaultRange)
                .setTooltip(Component.translatable(key + ".player_range.tooltip"))
                .setSaveConsumer(v -> saveDouble(range, v))
                .build());
        builder.add(entryBuilder.startIntSlider(Component.translatable(key + ".keep_self_talk_count"),
                        keepCount.get(), 1, 50)
                .setDefaultValue(defaultKeep)
                .setTooltip(Component.translatable(key + ".keep_self_talk_count.tooltip"))
                .setSaveConsumer(v -> saveInt(keepCount, v))
                .build());
        return builder;
    }

    private static void saveStr(ForgeConfigSpec.ConfigValue<String> spec, String value) {
        spec.set(value);
        spec.save();
    }

    private static void saveBool(ForgeConfigSpec.BooleanValue spec, boolean value) {
        spec.set(value);
        spec.save();
    }

    private static void saveInt(ForgeConfigSpec.IntValue spec, int value) {
        spec.set(value);
        spec.save();
    }

    private static void saveDouble(ForgeConfigSpec.DoubleValue spec, double value) {
        spec.set(value);
        spec.save();
    }
}
