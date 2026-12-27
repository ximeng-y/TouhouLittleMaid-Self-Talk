package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.BoolParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.IntegerParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Encoder;
import com.mojang.serialization.JsonOps;

import java.math.BigDecimal;

/**
 * 暂停工具的两个可选参数：Codec 与 Schema 共用同一组键与默认值。
 * <p>
 * 只有真正缺失的字段才填默认值；显式传入的字段必须是对应的 JSON 类型，
 * 类型错误返回不含部分结果的解码错误，TLM 不会执行工具，原暂停状态与队列保持不变。
 * 时长在宽精度上比较 {@code int} 范围以避免转 int 时回绕：过大的值饱和为 {@code Integer.MAX_VALUE}，
 * 再由 {@link MaidSelfTalkPauseState#pause} 夹紧到上限；低于下限与超过上限的语义仍由该入口统一处理。
 */
public record PauseSelfTalkArguments(int durationSeconds, boolean allowNonOwnerInterrupt) {

    public static final String DURATION_KEY = "duration_seconds";
    public static final String ALLOW_NON_OWNER_INTERRUPT_KEY = "allow_non_owner_interrupt";

    private static final Codec<PauseSelfTalkArguments> CODEC = Codec.of(
            new Encoder<PauseSelfTalkArguments>() {
                @Override
                public <T> DataResult<T> encode(PauseSelfTalkArguments input, DynamicOps<T> ops, T prefix) {
                    return ops.mapBuilder()
                            .add(DURATION_KEY, ops.createInt(input.durationSeconds()))
                            .add(ALLOW_NON_OWNER_INTERRUPT_KEY, ops.createBoolean(input.allowNonOwnerInterrupt()))
                            .build(prefix);
                }
            },
            new Decoder<PauseSelfTalkArguments>() {
                @Override
                public <T> DataResult<Pair<PauseSelfTalkArguments, T>> decode(DynamicOps<T> ops, T input) {
                    return decodeArguments(ops, input);
                }
            });

    public static Codec<PauseSelfTalkArguments> codec() {
        return CODEC;
    }

    @SuppressWarnings("unchecked")
    private static <T> DataResult<Pair<PauseSelfTalkArguments, T>> decodeArguments(DynamicOps<T> ops, T input) {
        return ops.getMap(input).flatMap(map -> {
            T durationElement = map.get(DURATION_KEY);
            T allowElement = map.get(ALLOW_NON_OWNER_INTERRUPT_KEY);
            if (ops instanceof JsonOps && input instanceof JsonObject object) {
                // JsonOps 的 MapLike 会把显式 null 当成缺失；这里按原始对象区分缺失与显式 null。
                // JsonOps 对应 T=JsonElement，转换在运行时必然成立。
                durationElement = object.has(DURATION_KEY) ? (T) object.get(DURATION_KEY) : null;
                allowElement = object.has(ALLOW_NON_OWNER_INTERRUPT_KEY)
                        ? (T) object.get(ALLOW_NON_OWNER_INTERRUPT_KEY) : null;
            }
            DataResult<Integer> duration = durationElement == null
                    ? DataResult.success(MaidSelfTalkPauseState.DEFAULT_DURATION_SECONDS)
                    : decodeDuration(ops, durationElement);
            DataResult<Boolean> allow = allowElement == null
                    ? DataResult.success(true)
                    : decodeAllowNonOwnerInterrupt(ops, allowElement);
            return duration.flatMap(seconds -> allow.map(flag ->
                    Pair.of(new PauseSelfTalkArguments(seconds, flag), input)));
        });
    }

    private static <T> DataResult<Integer> decodeDuration(DynamicOps<T> ops, T element) {
        if (ops instanceof JsonOps) {
            if (!(element instanceof JsonElement json)
                    || !json.isJsonPrimitive()
                    || !json.getAsJsonPrimitive().isNumber()) {
                return durationTypeError();
            }
            return toDurationSeconds(json.getAsJsonPrimitive().getAsNumber());
        }
        return ops.getNumberValue(element).flatMap(PauseSelfTalkArguments::toDurationSeconds);
    }

    private static <T> DataResult<Boolean> decodeAllowNonOwnerInterrupt(DynamicOps<T> ops, T element) {
        if (ops instanceof JsonOps) {
            if (!(element instanceof JsonElement json)
                    || !json.isJsonPrimitive()
                    || !json.getAsJsonPrimitive().isBoolean()) {
                return DataResult.error(() -> ALLOW_NON_OWNER_INTERRUPT_KEY + " must be a boolean");
            }
            return DataResult.success(json.getAsJsonPrimitive().getAsBoolean());
        }
        return ops.getBooleanValue(element);
    }

    private static DataResult<Integer> toDurationSeconds(Number number) {
        BigDecimal value;
        try {
            value = new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            return durationTypeError();
        }
        if (value.stripTrailingZeros().scale() > 0) {
            return durationTypeError();
        }
        if (value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
            return DataResult.success(Integer.MAX_VALUE);
        }
        if (value.compareTo(BigDecimal.valueOf(Integer.MIN_VALUE)) < 0) {
            return DataResult.success(Integer.MIN_VALUE);
        }
        return DataResult.success(value.intValueExact());
    }

    private static DataResult<Integer> durationTypeError() {
        return DataResult.error(() -> DURATION_KEY + " must be an integer number of seconds");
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
