package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 独立 main：确定性验证主动发言暂停的参数编解码、Schema、状态边界、计时、
 * NBT 往返、许可表与到派发规则适配口的连接；不启动游戏或实体。
 */
public final class SelfTalkPauseTest {

    private static int checks;

    private SelfTalkPauseTest() {
    }

    public static void main(String[] args) {
        codecAndDefaults();
        codecStrictness();
        schemaOptionalFields();
        stateBoundaries();
        tickResumeReset();
        nbtRoundTrip();
        permissionTable();
        dispatchAdapters();
        sendHintAvailability();
        toolResultWording();
        System.out.println("SelfTalkPauseTest: all " + checks + " checks passed");
    }

    private static void codecAndDefaults() {
        checkArguments("空对象使用默认 300 秒与允许打断", decode("{}"), 300, true);
        checkArguments("只给时长时策略默认 true", decode("{\"duration_seconds\":120}"), 120, true);
        checkArguments("只给策略时时长默认 300", decode("{\"allow_non_owner_interrupt\":false}"), 300, false);
        checkArguments("两参数同时给出", decode("{\"duration_seconds\":60,\"allow_non_owner_interrupt\":false}"),
                60, false);
        checkArguments("显式 true 与上限值可解码", decode("{\"duration_seconds\":1200,\"allow_non_owner_interrupt\":true}"),
                1200, true);
    }

    private static void codecStrictness() {
        checkDecodeError("字符串时长按类型错误拒绝", "{\"duration_seconds\":\"30\"}");
        checkDecodeError("字符串布尔按类型错误拒绝", "{\"allow_non_owner_interrupt\":\"false\"}");
        checkDecodeError("数字布尔按类型错误拒绝", "{\"allow_non_owner_interrupt\":0}");
        checkDecodeError("布尔时长按类型错误拒绝", "{\"duration_seconds\":true}");
        checkDecodeError("小数时长按类型错误拒绝", "{\"duration_seconds\":30.5}");
        checkDecodeError("显式 null 时长按类型错误拒绝", "{\"duration_seconds\":null}");
        checkDecodeError("显式 null 布尔按类型错误拒绝", "{\"allow_non_owner_interrupt\":null}");
        checkDecodeError("非对象参数按类型错误拒绝", "[]");

        PauseSelfTalkArguments huge = decode("{\"duration_seconds\":4294967396}");
        MaidSelfTalkPauseState hugeState = new MaidSelfTalkPauseState();
        MaidSelfTalkPauseState.PauseResult hugeResult =
                hugeState.pause(huge.durationSeconds(), huge.allowNonOwnerInterrupt());
        check("超大时长不回绕为 100 秒而按上限夹紧", huge.durationSeconds() == Integer.MAX_VALUE
                && hugeResult.accepted() && hugeResult.clamped()
                && hugeResult.effectiveSeconds() == 1200 && hugeState.remainingPauseTicks() == 24000);

        PauseSelfTalkArguments hugeNegative = decode("{\"duration_seconds\":-4294967396}");
        MaidSelfTalkPauseState negativeState = new MaidSelfTalkPauseState();
        check("超大负时长饱和后仍按低于下限拒绝",
                hugeNegative.durationSeconds() == Integer.MIN_VALUE
                        && !negativeState.pause(hugeNegative.durationSeconds(),
                                hugeNegative.allowNonOwnerInterrupt()).accepted()
                        && !negativeState.isPaused());

        MaidSelfTalkPauseState kept = new MaidSelfTalkPauseState();
        kept.pause(600, false);
        var bad = PauseSelfTalkArguments.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"duration_seconds\":\"30\",\"allow_non_owner_interrupt\":\"false\"}"));
        check("错误参数无结果也不产生部分结果，原暂停状态不受影响",
                bad.result().isEmpty() && bad.resultOrPartial(ignored -> { }).isEmpty()
                        && kept.isPaused() && kept.remainingPauseTicks() == 12000
                        && !kept.allowNonOwnerInterrupt());
    }

    private static void checkDecodeError(String name, String json) {
        var result = PauseSelfTalkArguments.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json));
        check(name, result.result().isEmpty()
                && result.resultOrPartial(ignored -> { }).isEmpty()
                && result.error().isPresent());
    }

    private static void schemaOptionalFields() {
        ObjectParameter root = PauseSelfTalkArguments.populateSchema(ObjectParameter.create());
        JsonObject schema = JsonParser.parseString(new Gson().toJson(root)).getAsJsonObject();
        check("Schema 根类型为 object", schema.has("type") && "object".equals(schema.get("type").getAsString()));
        JsonObject properties = schema.getAsJsonObject("properties");
        check("Schema 包含两个参数", properties != null
                && properties.has(PauseSelfTalkArguments.DURATION_KEY)
                && properties.has(PauseSelfTalkArguments.ALLOW_NON_OWNER_INTERRUPT_KEY));
        JsonObject duration = properties.getAsJsonObject(PauseSelfTalkArguments.DURATION_KEY);
        check("时长 Schema 为整数且最小值为 60", "integer".equals(duration.get("type").getAsString())
                && duration.has("minimum") && duration.get("minimum").getAsInt() == 60);
        check("时长说明为固定英文并包含默认值与上下限",
                duration.has("description")
                        && duration.get("description").getAsString().contains("Defaults to 300")
                        && duration.get("description").getAsString().contains("rejected")
                        && duration.get("description").getAsString().contains("clamped"));
        JsonObject allow = properties.getAsJsonObject(PauseSelfTalkArguments.ALLOW_NON_OWNER_INTERRUPT_KEY);
        check("打断策略 Schema 为布尔且说明默认 true", "boolean".equals(allow.get("type").getAsString())
                && allow.has("description")
                && allow.get("description").getAsString().contains("Defaults to true"));
        check("两个参数均不进入 required", !requiredContains(schema, PauseSelfTalkArguments.DURATION_KEY)
                && !requiredContains(schema, PauseSelfTalkArguments.ALLOW_NON_OWNER_INTERRUPT_KEY));
    }

    private static void stateBoundaries() {
        MaidSelfTalkPauseState state = new MaidSelfTalkPauseState();
        MaidSelfTalkPauseState.PauseResult belowMin = state.pause(59, false);
        check("低于 60 秒拒绝且未暂停时不改动状态", !belowMin.accepted() && !belowMin.overridden()
                && !belowMin.clamped() && !state.isPaused() && state.remainingPauseTicks() == 0
                && state.allowNonOwnerInterrupt());
        MaidSelfTalkPauseState.PauseResult zero = state.pause(0, false);
        check("0 秒同样拒绝且不改动状态", !zero.accepted() && !state.isPaused()
                && state.remainingPauseTicks() == 0 && state.allowNonOwnerInterrupt());

        MaidSelfTalkPauseState.PauseResult sixty = state.pause(60, false);
        check("60 秒受理并转换为 1200 tick", sixty.accepted() && !sixty.overridden() && !sixty.clamped()
                && sixty.effectiveSeconds() == 60 && state.remainingPauseTicks() == 1200
                && !state.allowNonOwnerInterrupt());

        MaidSelfTalkPauseState.PauseResult rejectedOverride = state.pause(59, true);
        check("覆盖时低值拒绝并保留旧暂停与策略", !rejectedOverride.accepted()
                && state.remainingPauseTicks() == 1200 && !state.allowNonOwnerInterrupt());

        MaidSelfTalkPauseState.PauseResult clamped = state.pause(1201, true);
        check("1201 秒夹紧 1200 秒并覆盖旧状态", clamped.accepted() && clamped.overridden()
                && clamped.clamped() && clamped.effectiveSeconds() == 1200
                && state.remainingPauseTicks() == 24000 && state.allowNonOwnerInterrupt());

        MaidSelfTalkPauseState.PauseResult huge = state.pause(Integer.MAX_VALUE, false);
        check("极大值先夹紧再转 tick，不溢出", huge.accepted() && huge.clamped()
                && huge.effectiveSeconds() == 1200 && state.remainingPauseTicks() == 24000
                && !state.allowNonOwnerInterrupt());

        MaidSelfTalkPauseState.PauseResult exactMax = state.pause(1200, true);
        check("1200 秒合法且不标记夹紧", exactMax.accepted() && !exactMax.clamped()
                && exactMax.effectiveSeconds() == 1200 && state.remainingPauseTicks() == 24000
                && state.allowNonOwnerInterrupt());
    }

    private static void tickResumeReset() {
        MaidSelfTalkPauseState state = new MaidSelfTalkPauseState();
        state.pause(60, false);
        int frozenTicks = state.remainingPauseTicks();
        state.allowsSpeak(false);
        check("不执行 tick 时剩余计时保持不变（模拟卸载冻结）",
                state.isPaused() && state.remainingPauseTicks() == frozenTicks);
        for (int i = 0; i < 1199; i++) {
            state.tick();
        }
        check("递减到剩余 1 tick 仍暂停", state.isPaused() && state.remainingPauseTicks() == 1);
        state.tick();
        check("归零后变为未暂停", !state.isPaused() && state.remainingPauseTicks() == 0);
        state.tick();
        check("归零后继续 tick 不出现负值", state.remainingPauseTicks() == 0);

        state.pause(60, false);
        check("提前恢复返回 true 并重置策略", state.resume() && !state.isPaused()
                && state.remainingPauseTicks() == 0 && state.allowNonOwnerInterrupt());
        check("未暂停再次恢复返回 false 且状态不变", !state.resume() && !state.isPaused()
                && state.remainingPauseTicks() == 0 && state.allowNonOwnerInterrupt());

        state.pause(60, false);
        state.tick();
        state.reset();
        check("reset 清零并恢复默认策略", !state.isPaused() && state.remainingPauseTicks() == 0
                && state.allowNonOwnerInterrupt());
    }

    private static void nbtRoundTrip() {
        MaidSelfTalkPauseState state = new MaidSelfTalkPauseState();
        state.pause(120, false);
        CompoundTag parent = new CompoundTag();
        parent.putString("other", "keep");
        state.writeToTag(parent);
        check("暂停时写入复合键并保留父级其他键", parent.contains("MaidSelfTalkPause", Tag.TAG_COMPOUND)
                && "keep".equals(parent.getString("other")));
        CompoundTag pauseTag = parent.getCompound("MaidSelfTalkPause");
        check("写入实际剩余 tick 与打断策略", pauseTag.getInt("remainingPauseTicks") == 2400
                && !pauseTag.getBoolean("allowNonOwnerInterrupt"));

        MaidSelfTalkPauseState loaded = new MaidSelfTalkPauseState();
        loaded.readFromTag(parent);
        check("读档恢复剩余 tick 与打断策略", loaded.isPaused()
                && loaded.remainingPauseTicks() == 2400 && !loaded.allowNonOwnerInterrupt());

        loaded.pause(300, false);
        loaded.readFromTag(new CompoundTag());
        check("读档缺少暂停键时重置为未暂停", !loaded.isPaused()
                && loaded.remainingPauseTicks() == 0 && loaded.allowNonOwnerInterrupt());

        CompoundTag zeroRemaining = new CompoundTag();
        CompoundTag zeroInner = new CompoundTag();
        zeroInner.putInt("remainingPauseTicks", 0);
        zeroInner.putBoolean("allowNonOwnerInterrupt", false);
        zeroRemaining.put("MaidSelfTalkPause", zeroInner);
        loaded.readFromTag(zeroRemaining);
        check("剩余 tick 非正时保持未暂停且策略默认 true", !loaded.isPaused()
                && loaded.remainingPauseTicks() == 0 && loaded.allowNonOwnerInterrupt());

        CompoundTag missingBool = new CompoundTag();
        CompoundTag remainingOnly = new CompoundTag();
        remainingOnly.putInt("remainingPauseTicks", 100);
        missingBool.put("MaidSelfTalkPause", remainingOnly);
        loaded.readFromTag(missingBool);
        check("缺少打断布尔字段时默认允许", loaded.isPaused()
                && loaded.remainingPauseTicks() == 100 && loaded.allowNonOwnerInterrupt());

        state.resume();
        state.writeToTag(parent);
        check("恢复后写回移除暂停键并保留父级其他键",
                !parent.contains("MaidSelfTalkPause") && "keep".equals(parent.getString("other")));
    }

    private static void permissionTable() {
        MaidSelfTalkPauseState state = new MaidSelfTalkPauseState();
        check("未暂停时主动发言与互聊回应均许可", state.allowsSpeak(false)
                && state.allowsSpeak(true) && !state.isPaused());

        state.pause(120, true);
        int remaining = state.remainingPauseTicks();
        check("暂停且允许打断：主动拒绝、互聊回应放行",
                !state.allowsSpeak(false) && state.allowsSpeak(true));
        state.allowsSpeak(false);
        state.allowsSpeak(true);
        check("许可查询不消耗也不重置暂停计时",
                state.isPaused() && state.remainingPauseTicks() == remaining);

        state.pause(120, false);
        remaining = state.remainingPauseTicks();
        check("暂停且不允许打断：主动与互聊回应均拒绝",
                !state.allowsSpeak(false) && !state.allowsSpeak(true));
        check("拒绝许可查询不消耗暂停计时",
                state.isPaused() && state.remainingPauseTicks() == remaining);
    }

    private static void dispatchAdapters() {
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000187");
        AutomaticDispatchRules.Runtime runtime = new AutomaticDispatchRules.Runtime();
        runtime.login(owner, 100);
        Set<UUID> welcomed = new HashSet<>();
        MaidSelfTalkPauseState pauseState = new MaidSelfTalkPauseState();
        pauseState.pause(300, false);
        int[] slots = {0};
        int[] triggers = {0};
        long[] next = {-1};
        AutomaticDispatchRules.WelcomeAttempt attempt = new AutomaticDispatchRules.WelcomeAttempt() {
            @Override public boolean busy() { return false; }
            @Override public boolean enabled() { return pauseState.allowsSpeak(false); }
            @Override public boolean ownerOnline() { return true; }
            @Override public int windowTicks() { return 200; }
            @Override public boolean playerEnabled() { return true; }
            @Override public boolean acquireSlot() { slots[0]++; return true; }
            @Override public boolean trigger() { triggers[0]++; return true; }
            @Override public int cooldownTicks() { return 400; }
        };
        boolean pausedWelcome = AutomaticDispatchRules.welcome(runtime, welcomed, owner, 100, attempt,
                value -> next[0] = value);
        check("暂停时欢迎不进入受理分支、不取额度", !pausedWelcome && slots[0] == 0
                && triggers[0] == 0 && welcomed.isEmpty() && next[0] == -1);

        pauseState.resume();
        boolean resumedWelcome = AutomaticDispatchRules.welcome(runtime, welcomed, owner, 100, attempt,
                value -> next[0] = value);
        check("恢复后欢迎正常受理并取额度", resumedWelcome && slots[0] == 1
                && triggers[0] == 1 && welcomed.contains(owner) && next[0] == 500);

        MaidSelfTalkPauseState interruptible = new MaidSelfTalkPauseState();
        interruptible.pause(300, true);
        Deque<QueueEntry> queue = new ArrayDeque<>(List.of(new QueueEntry(true), new QueueEntry(false)));
        List<String> dispatched = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        AutomaticDispatchRules.drainReady(queue, () -> false, entry -> {
            String label = entry.responder() ? "responder" : "self-talk";
            if (interruptible.allowsSpeak(entry.responder())) {
                dispatched.add(label);
            } else {
                rejected.add(label);
            }
        });
        check("暂停允许打断时队列中的合法回应仍出队、主动请求被拒",
                dispatched.equals(List.of("responder")) && rejected.equals(List.of("self-talk"))
                        && queue.isEmpty());

        interruptible.pause(300, false);
        Deque<QueueEntry> blockedQueue = new ArrayDeque<>(List.of(new QueueEntry(true), new QueueEntry(false)));
        List<String> blockedDispatched = new ArrayList<>();
        List<String> blockedRejected = new ArrayList<>();
        AutomaticDispatchRules.drainReady(blockedQueue, () -> false, entry -> {
            String label = entry.responder() ? "responder" : "self-talk";
            if (interruptible.allowsSpeak(entry.responder())) {
                blockedDispatched.add(label);
            } else {
                blockedRejected.add(label);
            }
        });
        check("暂停不允许打断时回应与主动请求都从队列拒绝",
                blockedDispatched.isEmpty()
                        && blockedRejected.equals(List.of("responder", "self-talk"))
                        && blockedQueue.isEmpty());

        Deque<ChainEntry> oldQueue = new ArrayDeque<>(List.of(
                new ChainEntry(0), new ChainEntry(9), new ChainEntry(9), new ChainEntry(10)));
        List<Long> released = new ArrayList<>();
        AutomaticDispatchRules.discardQueue(oldQueue, ChainEntry::chainId, id -> {
            check("释放链前队列已清空", oldQueue.isEmpty());
            released.add(id);
        });
        check("成功暂停清空旧队列并每个非零链只释放一次",
                oldQueue.isEmpty() && released.equals(List.of(9L, 10L)));
    }

    private static void sendHintAvailability() {
        String withoutTool = MaidSelfTalkPause.buildSendHint(false);
        String withTool = MaidSelfTalkPause.buildSendHint(true);
        check("未携带恢复工具时保留暂停说明但不要求调用工具",
                withoutTool.contains("This reply does not end the pause.")
                        && !withoutTool.contains("resume_self_talk"));
        check("携带恢复工具时追加调用指引",
                withTool.contains("This reply does not end the pause.")
                        && withTool.contains("Call resume_self_talk"));
    }

    private static void toolResultWording() {
        String normal = PauseSelfTalkTool.resultText(
                new MaidSelfTalkPauseState.PauseResult(true, false, false, 300), true);
        check("工具回包不把自话或互聊引向玩家",
                normal.contains("Continue the current conversation or monologue in character.")
                        && !normal.contains("player"));
        String clamped = PauseSelfTalkTool.resultText(
                new MaidSelfTalkPauseState.PauseResult(true, false, true, 1200), true);
        check("夹紧分支只要求任何回复都不提上限",
                clamped.contains("in any reply") && !clamped.contains("to the player"));
    }

    private static PauseSelfTalkArguments decode(String json) {
        return PauseSelfTalkArguments.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json))
                .result().orElseThrow(() -> new AssertionError("Codec 解码失败: " + json));
    }

    private static void checkArguments(String name, PauseSelfTalkArguments arguments,
                                       int expectedSeconds, boolean expectedAllow) {
        check(name, arguments != null && arguments.durationSeconds() == expectedSeconds
                && arguments.allowNonOwnerInterrupt() == expectedAllow);
    }

    private static boolean requiredContains(JsonObject schema, String key) {
        JsonElement required = schema.get("required");
        if (required == null || !required.isJsonArray()) {
            return false;
        }
        for (JsonElement element : required.getAsJsonArray()) {
            if (key.equals(element.getAsString())) {
                return true;
            }
        }
        return false;
    }

    private record QueueEntry(boolean responder) {
    }

    private record ChainEntry(long chainId) {
    }

    private static void check(String name, boolean condition) {
        checks++;
        if (!condition) {
            throw new AssertionError(name);
        }
    }
}
