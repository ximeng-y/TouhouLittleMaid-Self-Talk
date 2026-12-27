package com.maidmod.selftalk;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.HistoryMessagesCheck;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.response.ResponseChat;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMMessage;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.server.MinecraftServer;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * 女仆自话服务：新公开入口（本 mod 定义，供状态机调用）。
 * <p>
 * 消息流与玩家 chat 完全同构，保证 LLM 提供商上下文前缀缓存一致：
 * <ol>
 *   <li>@Invoker 调 {@code MaidAIChatManager.getMessages} 拿到 [system 设定, 摘要, ...历史] 前缀；</li>
 *   <li>拼入提示词：自话走 {@link SelfTalkContexts#buildConfiguredUserMessage}（按玩家三态偏好选择环境信息，
 *       含固定上下文前缀与感知段）；欢迎语保留旧环境口径（分类级随机 + TLM 固定上下文，不读偏好、不消费事件），
 *       历史组装与自话一样按玩家历史上下文模式；</li>
 *   <li>user 消息<b>不写入</b> TLM 历史（系统内部消息，不出现在聊天记录 UI 中）；
 *       assistant 回复同样<b>不写入</b> TLM 历史：LLMCallbackMixin 对 {@link SelfTalkCallback}
 *       跳过 addAssistantHistory（TLM 写入被切断），回复由本 mod 的独立聊天档案承载；</li>
 *   <li>发送 {@link SelfTalkCallback}，回复返回后执行遗忘检查。</li>
 * </ol>
 * 无人设（customSetting 为空且无模型设定文件）的女仆直接跳过，绝不自动生成人设。
 */
public final class MaidSelfTalkService {

    /** "主人在身边"判定半径（格） */
    private static final double OWNER_NEARBY_RANGE = 16.0;

    private MaidSelfTalkService() {
    }

    /**
     * 触发一次自话/欢迎。
     *
     * @param maid          女仆
     * @param welcome       是否为欢迎语（欢迎语视为一次自话，同样受保留条数控制）
     * @param keep          当前态的自言自语保留上下文条数
     * @param broadcastRange 聊天框广播半径（格）
     * @return 同步派发成功或异步流程已受理时 true；前置检查未通过或同步派发失败时 false（调用方可按既有规则重试）
     */
    public static boolean triggerSelfTalk(EntityMaid maid, boolean welcome, int keep, double broadcastRange) {
        return triggerSelfTalk(maid, welcome, keep, broadcastRange, null);
    }

    /**
     * 触发一次自话/欢迎。
     *
     * @param maid           女仆
     * @param welcome        是否为欢迎语（欢迎语视为一次自话，同样受保留条数控制）
     * @param keep           当前态的自言自语保留上下文条数
     * @param broadcastRange 聊天框广播半径（格）
     * @param cachedRecall   互聊链上已完成的首次召回结果；非 null 时检索模式直接复用、不再规划
     *                       （自话与欢迎语不走互聊链，传 null）
     * @return 同步派发成功或异步流程已受理时 true；前置检查未通过或同步派发失败时 false（调用方可按既有规则重试）
     */
    public static boolean triggerSelfTalk(EntityMaid maid, boolean welcome, int keep, double broadcastRange,
                                          HistoryContextSession.CachedRecall cachedRecall) {
        // 总开关关闭：自话、欢迎语与预制复用分流一律不再触发（已进入交付的当前轮不受影响）
        if (!Config.ENABLED.get()) {
            return false;
        }
        // 暂停中的女仆不发起自话或欢迎语；检查位于准备期、预制复用分流与额度消耗之前
        if (!MaidSelfTalkPause.allowsProactive(maid)) {
            return false;
        }
        MaidAIChatManager chatManager = maid.getAiChatManager();
        if (chatManager == null) {
            return false;
        }
        if (!AIConfig.LLM_ENABLED.get()) {
            return false;
        }
        LLMSite site = chatManager.getLLMSite();
        if (site == null || !site.enabled()) {
            return false;
        }
        // 无人设（原版模式按 TLM 口径；四栏模式按四栏内容）→ 跳过，不自动生成人设
        if (!MaidPersonaRuntime.hasUsablePersona(maid)) {
            return false;
        }

        // 自话语言：优先女仆已记录的聊天语言（玩家 chat 过则为客户端语言，保证上下文前缀缓存一致），
        // 否则用配置默认（TLM 官方模型设定多为英文，配置默认 zh_cn 保证中文输出）
        String selfTalkLanguage = SelfTalkContexts.sanitizeLanguage(StringUtils.isBlank(chatManager.chatLanguage)
                ? Config.SELF_TALK_LANGUAGE.get() : chatManager.chatLanguage);

        // 组装与玩家 chat 同构的消息前缀（语言影响设定占位符的替换），并做 tool 消息清洗
        List<LLMMessage> messages = SelfTalkContexts.fetchCleanedMessages(chatManager, selfTalkLanguage, "self-talk");
        if (messages == null) {
            return false;
        }
        int historyCount = messages.size();

        // 互聊窗口手动拼接：让自话能读到最近保留的互聊上下文，但不进 TLM 历史
        SelfTalkState.State chatState = SelfTalkState.get(maid.getId());
        List<LLMMessage> interWindow = new ArrayList<>(chatState.windowInterChatMsgs.size());
        for (SelfTalkState.InterChatWindowEntry entry : chatState.windowInterChatMsgs) {
            interWindow.add(MaidInterChatService.renderWindowMessage(entry));
        }
        for (LLMMessage wm : interWindow) {
            messages.add(wm);
        }
        try {
            HistoryMessagesCheck.checkMessages(messages);
        } catch (Throwable t) {
            MaidSelfTalkMod.LOGGER.warn("HistoryMessagesCheck after inter window failed, self-talk skipped", t);
            return false;
        }

        boolean ownerNearby = isOwnerNearby(maid);
        String prompt = welcome ? SelfTalkPrompts.WELCOME
                : (ownerNearby ? SelfTalkPrompts.SELF_TALK_OWNER_NEARBY : SelfTalkPrompts.SELF_TALK);
        // 拼装顺序：硬编码提示词 + 语言指令 + Tool 策略段(仅 Tool 开启时) + 自定义 Prompt(贴在指令主体后)。
        // 自定义段不得进入 SelfTalkPrompts 常量、也不得出现在格式引导(第 5 条)之前——见 SelfTalkPrompts 类注释红线。
        prompt = prompt + SelfTalkContexts.languageInstruction(selfTalkLanguage)
                + SelfTalkContexts.toolPolicyBlock(maid, selfTalkLanguage, false)
                + SelfTalkContexts.customPromptBlock(maid, selfTalkLanguage);

        // 欢迎语与自话共用同一套历史上下文模式组装（全量/精简/检索对欢迎语同样生效）；
        // 环境采集保留欢迎语原有口径：分类级随机 + TLM 固定上下文，不读三态偏好、不消费感知事件——
        // 通过自定义最终消息渲染器实现，会话的环境快照传 null（检索规划输入对此 null 安全）。
        // 欢迎语快照在触发时一次定格（固定分类行 + 抽中情境 + 逐 key 匹配表），
        // 渲染与预制复用匹配都读这份快照，不再重跑抽样辅助方法
        HistoryContextMode mode = PlayerSettingsStore.getHistoryContextModeForMaid(
                maid.level().getServer(), maid);
        SelfTalkContexts.EnvironmentSnapshot environment = AutomaticDispatchRules.selfTalkEnvironment(welcome,
                () -> SelfTalkContexts.collectEnvironment(maid, selfTalkLanguage));
        SelfTalkContexts.WelcomeEnvironmentSnapshot welcomeEnvironment = welcome
                ? SelfTalkContexts.collectWelcomeEnvironment(maid) : null;
        SelfTalkHistoryAssembler.HistoryLayout layout =
                SelfTalkHistoryAssembler.split(messages, historyCount, interWindow.size());
        boolean toolEnabled = PlayerSettingsStore.isToolCallEnabledForMaid(maid.level().getServer(), maid);
        // 本次会话冻结的人设配置快照：四栏模式固定注入身份、性格，并按需召回背景、爱好
        MaidPersonaConfig personaConfig = MaidPersonaRuntime.configOf(maid);
        // 令牌在会话开始这一刻捕获：检索模式的规划可能耗时很久，若等到正式派发时才取，
        // 清空恰好发生在规划期间就会被漏掉（迟到结果会照常写档案）
        SelfTalkRequestToken token = SelfTalkRequestToken.capture(maid.getId());

        // 近期偷听召回：非欢迎自话每次触发只判定一次；欢迎语不新增该入口（已有有效原文仍按模式携带）。
        // 判定在既有触发条件全部满足、设置冻结之后进行，与预制复用分流独立——命中预制时照常投放且不准备偷听资料
        boolean overheardRecentHit = !welcome
                && maid.getRandom().nextDouble() < Config.OVERHEARD_INJECT_PROBABILITY.get();

        // 预制复用（实验性，默认关闭）：有效开关按玩家默认 + 单只三态判定；
        // 命中即直接投放旧稿（跳过历史检索/人设召回/真实生成），未命中带冻结凭据继续正常生成链
        if (PlayerSettingsStore.isPrebuiltReuseEnabledForMaid(maid.level().getServer(), maid)) {
            String fingerprint = SelfTalkReuseService.fingerprintOf(maid);
            String source = welcome ? SelfTalkReuseStore.SOURCE_WELCOME : SelfTalkReuseStore.SOURCE_SELF_TALK;
            Map<String, String> matchEntries = welcome
                    ? welcomeEnvironment.matchEntries() : environment.injectedEntries();
            SelfTalkReuseStore.PrebuiltEntry reused = SelfTalkReuseService.tryMatch(
                    maid.level().getServer(), maid.getRandom(), source, fingerprint,
                    matchEntries, selfTalkLanguage, maid);
            if (reused != null) {
                return deliverReused(maid, chatManager, site, fingerprint, reused, welcome, keep,
                        broadcastRange, toolEnabled, token, messages);
            }
            SelfTalkReuseService.ArchiveData archiveData = SelfTalkReuseService.archiveData(
                    fingerprint, source, matchEntries, selfTalkLanguage);
            return startGeneration(maid, chatManager, site, selfTalkLanguage, prompt, mode, environment,
                    welcomeEnvironment, layout, cachedRecall, personaConfig, overheardRecentHit,
                    toolEnabled, token, welcome, keep, broadcastRange, archiveData);
        }
        return startGeneration(maid, chatManager, site, selfTalkLanguage, prompt, mode, environment,
                welcomeEnvironment, layout, cachedRecall, personaConfig, overheardRecentHit,
                toolEnabled, token, welcome, keep, broadcastRange, null);
    }

    /**
     * 创建历史上下文会话并启动（复用未命中或功能关闭时的正常生成链；环境/人设/令牌均已冻结）。
     */
    private static boolean startGeneration(EntityMaid maid, MaidAIChatManager chatManager, LLMSite site,
                                           String selfTalkLanguage, String prompt, HistoryContextMode mode,
                                           SelfTalkContexts.EnvironmentSnapshot environment,
                                           SelfTalkContexts.WelcomeEnvironmentSnapshot welcomeEnvironment,
                                           SelfTalkHistoryAssembler.HistoryLayout layout,
                                           HistoryContextSession.CachedRecall cachedRecall,
                                           MaidPersonaConfig personaConfig, boolean overheardRecentHit,
                                           boolean toolEnabled,
                                           SelfTalkRequestToken token, boolean welcome, int keep,
                                           double broadcastRange,
                                           SelfTalkReuseService.ArchiveData archiveData) {
        HistoryContextSession session = new HistoryContextSession(maid, chatManager, site, selfTalkLanguage,
                prompt, mode, environment, layout.systemPrefix(), layout.history(), layout.window(),
                cachedRecall,
                // 自话／欢迎语没有互聊链，人设召回不做链上缓存（传 null 即无缓存）
                null,
                personaConfig,
                overheardRecentHit,
                // 自话／欢迎语没有互聊链，也就不存在链内已登记的本轮资料
                false,
                OverheardRecallSession.Round.empty(),
                welcome ? SelfTalkPrompts.planTriggerWelcome(selfTalkLanguage)
                        : SelfTalkPrompts.planTriggerSelfTalk(selfTalkLanguage),
                token::isValid,
                prepared -> dispatchSelfTalk(maid, chatManager, site, prepared, welcome, keep, broadcastRange,
                        toolEnabled, token, archiveData),
                null,
                // 欢迎语用触发时定格的快照渲染：人设与偷听块接在业务提示词之后、随机情境之前，
                // 不改变原生 <context> 包装与随机情境的既有位置
                welcome ? (p, personaBlock, overheardBlock) -> SelfTalkContexts.renderFrozenWelcomeUserMessage(
                        p, personaBlock, overheardBlock, welcomeEnvironment) : null,
                null);
        // 全量/精简模式同步派发：结果如实上报；检索模式在建索引/规划期间按「已受理」收束，
        // 其后的正式派发（含失败）不再回传本次调用
        return session.start() != HistoryContextSession.StartOutcome.FAILED;
    }

    /**
     * 投放复用命中的旧稿（服务端主线程）：置位 pending、挂等待气泡后按是否需要 TTS 翻译分流——
     * <ul>
     *   <li>预制语音缓存开启时先于翻译分流查找音频：命中缓存音频（自动音频语言与当前严格一致，
     *       人工音频跨语言通用）直接按缓存投放，不翻译、不调用供应商；未查得则携带捕获上下文，
     *       本次投放的真实合成结果按命中条目身份入库；</li>
     *   <li>无需翻译（TTS 关闭／站点不可用／缓存语言与当前一致）：直接走
     *       {@link SelfTalkCallback#deliverReused} 的统一交付链；</li>
     *   <li>需要翻译：翻译会话走静默在途路径（清空/人设变更/状态移除/超时统一取消），
     *       成功且条目仍在库内则只覆写该条目的 TTS 段（淘汰条目绝不复活），
     *       失败则纯文本投放（显示缓存上屏文本，不发错误语言的 TTS，不回退全量生成）。</li>
     * </ul>
     * 复用结果由 archiveData=null 豁免入库，绝不二次入库翻新时间戳。
     */
    private static boolean deliverReused(EntityMaid maid, MaidAIChatManager chatManager, LLMSite site,
                                         String fingerprint, SelfTalkReuseStore.PrebuiltEntry entry,
                                         boolean welcome, int keep, double broadcastRange, boolean toolEnabled,
                                         SelfTalkRequestToken token, List<LLMMessage> messages) {
        SelfTalkState.State state = SelfTalkState.get(maid.getId());
        state.selfTalkPending = true;
        state.selfTalkPendingSinceTick = maid.level().getServer().getTickCount();

        boolean ttsActive = AIConfig.TTS_ENABLED.get() && chatManager.getTTSSite() != null
                && chatManager.getTTSSite().enabled();
        String targetLanguage = chatManager.getTTSLanguage();
        MinecraftServer server = maid.level().getServer();
        // 预制语音缓存查找（世界级开关开启、复用有效、TTS 可用且供应商不被排除时）；
        // 供应商排除与声音键失败都在 lookup 内部静默降级为 null 或捕获上下文
        PrebuiltAudioContext audioContext = null;
        if (ttsActive && PlayerSettingsStore.isPrebuiltAudioEnabled(server)
                && PlayerSettingsStore.isPrebuiltReuseEnabledForMaid(server, maid)) {
            String source = welcome ? SelfTalkReuseStore.SOURCE_WELCOME : SelfTalkReuseStore.SOURCE_SELF_TALK;
            audioContext = PrebuiltAudioStore.lookupForReuse(server, token, fingerprint, source, entry, chatManager);
        }

        SelfTalkCallback callback = new SelfTalkCallback(chatManager, messages, welcome, keep,
                broadcastRange, toolEnabled, token, null, false, audioContext);
        state.currentSelfTalkCallback = callback;

        if (audioContext != null && audioContext.hasHitBytes()) {
            // 缓存命中：按缓存音频直接投放（TTS 入口由 mixin 改播缓存、取消供应商调用）
            callback.deliverReused(new ResponseChat(entry.chatText, audioContext.deliveryTtsText()));
            return true;
        }
        boolean needsTranslation = ttsActive && entry.ttsLanguage != null
                && !entry.ttsLanguage.equals(targetLanguage);
        if (!needsTranslation) {
            callback.deliverReused(new ResponseChat(entry.chatText, entry.ttsText));
            return true;
        }
        // 待译文本必须是缓存的 TTS 段本身：上屏段与语音段允许措辞不同，
        // 且 sourceLanguage 声明的正是 ttsText 的语言（用 chatText 会译错段落并覆盖缓存语音）
        new SelfTalkTtsTranslationSession(maid, chatManager, site, entry.ttsText,
                entry.ttsLanguage, targetLanguage, token::isValid, outcome -> {
            // 交付前重判：令牌、有效开关、请求身份（回调仍是「当前」自话请求）任一失效即静默作废
            SelfTalkState.State st = SelfTalkState.peek(maid.getId());
            boolean stillCurrent = st != null && st.currentSelfTalkCallback == callback;
            if (!token.isValid() || !maid.isAlive() || !stillCurrent
                    || !PlayerSettingsStore.isPrebuiltReuseEnabledForMaid(server, maid)) {
                callback.discardReusedDelivery();
                return;
            }
            if (outcome.ok()) {
                // 只覆写仍在库内的同一条机器条目；条目已被淘汰则仅投放、不回写。
                // 人类条目（custom/）只读：翻译结果只在内存里交付，绝不回写其文件
                if (entry.origin == SelfTalkReuseStore.Origin.MACHINE) {
                    SelfTalkReuseStore.of(server).updateTts(fingerprint, welcome
                                    ? SelfTalkReuseStore.SOURCE_WELCOME : SelfTalkReuseStore.SOURCE_SELF_TALK,
                            entry, outcome.translated(), targetLanguage);
                }
                callback.deliverReused(new ResponseChat(entry.chatText, outcome.translated()));
            } else {
                callback.deliverReusedTextOnly(new ResponseChat(entry.chatText, entry.ttsText));
            }
        }, callback::discardReusedDelivery).start();
        return true;
    }

    /**
     * 派发自话请求（消息列表已按模式组装完毕）。
     * <p>
     * Tool 判定在派发时取（dispatcher 顺延队列是延迟派发的，入队时不判定）。
     * {@code archiveData} 为本次触发冻结的预制复用入库凭据（未启用时 null），
     * 回复验证通过后据此追加一条入库。
     */
    private static boolean dispatchSelfTalk(EntityMaid maid, MaidAIChatManager chatManager, LLMSite site,
                                            HistoryContextSession.PreparedRequest prepared, boolean welcome,
                                            int keep, double broadcastRange, boolean toolEnabled,
                                            SelfTalkRequestToken token,
                                            SelfTalkReuseService.ArchiveData archiveData) {
        // 正式派发前再复核总开关：准备期可能在异步路径里跨过关闭时刻。
        // 关闭时返回失败，不置 pending、不建回调、不发正式生成
        if (!Config.ENABLED.get()) {
            return false;
        }
        // 准备期结束后再复核一次：确认期间开始暂停时同样不正式派发
        if (!MaidSelfTalkPause.allowsProactive(maid)) {
            return false;
        }
        // 入库资格在创建回调之前冻结：FULL 一律不入库；COMPACT／RETRIEVAL 仅本次有实际偷听
        // 新增／重新召回时禁入库；其余沿用原冻结凭据
        SelfTalkReuseService.ArchiveData effectiveArchiveData = archiveData;
        if (prepared.overheardEvent() || prepared.mode() == HistoryContextMode.FULL) {
            effectiveArchiveData = null;
        }
        List<LLMMessage> messages = prepared.messages();
        // 标记进行中（防重入）
        SelfTalkState.State state = SelfTalkState.get(maid.getId());
        state.selfTalkPending = true;
        state.selfTalkPendingSinceTick = maid.level().getServer().getTickCount();

        LLMClient client = site.client();
        SelfTalkCallback callback = null;
        try {
            // 预制语音缓存捕获上下文：凭据齐全且世界开关开启时携带（条目身份待入库结果回填），
            // TTS 关闭或供应商被排除时不携带——前者不会发起合成，后者的音频无法缓存
            PrebuiltAudioContext captureContext = null;
            if (effectiveArchiveData != null
                    && PlayerSettingsStore.isPrebuiltAudioEnabled(maid.level().getServer())) {
                captureContext = PrebuiltAudioContext.forCapture(token, effectiveArchiveData.fingerprint(),
                        effectiveArchiveData.source(), null, null);
            }
            callback = new SelfTalkCallback(chatManager, messages, welcome, keep,
                    broadcastRange, toolEnabled, token, effectiveArchiveData, false, captureContext);
            CallbackMessagesHost host = CallbackMessagesHost.of(callback);
            if (host != null) {
                host.maid_self_talk$setOverheardRequest(prepared.overheardRequest());
            }
            state.currentSelfTalkCallback = callback;
            client.chat(callback);
        } catch (Throwable t) {
            // client.chat 同步阶段可能抛异常（如 site.url 非法导致 URI.create 失败、header 构造异常）：
            // 清掉进行中标记避免该女仆自话永久卡死，绝不向上抛（调用方可能处于实体 tick 路径）
            state.selfTalkPending = false;
            state.selfTalkPendingSinceTick = -1;
            state.currentSelfTalkCallback = null;
            // 父类构造器已创建等待气泡，而请求未发出时 onFailure 不会来收它；
            // 此处（主线程）删掉本请求自己的气泡，欢迎/退避重试不再遗留「思考中」气泡
            if (callback != null) {
                callback.discardWaitingBubble();
            }
            MaidSelfTalkMod.LOGGER.warn("Failed to dispatch self-talk request for maid {}", maid.getId(), t);
            return false;
        }
        return true;
    }

    /**
     * 自话/欢迎回复返回后（服务端主线程）执行：把本次回复并入自话计数窗口并做遗忘检查。
     * <p>
     * 遗忘规则：当前自话窗口（从玩家上一次正常 chat 起）内保留条数触碰上限时，
     * <b>只从有效自话上下文移除</b>窗口内除本次外的全部记录，仅保留本次——
     * 展示档案完全不受影响（旧记录仍可在聊天记录界面里查看）。
     * 玩家发起 chat 时窗口重置（旧自话记录"赦免"，继续留在有效上下文里，计数重新开始）。
     *
     * @param record 本次回复新建的独立记录；为空（无可写档案／已被清空作废）时只复位 pending
     */
    public static void onSelfTalkFinished(EntityMaid maid, SelfTalkCallback callback, AutonomousChatRecord record) {
        SelfTalkState.State state = SelfTalkState.peek(maid.getId());
        if (state != null && state.currentSelfTalkCallback == callback) {
            state.selfTalkPending = false;
            state.selfTalkPendingSinceTick = -1;
            state.currentSelfTalkCallback = null;
        }
        // 自话回复已进独立档案：原始 TLM 玩家历史没变，但“最近一条自话”变了——只做失效标记，
        // 下次检索时来源序列不变即复用，不白白重新分词（见 HistoryRetrievalCache）。
        // 注意：独立记录不进检索库，检索库仍只含玩家对话
        HistoryRetrievalCache.invalidate(maid);
        if (record == null) {
            return;
        }
        // 计数窗口记录的是本次已在有效上下文里的那条记录（按身份，便于精确移除）
        state = SelfTalkState.get(maid.getId());
        state.windowSelfTalkMsgs.add(record);

        int keep = callback.getKeepSelfTalkCount();
        if (state.windowSelfTalkMsgs.size() >= keep && state.windowSelfTalkMsgs.size() > 1) {
            // 从有效自话上下文移除窗口内除本次外的全部记录（仅保留本次）；展示档案不动
            List<AutonomousChatRecord> toRemove = new ArrayList<>(
                    state.windowSelfTalkMsgs.subList(0, state.windowSelfTalkMsgs.size() - 1));
            AutonomousChatHistory archive = AutonomousChatHistoryHost.of(maid);
            if (archive != null) {
                archive.removeFromValidContext(toRemove);
            }
            state.windowSelfTalkMsgs.removeAll(toRemove);
        }
    }

    /**
     * 玩家发起 chat（请求已真实派发）：清空自话/互聊计数窗口（打断连续，计数重新开始），
     * 并重新计时自话与互聊冷却。
     * <p>
     * 内容保留：自话记录已写进独立档案（自动遗忘只影响有效上下文，展示档案不动），
     * 互聊记录已在 normalChat HEAD 注入本次请求的上下文
     * （见 {@link com.maidmod.selftalk.mixin.MaidAIChatManagerMixin}），
     * 这里清空的只是运行时计数窗口，不丢已注入内容、也不动已建立的有效自话。
     */
    public static void onPlayerChatStart(EntityMaid maid, PlayerChatRequest request) {
        SelfTalkState.State state = SelfTalkState.peek(maid.getId());
        if (state == null || state.playerChats != request.owner()
                || !request.dispatchReturned(maid.level().getServer().getTickCount())) {
            return;
        }
        // 即使回调先于派发返回结束，也必须执行一次真实主人派发的窗口与冷却副作用。
        state.windowSelfTalkMsgs.clear();
        state.windowInterChatMsgs.clear();
        // 玩家 chat 会写入新的玩家对话：检索索引可能变化，只做失效标记，下次检索时再比对来源序列
        HistoryRetrievalCache.invalidate(maid);
        resetSelfTalkCooldown(maid, state);
        resetInterChatCooldown(maid, state);
    }

    /**
     * 自话冷却重新计时（区间随机，与正常触发后一致）。
     * 玩家对女仆发起 chat 后调用，避免 chat 结束后立刻触发自话。
     * 区间按当前态取：主人在线用态 1，否则用态 2。
     */
    private static void resetSelfTalkCooldown(EntityMaid maid, SelfTalkState.State state) {
        int minSeconds;
        int maxSeconds;
        if (maid.getOwner() != null) {
            minSeconds = Config.STATE1_MIN_INTERVAL.get();
            maxSeconds = Config.STATE1_MAX_INTERVAL.get();
        } else {
            minSeconds = Config.STATE2_MIN_INTERVAL.get();
            maxSeconds = Config.STATE2_MAX_INTERVAL.get();
        }
        long serverTick = maid.level().getServer().getTickCount();
        state.nextTriggerTick = serverTick + Config.randomIntervalTicks(minSeconds, maxSeconds);
    }

    /** 互聊冷却重新计时（与自话冷却独立，唯一打断来源同为玩家主动 chat） */
    private static void resetInterChatCooldown(EntityMaid maid, SelfTalkState.State state) {
        long serverTick = maid.level().getServer().getTickCount();
        state.nextInterChatTriggerTick = serverTick + Config.randomIntervalTicks(
                Config.INTER_CHAT_MIN_INTERVAL.get(), Config.INTER_CHAT_MAX_INTERVAL.get());
    }

    /** 玩家 chat 结束：只释放本轮登记，不创建状态，也不触碰卸载后重建的新 State。 */
    public static void onPlayerChatEnd(EntityMaid maid, PlayerChatRequest request) {
        SelfTalkState.State state = SelfTalkState.peek(maid.getId());
        if (state == null || state.playerChats != request.owner()) {
            return;
        }
        if (request.release()) {
            HistoryRetrievalCache.invalidate(maid);
        }
    }

    /**
     * 主人是否在身边（在线且在判定半径内）。
     * <p>
     * TLM 的 {@code EntityMaid.getOwner} 在服务端经服务器玩家表取主人，主人换维度后仍会返回同一玩家；
     * 各维度的坐标彼此独立，跨维度直接比距离会把「数字坐标恰好接近」误判成「主人在旁边」。
     * 因此先确认主人与女仆处于同一维度，跨维度一律不算在身边（issue #125）。
     */
    private static boolean isOwnerNearby(EntityMaid maid) {
        var owner = maid.getOwner();
        return owner != null && owner.level() == maid.level()
                && maid.distanceToSqr(owner) <= OWNER_NEARBY_RANGE * OWNER_NEARBY_RANGE;
    }

    /**
     * 手动清空记忆（{@code clearAllChatMemory}）后的服务端收尾：作废本 mod 在途请求
     * （服务端主线程调用）。
     * <p>
     * 做法是推进清空世代（见 {@link SelfTalkRequestToken}），令清空前捕获的一切令牌失效：
     * <ul>
     *   <li>本女仆在途的自话／欢迎语：迟到结果不写档案、不进有效上下文、不发事件、不广播，
     *       pending 复位也按回调归属校验，不会清掉清空之后新请求的状态；</li>
     *   <li>本女仆在途的互聊请求：作废会话与已派发的正式回调，并作废本女仆所在链——
     *       与主人插话同语义（目标禁言 + 链终止），确保另一侧的旧链不能重新向被清空女仆投递消息。</li>
     * </ul>
     * 只处理本 mod 的请求，不扩展为全面重写 TLM 普通玩家请求的取消机制。
     */
    public static void invalidateRequestsOnClear(EntityMaid maid) {
        SelfTalkState.State state = SelfTalkState.get(maid.getId());
        // 推进状态自身的世代计数器（本状态条目上的在途令牌据此失效，见 SelfTalkRequestToken）
        state.clearGeneration.advance();
        // 清空后旧窗口/计数一律不保留：它们引用的是已被隐藏的旧记录
        state.windowSelfTalkMsgs.clear();
        state.windowInterChatMsgs.clear();
        state.currentSelfTalkCallback = null;
        // 在途规划一并真正取消（含玩家聊天推迟中的输入）：迟到规划结果不得再导出正式消息。
        // 在此之后，被推迟的玩家输入即使恢复也会因清空令牌失效而放弃，不会发出请求
        state.cancelAllPlans();
        // 互聊：走主人插话同一套收尾（禁言 + 中断链 + 丢弃顺延），另一侧不会再把消息投递进来
        InterChatChain chain = InterChatChain.activeFor(maid);
        if (chain != null) {
            long chainId = chain.id();
            chain.interruptByOwnerChat(maid);
            SelfTalkDispatcher.dropQueuedForChain(maid, chainId);
            InterChatRequest request = chain.requestOf(maid);
            if (request != null) {
                request.cancel();
            }
            InterChatChain.release(chain);
        } else {
            InterChatRequest leftover = state.currentInterChatRequest;
            if (leftover != null) {
                SelfTalkDispatcher.dropQueuedForChain(maid, leftover.chainId());
                leftover.cancel();
            }
        }
        // 牌面（pending）随作废的请求一并复位：作废回调不会再走正常终态回来清它
        state.selfTalkPending = false;
        state.selfTalkPendingSinceTick = -1;
        state.interChatPending = false;
        state.interChatPendingSinceTick = -1;
    }
}
