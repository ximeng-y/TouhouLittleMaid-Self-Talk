package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.BoolParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 暂停工具的两个可选参数：Codec 与 Schema 共用同一组键与默认值。
 * <p>
 * 时长不在 Codec 层限制上下限：小于下限由 {@link MaidSelfTalkPauseState#pause} 拒绝，
 * 大于上限由同一入口夹紧，避免把「合理但过大」的请求直接变成解码错误。
 */
public record PauseSelfTalkArguments(int durationSeconds, boolean allowNonOwnerInterrupt) {

    public static final String DURATION_KEY = "duration_seconds";
    public static final String ALLOW_NON_OWNER_INTERRUPT_KEY = "allow_non_owner_interrupt";

    private static final Codec<PauseSelfTalkArguments> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.optionalFieldOf(DURATION_KEY, MaidSelfTalkPauseState.DEFAULT_DURATION_SECONDS)
                    .forGetter(PauseSelfTalkArguments::durationSeconds),
            Codec.BOOL.optionalFieldOf(ALLOW_NON_OWNER_INTERRUPT_KEY, true)
                    .forGetter(PauseSelfTalkArguments::allowNonOwnerInterrupt)
    ).apply(instance, PauseSelfTalkArguments::new));

    public static Codec<PauseSelfTalkArguments> codec() {
        return CODEC;
    }

    /**
     * 向工具参数根对象填充两个可选属性：均不进入 required，参数说明保持固定英文。
     */
    public static ObjectParameter populateSchema(ObjectParameter root) {
        root.addProperties(DURATION_KEY, IntegerParameter.create()
                .setMinimum(MaidSelfTalkPauseState.MIN_DURATION_SECONDS)
                .setDescription("How long to pause proactive speech, in seconds. Defaults to "
                        + MaidSelfTalkPauseState.DEFAULT_DURATION_SECONDS + ". Values below "
                        + MaidSelfTalkPauseState.MIN_DURATION_SECONDS + " are rejected; values above "
                        + MaidSelfTalkPauseState.MAX_DURATION_SECONDS + " are clamped to "
                        + MaidSelfTalkPauseState.MAX_DURATION_SECONDS + "."), false);
        root.addProperties(ALLOW_NON_OWNER_INTERRUPT_KEY, BoolParameter.create()
                .setDescription("Whether other maids may still interrupt the pause with inter-chat replies. "
                        + "Defaults to true."), false);
        return root;
    }
}
