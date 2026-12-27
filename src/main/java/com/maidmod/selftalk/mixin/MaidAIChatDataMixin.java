package com.maidmod.selftalk.mixin;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatData;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.util.CappedQueue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maidmod.selftalk.AutonomousChatHistory;
import com.maidmod.selftalk.AutonomousChatHistoryHost;
import com.maidmod.selftalk.AutonomousChatHistoryMigration;
import com.maidmod.selftalk.HistoryRetrievalCache;
import com.maidmod.selftalk.MaidSelfTalkPauseHost;
import com.maidmod.selftalk.MaidSelfTalkPauseState;
import com.maidmod.selftalk.MaidSelfTalkService;
import com.maidmod.selftalk.OverheardChatSavedData;
import com.maidmod.selftalk.OverheardChatStore;
import com.maidmod.selftalk.SelfTalkProvenance;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立聊天档案的存储宿主与历史清空钩子。
 * <p>
 * 挂载：为每个 {@code MaidAIChatData} 实例持有一份 {@link AutonomousChatHistory}
 * （双线统一，不新增 NeoForge 附件或 Forge 实体字段）。数据随该女仆 AI 数据写入世界存档，
 * 不放静态状态表——静态表随实体卸载清空，而档案必须跨卸载与重启保留。
 * <p>
 * 顺序元数据：在四个 {@code add*History} 方法调用 {@code CappedQueue.add} 的位置包装原调用，
 * 把实际入队动作交给档案入口，在该锁内完成「实际入队 + 按队列补顺序号 + 旁路登记」。
 * 不修改消息正文/角色/工具字段，也不使用 {@code peekFirst()} 猜刚插入的是哪条消息
 * （响应线程与主线程交错时猜法必然出错）。
 * <p>
 * 档案的 NBT：{@code writeToTag} 内观察 {@code LLMMessage.CODEC.listOf().encodeStart(...)} 的实参，
 * 拿到 TLM <b>本次实际序列化的那一份快照</b>，顺序元数据与之逐位对应——
 * 绝不分别读取两次可变队列再假设下标一致。{@code readFromTag} 在 RETURN 处读取已settle的队列，
 * 按同一序列位置重新绑定顺序号。
 * <p>
 * 客户端支持：原版开屏同步（{@code SyncMaidAIDataPacket}）同样走这两个方法，
 * 因此新 tag 的读写必须客户端可用；服务端专属的状态访问（指纹附件）仍留在服务端分支内。
 */
@Mixin(MaidAIChatData.class)
public abstract class MaidAIChatDataMixin implements AutonomousChatHistoryHost, MaidSelfTalkPauseHost {

    /** 每实例一份的独立档案（惰性创建：读写任一侧首次访问时建立） */
    @Unique
    private AutonomousChatHistory maid_self_talk$history;

    /** 每实例一份的主动发言暂停状态：随女仆 AI 数据存档，不挂静态表 */
    @Unique
    private MaidSelfTalkPauseState maid_self_talk$pauseState = new MaidSelfTalkPauseState();

    @Override
    public MaidSelfTalkPauseState maid_self_talk$pauseState() {
        return maid_self_talk$pauseState;
    }

    @Override
    public AutonomousChatHistory maid_self_talk$autonomousHistory() {
        if (this.maid_self_talk$history == null) {
            this.maid_self_talk$history = new AutonomousChatHistory(((MaidAIChatData) (Object) this).getMaid());
        }
        return this.maid_self_talk$history;
    }

    // ===== 顺序元数据：四个 add*History 的实际入队点 =====

    @WrapOperation(method = "addUserHistory(Ljava/lang/String;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/util/CappedQueue;add(Ljava/lang/Object;)V"))
    private void maid_self_talk$orderUserHistory(CappedQueue<LLMMessage> queue, Object element,
                                                 Operation<Void> original) {
        maid_self_talk$orderEnqueue(queue, element, original);
    }

    /**
     * 普通 assistant 回复（不带工具）入队点。
     */
    @WrapOperation(method = "addAssistantHistory(Ljava/lang/String;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/util/CappedQueue;add(Ljava/lang/Object;)V"))
    private void maid_self_talk$orderAssistantHistory(CappedQueue<LLMMessage> queue, Object element,
                                                      Operation<Void> original) {
        maid_self_talk$orderEnqueue(queue, element, original);
    }

    /**
     * 带工具调用的 assistant 入队点（玩家 chat 的工具过程仍会走这里，需要顺序号）。
     * <p>
     * 选择器写全描述符：{@code addAssistantHistory} 有重载，只给名字会让注入目标有歧义。
     */
    @WrapOperation(method = "addAssistantHistory(Ljava/lang/String;Ljava/util/List;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/util/CappedQueue;add(Ljava/lang/Object;)V"))
    private void maid_self_talk$orderAssistantToolCallHistory(CappedQueue<LLMMessage> queue, Object element,
                                                              Operation<Void> original) {
        maid_self_talk$orderEnqueue(queue, element, original);
    }

    @WrapOperation(method = "addToolHistory(Ljava/lang/String;Ljava/lang/String;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/github/tartaricacid/touhoulittlemaid/util/CappedQueue;add(Ljava/lang/Object;)V"))
    private void maid_self_talk$orderToolHistory(CappedQueue<LLMMessage> queue, Object element,
                                                 Operation<Void> original) {
        maid_self_talk$orderEnqueue(queue, element, original);
    }

    /**
     * 把原入队操作交给档案入口，在同一把锁内执行并按实际队列补顺序号。
     * <p>
     * 非预期元素类型同样经原操作入队——包装器不重新实现队列逻辑，也不把其他元素强制转成消息。
     */
    @Unique
    private void maid_self_talk$orderEnqueue(CappedQueue<LLMMessage> queue, Object element,
                                             Operation<Void> original) {
        maid_self_talk$autonomousHistory().trackTlmEnqueue(queue, () -> original.call(queue, element));
    }

    // ===== NBT =====

    /**
     * 捕获 TLM 本次实际序列化的历史快照：在 {@code writeToTag} 的
     * {@code LLMMessage.CODEC.listOf().encodeStart(NbtOps.INSTANCE, llmMessages)} 调用处观察参数，
     * 记下参数 1（实际待编码列表）的引用。
     * <p>
     * 顺序元数据必须与这份快照逐位对应——若改成在 writeToTag 返回后再读一次队列，
     * 两次读取之间可能发生容量淘汰或新消息入队，下标就对不上了。
     * 只读观察，不改参数、不复制列表、不自行编码。
     */
    @ModifyArgs(method = "writeToTag",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/serialization/Codec;encodeStart(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"))
    private void maid_self_talk$captureSerializedSnapshot(Args args) {
        // 接收者不计入 Args 下标：参数 0 是 DynamicOps，参数 1 是实际 List<LLMMessage>
        Object encoded = args.get(1);
        if (encoded instanceof List<?> list) {
            @SuppressWarnings("unchecked")
            List<LLMMessage> snapshot = (List<LLMMessage>) list;
            maid_self_talk$pendingSnapshot = snapshot;
        }
    }

    /** TLM 本次写出的历史快照（由上面的重定向在编码前填入，writeToTag 返回后即被使用并清空） */
    @Unique
    private List<LLMMessage> maid_self_talk$pendingSnapshot;

    /**
     * 服务端 AI 数据保存／同步前的最后一次迁移机会。
     * <p>
     * 必须在 TLM 序列化历史<b>之前</b>执行：迁移会把旧自话移出 TLM 队列，
     * 先序列化再迁移会让存档里同时留下「TLM 历史中的旧自话」与「档案中的同一条」，
     * 下次读档即出现重复展示。非主线程时迁移自行延后（本次照常写出，迁移完成标记未落位，
     * 下次保存再收敛——两条路径都不会产生重复记录）。
     */
    @Inject(method = "writeToTag", at = @At("HEAD"))
    private void maid_self_talk$migrateBeforeWrite(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        AutonomousChatHistoryMigration.ensureMigratedForSave((MaidAIChatData) (Object) this);
    }

    @Inject(method = "writeToTag", at = @At("RETURN"))
    private void maid_self_talk$writeAutonomousHistory(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        MaidAIChatData self = (MaidAIChatData) (Object) this;
        // 快照为空说明本次历史为空（TLM 未写出 MaidHistoryChat），顺序元数据取空表即可；
        // 档案本体与顺序号分配器仍需随存档落盘，否则清空后的隐藏边界与后续顺序会丢
        List<LLMMessage> snapshot = this.maid_self_talk$pendingSnapshot;
        this.maid_self_talk$pendingSnapshot = null;
        AutonomousChatHistoryHost.write(self, tag,
                snapshot == null ? List.of() : snapshot);
    }

    /**
     * 读档：TLM 自身的历史解析在 RETURN 前已完成，此时队列已 settle，
     * 按同一序列位置重新绑定顺序号（相同正文、相同 tick 的不同消息不得合并）。
     */
    @Inject(method = "readFromTag", at = @At("RETURN"))
    private void maid_self_talk$readAutonomousHistory(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        MaidAIChatData self = (MaidAIChatData) (Object) this;
        // descendingIterator 给出的是旧到新（队列头部最新，见 CappedQueue.add 的 offerFirst），
        // 与 writeTag 归一化后写入的顺序表同向，逐位绑定才对得上
        List<LLMMessage> dequeInOrder = new ArrayList<>();
        self.getHistory().getDeque().descendingIterator().forEachRemaining(dequeInOrder::add);
        AutonomousChatHistoryHost.read(self, tag, dequeInOrder);
    }

    @Inject(method = "writeToTag", at = @At("RETURN"))
    private void maid_self_talk$writePauseState(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        CompoundTag target = cir.getReturnValue() != null ? cir.getReturnValue() : tag;
        maid_self_talk$pauseState.writeToTag(target);
    }

    @Inject(method = "readFromTag", at = @At("RETURN"))
    private void maid_self_talk$readPauseState(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        maid_self_talk$pauseState.readFromTag(tag);
    }

    // ===== 历史清空（TLM 清理记忆） =====

    /**
     * 清空前：完成必要的旧数据迁移，避免旧自话尚未归档就被原版删除。
     */
    @Inject(method = "clearAllChatMemory", at = @At("HEAD"))
    private void maid_self_talk$migrateBeforeClear(CallbackInfo ci) {
        AutonomousChatHistoryMigration.ensureMigratedOnServerThread(
                ((MaidAIChatData) (Object) this).getMaid());
    }

    /**
     * 清空后：TLM 已清掉普通历史、摘要与 token 用量；此处同步清空本 mod 的独立状态。
     * <ul>
     *   <li>有效自话上下文清空（不再参与模型请求）；</li>
     *   <li>展示隐藏边界推进到当前末尾（旧记录立即不展示，但仍在档案里，不重置顺序号分配器）；</li>
     *   <li>旁路顺序元数据按已清空的队列剪枝（队列已空，死条目一并清掉）；</li>
     *   <li>服务端额外清理旧来源指纹与检索缓存；客户端实体不携带这些运行状态，只做上面几项。</li>
     * </ul>
     * 隐藏边界随世界存档保留：重新打开界面、重新登录、重启服务器后仍然有效，
     * 而清空之后产生的新记录顺序号更大，正常显示。
     */
    @Inject(method = "clearAllChatMemory", at = @At("TAIL"))
    private void maid_self_talk$clearProvenance(CallbackInfo ci) {
        MaidAIChatData self = (MaidAIChatData) (Object) this;
        // 清空聊天记忆同步结束主动发言暂停；放在客户端早退之前，双端与运行时状态一致
        maid_self_talk$pauseState.reset();
        EntityMaid maid = self.getMaid();
        AutonomousChatHistory history = maid_self_talk$autonomousHistory();
        history.clearValidContext();
        history.advanceHiddenBoundary();
        history.pruneOrderMetadata(self.getHistory().getDeque());
        if (maid.level().isClientSide()) {
            // 客户端：原版按钮已清空本地显示列表；这里同步档案侧的隐藏边界与有效上下文镜像，
            // 不再沿用「客户端直接 return、完全不处理」的旧逻辑
            return;
        }
        SelfTalkProvenance.clearAll(maid);
        // 服务端：推进清空世代并作废清空前已开始的本 mod 请求（含在途规划与已派发的正式请求、
        // 互聊链上对方对本女仆的续接）。作废后迟到结果只清自己的资源，不写档案/窗口/事件/广播。
        // 这里只处理本 mod 的请求，不扩展为全面重写 TLM 普通玩家请求的取消机制
        MaidSelfTalkService.invalidateRequestsOnClear(maid);
        // 偷听：一并清空这只女仆的锚点、有效原文、已召回档案与相关引用（其他女仆不受影响），
        // 并丢弃该女仆的检索缓存——旧缓存里的档案分组已不再属于她的引用记录
        OverheardChatStore store = OverheardChatSavedData.storeOf(maid.level().getServer());
        if (store != null) {
            store.clearMaid(maid.getUUID());
            OverheardChatSavedData data = OverheardChatSavedData.get(maid.level().getServer());
            if (data != null) {
                data.markDirtyIfChanged();
            }
        }
        HistoryRetrievalCache.drop(maid);
    }
}
