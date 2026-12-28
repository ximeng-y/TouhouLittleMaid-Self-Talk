package com.maidmod.selftalk.client;

import com.maidmod.selftalk.ServerSetting;
import com.maidmod.selftalk.ServerSettingsService;
import com.maidmod.selftalk.network.SelfTalkPackets;
import com.maidmod.selftalk.network.ServerSettingsRequestMessage;
import com.maidmod.selftalk.network.ServerSettingsResponseMessage;
import com.maidmod.selftalk.network.ServerSettingsSetMessage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 服务器设置页：7 个分类、49 项，跨分类共用同一份草稿与一次保存。
 * <p>
 * 本面板由 {@link SelfTalkPlayerSettingsScreen} 持有并逐层转发事件，不直接使用 Screen 子控件。
 * 会话模型：进入服务器页换新 sessionId 与递增 seq；回包只接受当前会话、正在等待的最新 seq 且一次消费；
 * 进入后只在首包、保存回包和超时重查时刷新，不周期轮询覆盖跨分类编辑。
 */
@OnlyIn(Dist.CLIENT)
public final class ServerSettingsPanel {

    /** 等待超时阈值（client tick） */
    private static final int TIMEOUT_TICKS = 40;

    enum ServerCategory {
        GENERAL("general", SetupUi.Icon.OPTIONS, "config.maid_self_talk.screen.server_settings.title.general", new Group[]{
                new Group("common", "config.maid_self_talk.screen.server_settings.group.common", new int[]{0, 1, 2, 3}),
                new Group("language", "config.maid_self_talk.screen.server_settings.group.language", new int[]{20})
        }),
        SELF_CHAT("self", SetupUi.Icon.CHAT, "config.maid_self_talk.screen.server_settings.title.self", new Group[]{
                new Group("state1", "config.maid_self_talk.screen.server_settings.group.state1", new int[]{4, 5, 6, 7, 8}),
                new Group("state2", "config.maid_self_talk.screen.server_settings.group.state2", new int[]{9, 10, 11, 12, 13}),
                new Group("welcome", "config.maid_self_talk.screen.server_settings.group.welcome", new int[]{14, 15})
        }),
        INTER_CHAT("inter", SetupUi.Icon.PAIR, "config.maid_self_talk.screen.server_settings.title.inter", new Group[]{
                new Group("inter_chat", "config.maid_self_talk.screen.server_settings.group.inter", new int[]{21, 22, 23, 24, 25, 26, 27, 28, 29})
        }),
        ENVIRONMENT("environment", SetupUi.Icon.WORLD, "config.maid_self_talk.screen.server_settings.title.environment", new Group[]{
                new Group("event", "config.maid_self_talk.screen.server_settings.group.event", new int[]{30, 31, 32, 33, 34, 35}),
                new Group("identity", "config.maid_self_talk.screen.server_settings.group.identity", new int[]{39, 40})
        }),
        OVERHEARD("overheard", SetupUi.Icon.BUBBLE, "config.maid_self_talk.screen.server_settings.title.overheard", new Group[]{
                new Group("overheard_chat", "config.maid_self_talk.screen.server_settings.group.overheard", new int[]{41, 42, 43, 44})
        }),
        FREQUENCY("frequency", SetupUi.Icon.CLOCK, "config.maid_self_talk.screen.server_settings.title.frequency", new Group[]{
                new Group("rate_limit", "config.maid_self_talk.screen.server_settings.group.rate_limit", new int[]{16, 17, 18, 19}),
                new Group("chat_history", "config.maid_self_talk.screen.server_settings.group.chat_history", new int[]{36})
        }),
        PREBUILT("prebuilt", SetupUi.Icon.CHEST, "config.maid_self_talk.screen.server_settings.title.prebuilt", new Group[]{
                new Group("prebuilt_reuse", "config.maid_self_talk.screen.server_settings.group.prebuilt_reuse", new int[]{37, 38}),
                new Group("world", "config.maid_self_talk.screen.server_settings.group.world", new int[]{45, 46, 47, 48})
        });

        final String key;
        final SetupUi.Icon icon;
        final String titleKey;
        final Group[] groups;

        ServerCategory(String key, SetupUi.Icon icon, String titleKey, Group[] groups) {
            this.key = key;
            this.icon = icon;
            this.titleKey = titleKey;
            this.groups = groups;
        }
    }

    record Group(String key, String titleKey, int[] ids) {
    }

    private static final String PREFIX = "config.maid_self_talk.screen.server_settings.";

    private final Font font;
    final ServerSettingsDraft draft = new ServerSettingsDraft();

    // ===== 会话状态 =====
    private boolean sessionOpen;
    private UUID sessionId;
    private long seq;
    private long latestIssuedSeq;
    private boolean awaitingResponse;
    private boolean pendingSet;
    /** Set 超时后改发的权威查询（不重发 Set） */
    private boolean reconcileOnly;
    private int ticksSinceIssue;
    /** 补查仍超时：提示尚未确认保存结果，允许明确关闭 */
    private boolean saveUnconfirmed;
    /** 保存成功且需要离开页面时执行的回调（超时或失败时取消） */
    private Runnable pendingLeaveAction;

    // ===== 提示状态 =====
    private boolean alertSaved;
    /** 一次性通知（无权限变化/对账未确认等） */
    private Component noticeMessage;
    private int noticeTone = SetupUi.C_GOLD;
    /** 保存失败类型提示 */
    private Component failureNotice;

    // ===== 当前分类与布局 =====
    private ServerCategory category = ServerCategory.GENERAL;
    private int viewX;
    private int viewY;
    private int viewW;
    private int viewH;
    private int contentX;
    private int contentW;
    private int contentHeight;
    private int scrollOffset;
    private int maxScroll;
    private int trackX;
    private int trackW = 6;
    private boolean draggingThumb;
    private int dragGrabOffset;

    private final List<Block> blocks = new ArrayList<>();
    private final Map<Integer, RowLayout> rows = new LinkedHashMap<>();

    // ===== 输入与焦点 =====
    private String focusedKey;
    private final SettingsInputBox[] boxes = new SettingsInputBox[ServerSetting.COUNT];
    /** ID 0 是布尔开关没有输入框，不能用 boxes[0] 判断是否已创建 */
    private boolean boxesReady;
    private boolean suppressBoxEdit;
    private int draggingSliderId = -1;
    private double sliderDragGrabX;
    private double sliderDragPressX;
    /** 按住手柄时记录原始草稿；点轨道跳转时不记录 */
    private String sliderDragOriginalRaw;

    private static final int ROW_BASE_HEIGHT = 30;
    private static final int CTRL_HEIGHT = 20;
    private static final int RESET_SIZE = 20;
    private static final int SCROLL_STEP = 48;
    private static final int SLIDER_THUMB_WIDTH = 6;

    public ServerSettingsPanel(Font font) {
        this.font = font;
    }

    // ===== 会话入口 =====

    boolean isCategoryKey(String categoryKey) {
        for (ServerCategory c : ServerCategory.values()) {
            if (c.key.equals(categoryKey)) {
                return true;
            }
        }
        return false;
    }

    void setCategory(ServerCategory category) {
        if (category == null || category == this.category) {
            return;
        }
        clearFocus();
        this.category = category;
        this.scrollOffset = 0;
        this.draggingThumb = false;
    }

    ServerCategory category() {
        return category;
    }

    static ServerCategory categoryByKey(String key) {
        for (ServerCategory c : ServerCategory.values()) {
            if (c.key.equals(key)) {
                return c;
            }
        }
        return ServerCategory.GENERAL;
    }

    /** 进入服务器页：换新会话并查询；旧会话回包作废 */
    void open() {
        this.sessionOpen = true;
        this.sessionId = UUID.randomUUID();
        this.seq = 0;
        this.latestIssuedSeq = 0;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.reconcileOnly = false;
        this.ticksSinceIssue = 0;
        this.saveUnconfirmed = false;
        this.pendingLeaveAction = null;
        this.alertSaved = false;
        this.noticeMessage = null;
        this.failureNotice = null;
        this.scrollOffset = 0;
        this.draggingThumb = false;
        clearSliderDrag();
        this.focusedKey = null;
        // 全新草稿：清空上一会话
        resetDraftFields();
        clearAllBoxes();
        sendRequest(true);
    }

    /** 离开服务器页：结束会话，旧回包一律忽略；不撤销已发出的 Set */
    void close() {
        this.sessionOpen = false;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.reconcileOnly = false;
        this.pendingLeaveAction = null;
        this.draggingThumb = false;
        clearSliderDrag();
        clearFocus();
    }

    boolean isOpen() {
        return sessionOpen;
    }

    private void resetDraftFields() {
        draft.canEdit = false;
        draft.hasSnapshot = false;
        draft.registeredPauseTools = false;
        draft.registeredIdentityContext = false;
        draft.registeredIdentityTool = false;
        draft.lastSentTargets = Map.of();
        draft.rebuildFromBaseline();
        for (ServerSetting setting : ServerSetting.values()) {
            int id = setting.id();
            draft.baseline[id] = setting.defaultValue();
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                draft.boolDraft[id] = (Boolean) draft.baseline[id];
            } else {
                draft.raw[id] = ServerSettingsDraft.formatDisplayValue(setting, draft.baseline[id]);
            }
        }
    }

    private void clearAllBoxes() {
        if (!boxesReady) {
            return;
        }
        suppressBoxEdit = true;
        for (ServerSetting setting : ServerSetting.values()) {
            EditBox box = boxes[setting.id()];
            if (box != null) {
                box.setValue("");
                box.setFocused(false);
            }
        }
        suppressBoxEdit = false;
    }

    private void sendRequest(boolean newSeq) {
        if (newSeq) {
            this.seq++;
            this.latestIssuedSeq = this.seq;
        }
        this.awaitingResponse = true;
        this.pendingSet = false;
        this.ticksSinceIssue = 0;
        if (Minecraft.getInstance().getConnection() != null && sessionId != null) {
            SelfTalkPackets.CHANNEL.sendToServer(new ServerSettingsRequestMessage(sessionId, latestIssuedSeq));
        }
    }

    // ===== 回包 =====

    /**
     * 处理服务器设置回包；由 Screen 转发。只接受当前会话正在等待的最新 seq，一次消费。
     */
    boolean isCurrentResponse(ServerSettingsResponseMessage msg) {
        return sessionOpen && sessionId != null && msg != null && msg.isValid()
                && sessionId.equals(msg.getSessionId()) && awaitingResponse
                && msg.getSeq() == latestIssuedSeq;
    }

    void applyResponse(ServerSettingsResponseMessage msg) {
        if (!isCurrentResponse(msg)) {
            return;
        }
        if (pendingSet) {
            awaitingResponse = false;
            pendingSet = false;
            handleSaveResponse(msg);
            return;
        }
        if (reconcileOnly) {
            awaitingResponse = false;
            reconcileOnly = false;
            handleReconcileResponse(msg);
            return;
        }
        awaitingResponse = false;
        draft.loadSnapshot(snapshotOf(msg), ServerSettingsDraft.ApplyMode.REBUILD);
        clearFocus();
    }

    private ServerSettingsDraft.Snapshot snapshotOf(ServerSettingsResponseMessage msg) {
        Object[] values = new Object[ServerSetting.COUNT];
        for (int i = 0; i < ServerSetting.COUNT; i++) {
            values[i] = msg.getValue(i);
        }
        return new ServerSettingsDraft.Snapshot(msg.isCanEdit(), msg.isRegisteredPauseTools(),
                msg.isRegisteredIdentityContext(), msg.isRegisteredIdentityTool(), values);
    }

    private void handleSaveResponse(ServerSettingsResponseMessage msg) {
        ServerSettingsDraft.Snapshot snapshot = snapshotOf(msg);
        int result = msg.getResult();
        switch (result) {
            case ServerSettingsService.RESULT_OK_SAVE -> {
                draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.REBUILD);
                clearStatusMessages();
                alertSaved = true;
                saveUnconfirmed = false;
                Runnable leave = pendingLeaveAction;
                pendingLeaveAction = null;
                clearFocus();
                if (leave != null) {
                    leave.run();
                }
            }
            case ServerSettingsService.RESULT_NO_PERMISSION -> {
                draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.REBUILD);
                pendingLeaveAction = null;
                clearStatusMessages();
                noticeMessage = Component.translatable(PREFIX + "status.permission_changed");
                noticeTone = SetupUi.C_GOLD;
                clearFocus();
            }
            case ServerSettingsService.RESULT_VALIDATION_FAILED -> {
                draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.PRESERVE_FAILED);
                pendingLeaveAction = null;
                clearStatusMessages();
                failureNotice = Component.translatable(PREFIX + "status.validation_failed");
            }
            case ServerSettingsService.RESULT_SAVE_FAILED -> {
                draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.PRESERVE_FAILED);
                pendingLeaveAction = null;
                clearStatusMessages();
                failureNotice = Component.translatable(PREFIX + "status.save_failed");
            }
            default -> {
                draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.PRESERVE_FAILED);
                pendingLeaveAction = null;
                clearStatusMessages();
                failureNotice = Component.translatable(PREFIX + "status.save_failed");
            }
        }
    }

    private void handleReconcileResponse(ServerSettingsResponseMessage msg) {
        ServerSettingsDraft.Snapshot snapshot = snapshotOf(msg);
        Map<Integer, Object> targets = draft.lastSentTargets;
        Object[] authoritative = snapshot.values();
        if (draft.allTargetsMatch(targets, authoritative)) {
            draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.REBUILD);
            clearStatusMessages();
            alertSaved = true;
            saveUnconfirmed = false;
            clearFocus();
        } else {
            draft.loadSnapshot(snapshot, ServerSettingsDraft.ApplyMode.PRESERVE_FAILED);
            alertSaved = false;
            failureNotice = null;
            noticeMessage = Component.translatable(PREFIX + "status.unconfirmed");
            noticeTone = SetupUi.C_GOLD;
            // 查询结果不吻合：保留差异并允许修正，取消自动离开（已在超时点取消）
        }
    }

    // ===== 保存与放弃 =====

    boolean canUndo() {
        return sessionOpen && draft.hasSnapshot && draft.canEdit && draft.isDirty()
                && !awaitingResponse && !saveUnconfirmed;
    }

    boolean canApply() {
        return sessionOpen && draft.canSaveDraft() && !awaitingResponse && !saveUnconfirmed;
    }

    void undoChanges() {
        if (!canUndo()) {
            return;
        }
        draft.rebuildFromBaseline();
        clearStatusMessages();
        syncBoxFocus();
    }

    void discardForLeave() {
        draft.rebuildFromBaseline();
        clearStatusMessages();
        clearFocus();
    }

    boolean isAwaiting() {
        return awaitingResponse;
    }

    /** 已提交通知保存，或保存超时后的补查仍在等待：期间禁止离开页面 */
    boolean isSaveInFlight() {
        return pendingSet || reconcileOnly;
    }

    boolean isSaveUnconfirmed() {
        return saveUnconfirmed;
    }

    boolean hasSnapshot() {
        return draft.hasSnapshot;
    }

    boolean canEditNow() {
        return sessionOpen && draft.hasSnapshot && draft.canEdit && !awaitingResponse && !saveUnconfirmed;
    }

    boolean isDirtyForLeave() {
        return draft.hasSnapshot && draft.isDirty();
    }

    boolean hasErrors() {
        return draft.hasErrors();
    }

    /** 开始保存；onSuccessLeave 非空时保存成功后执行（保存超时或失败会取消） */
    boolean beginSave(Runnable onSuccessLeave) {
        if (!canApply()) {
            return false;
        }
        Map<Integer, Object> targets = draft.buildTargets();
        if (targets.isEmpty()) {
            if (onSuccessLeave != null) {
                onSuccessLeave.run();
            }
            return true;
        }
        draft.lastSentTargets = new LinkedHashMap<>(targets);
        pendingLeaveAction = onSuccessLeave;
        pendingSet = true;
        reconcileOnly = false;
        awaitingResponse = true;
        ticksSinceIssue = 0;
        seq++;
        latestIssuedSeq = seq;
        clearStatusMessages();
        clearFocus();
        if (Minecraft.getInstance().getConnection() != null && sessionId != null) {
            SelfTalkPackets.CHANNEL.sendToServer(new ServerSettingsSetMessage(sessionId, latestIssuedSeq, targets));
        }
        return true;
    }

    void cancelPendingLeaveIntent() {
        pendingLeaveAction = null;
    }

    private void clearStatusMessages() {
        alertSaved = false;
        noticeMessage = null;
        failureNotice = null;
    }

    private void onDraftEdited() {
        clearStatusMessages();
        syncBoxFocus();
    }

    // ===== tick 与布局 =====

    void tick() {
        for (ServerSetting setting : ServerSetting.values()) {
            EditBox box = boxes[setting.id()];
            if (box != null) {
                box.tick();
            }
        }
        if (!sessionOpen || !awaitingResponse) {
            return;
        }
        ticksSinceIssue++;
        if (pendingSet) {
            if (ticksSinceIssue > TIMEOUT_TICKS) {
                // Set 超过 40 tick 未确认：取消自动离开，改用新 seq 查询，保留已发目标不重发 Set
                pendingSet = false;
                reconcileOnly = true;
                pendingLeaveAction = null;
                seq++;
                latestIssuedSeq = seq;
                ticksSinceIssue = 0;
                if (Minecraft.getInstance().getConnection() != null && sessionId != null) {
                    SelfTalkPackets.CHANNEL.sendToServer(
                            new ServerSettingsRequestMessage(sessionId, latestIssuedSeq));
                }
            }
        } else if (reconcileOnly) {
            if (ticksSinceIssue >= TIMEOUT_TICKS) {
                awaitingResponse = false;
                reconcileOnly = false;
                ticksSinceIssue = 0;
                saveUnconfirmed = true;
                pendingLeaveAction = null;
                clearFocus();
            }
        } else {
            // 首次/普通查询满 40 tick 未回：同序号重查
            if (ticksSinceIssue >= TIMEOUT_TICKS) {
                ticksSinceIssue = 0;
                if (Minecraft.getInstance().getConnection() != null && sessionId != null) {
                    SelfTalkPackets.CHANNEL.sendToServer(
                            new ServerSettingsRequestMessage(sessionId, latestIssuedSeq));
                }
            }
        }
    }

    void layout(int x, int y, int width, int height) {
        this.viewX = x;
        this.viewY = y;
        this.viewW = Math.max(60, width);
        this.viewH = Math.max(40, height);
        this.trackX = x + viewW - 8;
        this.contentX = x + 2;
        this.contentW = Math.max(40, trackX - 4 - contentX);
        ensureLayout();
    }

    /**
     * 依据当前尺寸、分类与草稿重建内容块；每次调用重新布局并设置输入框位置。
     */
    private void ensureLayout() {
        ensureBoxes();
        blocks.clear();
        rows.clear();
        int y = 0;
        boolean multiGroup = category.groups.length > 1;
        for (Group group : category.groups) {
            if (multiGroup) {
                Component heading = Component.translatable(group.titleKey);
                int headingH = font.lineHeight + 12;
                Block b = new Block();
                b.kind = BlockKind.HEADING;
                b.contentY = y;
                b.height = headingH;
                b.text = heading;
                blocks.add(b);
                y += headingH;
            }
            for (int id : group.ids) {
                ServerSetting setting = ServerSetting.byId(id);
                if (setting == null) {
                    continue;
                }
                RowLayout row = buildRow(setting, y);
                rows.put(id, row);
                Block b = new Block();
                b.kind = BlockKind.SETTING;
                b.contentY = y;
                b.height = row.height;
                b.row = row;
                blocks.add(b);
                y += row.height;
            }
            // 组内说明
            addGroupNotes(group, y, blocks);
            y += groupNoteHeight(group);
        }
        if (category == ServerCategory.OVERHEARD && !draft.boolDraft[ServerSetting.ENABLED.id()]) {
            String note = Component.translatable(PREFIX + "note.overheard_enabled_off").getString();
            y += addNoteBlock(blocks, y, note);
        }
        this.contentHeight = y + 4;
        this.maxScroll = Math.max(0, contentHeight - viewH);
        this.scrollOffset = clampScroll(scrollOffset);
        syncBoxPositions();
        syncBoxesFromDraft();
        syncBoxFocus();
    }

    private int groupNoteHeight(Group group) {
        if (group.key.equals("identity")) {
            return SetupUi.wrappedHeight(font,
                    Component.translatable(PREFIX + "note.identity_restart").getString(), contentW) + 6;
        }
        return 0;
    }

    private void addGroupNotes(Group group, int y, List<Block> out) {
        if (group.key.equals("identity")) {
            Component note = Component.translatable(PREFIX + "note.identity_restart");
            Block b = new Block();
            b.kind = BlockKind.NOTE;
            b.contentY = y + 2;
            b.text = note;
            b.color = SetupUi.C_GOLD;
            b.height = SetupUi.wrappedHeight(font, note.getString(), contentW);
            out.add(b);
        }
    }

    private int addNoteBlock(List<Block> out, int y, String text) {
        Block b = new Block();
        b.kind = BlockKind.NOTE;
        b.contentY = y + 2;
        b.text = Component.literal(text);
        b.color = SetupUi.C_GOLD;
        b.height = SetupUi.wrappedHeight(font, text, contentW);
        out.add(b);
        return b.height + 5;
    }

    private RowLayout buildRow(ServerSetting setting, int top) {
        RowLayout row = new RowLayout();
        row.setting = setting;
        row.top = top;
        boolean checkbox = setting.control() == ServerSetting.Control.CHECKBOX;
        row.checkboxStyle = checkbox;

        String name = Component.translatable(PREFIX + "setting." + setting.key() + ".name").getString();
        row.nameText = name;
        Component errorComp = draft.errorFor(setting);
        row.errorText = errorComp == null ? null : errorComp.getString();
        Component langWarning = setting == ServerSetting.SELF_TALK_LANGUAGE ? draft.languageFormatWarning() : null;
        row.languageWarningText = langWarning == null ? null : langWarning.getString();

        int resetX = contentX + contentW - RESET_SIZE;
        row.resetX = resetX;
        int gap = 6;

        if (checkbox) {
            row.baseHeight = 26;
            row.checkboxX = contentX;
            row.checkboxY = top + (26 - 11) / 2;
            row.labelY = row.checkboxY + 1;
            int labelMaxW = Math.max(20, resetX - gap - (contentX + 11 + 4));
            row.nameTruncated = font.width(name) > labelMaxW;
            row.nameDisplay = SetupUi.ellipsize(font, name, labelMaxW);
            row.nameTextWidth = font.width(row.nameDisplay);
            row.nameHitLeft = contentX;
            row.nameHitRight = contentX + 11 + 4 + row.nameTextWidth;
            row.resetY = top + (26 - RESET_SIZE) / 2;
        } else {
            row.baseHeight = ROW_BASE_HEIGHT;
            int controlW = Math.max(110, Math.min(220, (int) Math.round(contentW * 0.36)));
            if (controlW > contentW - 70) {
                controlW = Math.max(70, contentW - 70);
            }
            int ctrlX = resetX - gap - controlW;
            row.ctrlX = ctrlX;
            row.ctrlY = top + (ROW_BASE_HEIGHT - CTRL_HEIGHT) / 2;
            row.ctrlW = controlW;
            row.ctrlH = CTRL_HEIGHT;
            row.resetY = top + (ROW_BASE_HEIGHT - RESET_SIZE) / 2;
            row.nameX = contentX;
            int nameMaxW = Math.max(20, ctrlX - gap - contentX);
            row.nameMaxW = nameMaxW;

            String suffix = "";
            if (setting.restartRequired()) {
                suffix = Component.translatable(PREFIX + "restart_inline").getString();
            } else if (setting == ServerSetting.WELCOME_WINDOW_TICKS) {
                Object ticks = draft.parseText(setting, draft.raw[setting.id()]);
                if (ticks != null) {
                    suffix = Component.translatable(PREFIX + "wait_seconds",
                            ServerSettingsDraft.formatDecimal(((Number) ticks).doubleValue() / 20.0D)).getString();
                }
            }
            row.suffix = suffix;
            int suffixW = suffix.isEmpty() ? 0 : font.width(suffix);
            int nameAvail = Math.max(20, nameMaxW - (suffixW > 0 ? suffixW + 4 : 0));
            row.nameTruncated = font.width(name) > nameAvail;
            row.nameDisplay = SetupUi.ellipsize(font, name, nameAvail);
            int drawnNameW = font.width(row.nameDisplay);
            row.nameY = row.ctrlY + (CTRL_HEIGHT - font.lineHeight) / 2;
            row.nameHitLeft = contentX;
            row.nameHitRight = contentX + drawnNameW + (suffixW > 0 ? 4 + suffixW : 0);

            if (setting.type() != ServerSetting.Type.BOOLEAN) {
                int unitW = unitWidth(setting);
                int innerGap = 4;
                if (setting.control() == ServerSetting.Control.SLIDER) {
                    int inputW = Math.min(54, Math.max(34, ctrlX == 0 ? 50 : controlW / 3));
                    int sliderW = controlW - inputW - unitW - innerGap - (unitW > 0 ? innerGap : 0);
                    if (sliderW < 22) {
                        inputW = Math.max(30, controlW / 3);
                        sliderW = Math.max(14, controlW - inputW - unitW - innerGap - (unitW > 0 ? innerGap : 0));
                    }
                    row.sliderX = ctrlX;
                    row.sliderY = row.ctrlY + 2;
                    row.sliderW = sliderW;
                    row.sliderH = 16;
                    row.inputX = row.sliderX + sliderW + innerGap;
                    row.inputY = row.ctrlY;
                    row.inputW = inputW;
                    row.inputH = CTRL_HEIGHT;
                    row.unitX = row.inputX + inputW + (unitW > 0 ? 3 : 0);
                } else {
                    row.sliderW = 0;
                    row.inputX = ctrlX;
                    row.inputY = row.ctrlY;
                    row.inputW = Math.max(20, controlW - unitW - (unitW > 0 ? innerGap : 0));
                    row.inputH = CTRL_HEIGHT;
                    row.unitX = row.inputX + row.inputW + (unitW > 0 ? innerGap : 0);
                }
                row.inputTextBoxX = row.inputX + 2;
                // 无边框输入框从自身 Y 起绘制文字，此处按框高与字体行高计算垂直居中位置
                row.inputTextBoxY = row.inputY + (CTRL_HEIGHT - font.lineHeight) / 2;
                row.inputTextBoxW = Math.max(10, row.inputW - 4);
            }
        }

        int bottom = top + row.baseHeight;
        int extra = 0;
        if (row.errorText != null) {
            row.errorY = bottom + 2;
            bottom += 2 + font.lineHeight;
            extra += 2 + font.lineHeight;
        }
        if (row.languageWarningText != null) {
            row.languageWarningY = bottom + 2;
            bottom += 2 + font.lineHeight;
            extra += 2 + font.lineHeight;
        }
        if (setting == ServerSetting.CHAT_HISTORY_MAX_STORED) {
            String warning = Component.translatable(PREFIX + "setting.CHAT_HISTORY_MAX_STORED.warning_visible")
                    .getString();
            List<String> lines = SetupUi.wrapText(font, warning, contentW);
            row.warningLines = lines;
            row.warningY = bottom + 2;
            int wh = lines.size() * font.lineHeight;
            bottom += 2 + wh;
            extra += 2 + wh;
        }
        row.height = row.baseHeight + extra;
        // 统一转换为相对行顶的偏移，便于滚动/裁剪与输入框同步
        row.nameY -= top;
        row.checkboxY -= top;
        row.labelY -= top;
        row.ctrlY -= top;
        row.sliderY -= top;
        row.inputY -= top;
        row.inputTextBoxY -= top;
        row.resetY -= top;
        if (row.errorText != null) {
            row.errorY -= top;
        }
        if (row.languageWarningText != null) {
            row.languageWarningY -= top;
        }
        if (row.warningLines != null) {
            row.warningY -= top;
        }
        return row;
    }

    private int unitWidth(ServerSetting setting) {
        String unit = unitText(setting);
        return unit.isEmpty() ? 0 : font.width(unit);
    }

    private String unitText(ServerSetting setting) {
        if (setting.percent()) {
            return "%";
        }
        if (setting.type() == ServerSetting.Type.STRING || setting.type() == ServerSetting.Type.BOOLEAN) {
            return "";
        }
        return Component.translatable(PREFIX + "setting." + setting.key() + ".unit").getString();
    }

    private void ensureBoxes() {
        if (boxesReady) {
            return;
        }
        for (ServerSetting setting : ServerSetting.values()) {
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                continue;
            }
            int id = setting.id();
            SettingsInputBox box = new SettingsInputBox(font);
            box.setBordered(false);
            box.setMaxLength(setting.type() == ServerSetting.Type.STRING
                    ? ServerSetting.MAX_TEXT_LENGTH : 16);
            box.setTextColor(0xFFFFFFFF);
            box.setTextColorUneditable(0xFF9999AD);
            box.setResponder(text -> {
                if (syncBoxTextToDraft(id)) {
                    onDraftEdited();
                }
            });
            boxes[id] = box;
        }
        boxesReady = true;
    }

    private void syncBoxPositions() {
        ensureBoxes();
        for (ServerSetting setting : ServerSetting.values()) {
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                continue;
            }
            SettingsInputBox box = boxes[setting.id()];
            RowLayout row = rows.get(setting.id());
            if (row == null) {
                box.setVisible(false);
                box.setY(-1000);
            } else {
                box.setVisible(true);
                placeInputBox(box, row, screenY(row));
                boolean editable = canEditNow();
                box.setEditable(editable);
                boolean error = row.errorText != null;
                box.setTextColor(error ? 0xFFFFABA9 : 0xFFFFFFFF);
            }
        }
    }

    /** 定位输入框：文字绘制位置垂直居中，鼠标命中范围保持输入框内缩区域 */
    private void placeInputBox(SettingsInputBox box, RowLayout row, int rowTop) {
        int inputY = rowTop + row.inputY;
        boolean widthChanged = box.getWidth() != row.inputTextBoxW;
        box.setX(row.inputTextBoxX);
        box.setY(rowTop + row.inputTextBoxY);
        box.setWidth(row.inputTextBoxW);
        box.setHitBounds(inputY + 2, row.inputH - 4);
        if (widthChanged && !box.isFocused()) {
            normalizeBoxViewStart(box);
        }
    }

    /** 未聚焦控件将光标与选区归到文本开头，重算横向显示起点 */
    private void normalizeBoxViewStart(EditBox box) {
        boolean previousSuppress = suppressBoxEdit;
        suppressBoxEdit = true;
        box.setCursorPosition(0);
        box.setHighlightPos(0);
        suppressBoxEdit = previousSuppress;
    }

    private void syncBoxFocus() {
        if (!boxesReady) {
            return;
        }
        for (ServerSetting setting : ServerSetting.values()) {
            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                continue;
            }
            EditBox box = boxes[setting.id()];
            boolean focused = focusedKey != null && focusedKey.equals(fieldKey(setting.id()))
                    && canEditNow();
            if (box.isFocused() != focused) {
                box.setFocused(focused);
            }
        }
    }

    private void syncBoxesFromDraft() {
        ensureBoxes();
        for (Integer id : rows.keySet()) {
            ServerSetting setting = ServerSetting.byId(id);
            if (setting == null || setting.type() == ServerSetting.Type.BOOLEAN) {
                continue;
            }
            syncBoxFromDraft(id);
        }
    }

    private void syncBoxFromDraft(int id) {
        EditBox box = boxes[id];
        if (box == null) {
            return;
        }
        ServerSetting setting = ServerSetting.byId(id);
        if (setting == null || setting.type() == ServerSetting.Type.BOOLEAN) {
            return;
        }
        String value = draft.raw[id] == null ? "" : draft.raw[id];
        if (box.getValue().equals(value)) {
            // 同值不回填、不改容量，也不动编辑中的光标与选区
            return;
        }
        boolean previousSuppress = suppressBoxEdit;
        suppressBoxEdit = true;
        if (setting.type() == ServerSetting.Type.DOUBLE) {
            box.setMaxLength(Math.max(16, value.length()));
        }
        box.setValue(value);
        if (!box.isFocused()) {
            box.setCursorPosition(0);
            box.setHighlightPos(0);
        }
        suppressBoxEdit = previousSuppress;
    }

    private int screenY(RowLayout row) {
        return viewY + row.top - scrollOffset;
    }

    private int clampScroll(int value) {
        return Math.max(0, Math.min(value, maxScroll));
    }

    // ===== 分类/字段信息 =====

    Component title() {
        return Component.translatable(category.titleKey);
    }

    Component subtitle() {
        if (!draft.hasSnapshot) {
            return Component.translatable(PREFIX + "subtitle.loading");
        }
        return Component.translatable(PREFIX + (draft.canEdit ? "subtitle.admin" : "subtitle.readonly"));
    }

    record Status(Component text, int color) {
    }

    Status status() {
        if (!draft.hasSnapshot) {
            return new Status(Component.translatable(PREFIX + "status.loading"), SetupUi.C_MUTED);
        }
        if (saveUnconfirmed) {
            return new Status(Component.translatable(PREFIX + "status.unconfirmed"), SetupUi.C_GOLD);
        }
        if (failureNotice != null) {
            return new Status(failureNotice, SetupUi.C_RED);
        }
        if (noticeMessage != null) {
            return new Status(noticeMessage, noticeTone);
        }
        if (!draft.canEdit) {
            return new Status(Component.translatable(PREFIX + "readonly.reason"), SetupUi.C_MUTED);
        }
        int firstError = draft.firstErrorId();
        if (firstError >= 0) {
            ServerSetting setting = ServerSetting.byId(firstError);
            Component err = draft.errorFor(setting);
            String groupName = Component.translatable(sectionNameKey(firstError)).getString();
            return new Status(Component.literal(groupName + " · " + (err == null ? "" : err.getString())),
                    SetupUi.C_RED);
        }
        if (draft.needsRestart()) {
            String key = draft.isDirty() ? "status.restart_unsaved" : "status.restart_saved";
            return new Status(Component.translatable(PREFIX + key, draft.restartSubject()), SetupUi.C_GOLD);
        }
        if (draft.isDirty()) {
            return new Status(Component.translatable(PREFIX + "status.unsaved"), SetupUi.C_GOLD);
        }
        if (alertSaved) {
            return new Status(Component.translatable(PREFIX + "status.saved"), SetupUi.C_GREEN);
        }
        return new Status(Component.translatable(PREFIX + "readonly.reason"), SetupUi.C_MUTED);
    }

    /** 字段所在分组名称键（底栏错误摘要用） */
    static String sectionNameKey(int id) {
        return PREFIX + "section." + switch (id) {
            case 0, 1, 2, 3, 20 -> "general";
            case 4, 5, 6, 7, 8 -> "state_owner_online";
            case 9, 10, 11, 12, 13 -> "state_owner_offline";
            case 14, 15 -> "welcome";
            case 16, 17, 18, 19 -> "rate_limit";
            case 21, 22, 23, 24, 25, 26, 27, 28, 29 -> "inter_chat";
            case 30, 31, 32, 33, 34, 35 -> "event_context";
            case 36 -> "chat_history";
            case 37, 38 -> "prebuilt_reuse";
            case 39, 40 -> "maid_identity";
            case 41, 42, 43, 44 -> "overheard_chat";
            default -> "world";
        };
    }

    // ===== 操作 =====

    private void toggleBoolean(ServerSetting setting) {
        if (!canEditNow()) {
            return;
        }
        int id = setting.id();
        draft.boolDraft[id] = !draft.boolDraft[id];
        onDraftEdited();
    }

    private void onTextBoxChanged(int id) {
        if (syncBoxTextToDraft(id)) {
            onDraftEdited();
        }
    }

    /** 仅真实文本变化且可编辑时回写草稿；程序化同步与光标移动不回写 */
    private boolean syncBoxTextToDraft(int id) {
        if (suppressBoxEdit || !canEditNow()) {
            return false;
        }
        EditBox box = boxes[id];
        if (box == null) {
            return false;
        }
        ServerSetting setting = ServerSetting.byId(id);
        if (setting == null || setting.type() == ServerSetting.Type.BOOLEAN) {
            return false;
        }
        String text = box.getValue();
        String raw = draft.raw[id] == null ? "" : draft.raw[id];
        if (text.equals(raw)) {
            return false;
        }
        draft.raw[id] = text;
        return true;
    }

    private void resetField(ServerSetting setting) {
        if (!canEditNow()) {
            return;
        }
        draft.resetField(setting);
        onDraftEdited();
    }

    private boolean isFieldDefaultAndValid(ServerSetting setting) {
        int id = setting.id();
        Object def = setting.defaultValue();
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            return draft.boolDraft[id] == (Boolean) def;
        }
        if (setting.type() == ServerSetting.Type.STRING) {
            String raw = draft.raw[id];
            return raw != null && raw.equals(ServerSettingsDraft.formatDisplayValue(setting, def));
        }
        Object parsed = draft.parseText(setting, draft.raw[id]);
        if (parsed == null) {
            return false;
        }
        return ServerSettingsDraft.valuesEqual(setting, parsed, def);
    }

    private boolean canEditControl() {
        return canEditNow();
    }

    private boolean resetEnabled(ServerSetting setting) {
        return canEditNow() && !isFieldDefaultAndValid(setting);
    }

    /** 当前草稿在滑轨上的比例；非法值按原规则显示在下限 */
    private double sliderFraction(RowLayout row, int id) {
        ServerSetting setting = row.setting;
        Object parsed = draft.parseText(setting, draft.raw[id]);
        long min = (long) Math.ceil(setting.min());
        long max = (long) Math.floor(setting.max());
        double value = min;
        if (parsed instanceof Number number) {
            value = Math.max(min, Math.min(max, number.doubleValue()));
        }
        return max > min ? (value - min) / (double) (max - min) : 0.0D;
    }

    /** 手柄左端绘制位置；绘制、命中与反算共用同一行程 */
    private int sliderThumbX(RowLayout row, int id) {
        int travel = Math.max(0, row.sliderW - SLIDER_THUMB_WIDTH);
        return row.sliderX + (int) Math.round(sliderFraction(row, id) * travel);
    }

    private void clearSliderDrag() {
        draggingSliderId = -1;
        sliderDragGrabX = 0.0D;
        sliderDragPressX = 0.0D;
        sliderDragOriginalRaw = null;
    }

    private void updateFromSlider(int id, double mouseX) {
        if (!canEditNow()) {
            return;
        }
        ServerSetting setting = ServerSetting.byId(id);
        RowLayout row = rows.get(id);
        if (setting == null || row == null || row.sliderW <= 0) {
            return;
        }
        int travel = row.sliderW - SLIDER_THUMB_WIDTH;
        if (travel <= 0) {
            return;
        }
        String nextRaw;
        if (sliderDragOriginalRaw != null && mouseX == sliderDragPressX) {
            // 回到按下的横坐标时保留原始草稿，避免像素量化损失
            nextRaw = sliderDragOriginalRaw;
        } else {
            double thumbLeft = mouseX - sliderDragGrabX;
            double fraction = (thumbLeft - row.sliderX) / (double) travel;
            fraction = Math.max(0.0D, Math.min(1.0D, fraction));
            long min = (long) Math.ceil(setting.min());
            long max = (long) Math.floor(setting.max());
            long value = Math.round(min + fraction * (max - min));
            value = Math.max(min, Math.min(max, value));
            nextRaw = Long.toString(value);
        }
        String current = draft.raw[id];
        if (nextRaw == null ? current == null : nextRaw.equals(current)) {
            return;
        }
        draft.raw[id] = nextRaw;
        onDraftEdited();
    }

    // ===== 输入处理 =====

    private List<String> focusableKeys() {
        List<String> keys = new ArrayList<>();
        if (!sessionOpen || !draft.hasSnapshot) {
            return keys;
        }
        boolean editable = canEditNow();
        for (Block block : blocks) {
            if (block.kind != BlockKind.SETTING || block.row == null) {
                continue;
            }
            RowLayout row = block.row;
            ServerSetting setting = row.setting;
            int id = setting.id();
            if (!row.checkboxStyle && setting.type() != ServerSetting.Type.BOOLEAN) {
                if (editable && setting.control() == ServerSetting.Control.SLIDER) {
                    keys.add(sliderKey(id));
                }
                if (editable) {
                    keys.add(fieldKey(id));
                }
            } else if (editable) {
                keys.add(fieldKey(id));
            }
            if (resetEnabled(setting)) {
                keys.add(resetKey(id));
            }
        }
        return keys;
    }

    private static String fieldKey(int id) {
        return "field." + id;
    }

    private static String sliderKey(int id) {
        return "slider." + id;
    }

    private static String resetKey(int id) {
        return "reset." + id;
    }

    private boolean isTextFocus() {
        if (focusedKey == null || !focusedKey.startsWith("field.")) {
            return false;
        }
        try {
            int id = Integer.parseInt(focusedKey.substring("field.".length()));
            ServerSetting setting = ServerSetting.byId(id);
            return setting != null && setting.type() != ServerSetting.Type.BOOLEAN;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    boolean isTextInputFocused() {
        return isTextFocus();
    }

    boolean hasFocus() {
        return focusedKey != null;
    }

    void clearFocus() {
        focusedKey = null;
        clearSliderDrag();
        if (boxesReady) {
            for (ServerSetting setting : ServerSetting.values()) {
                if (setting.type() != ServerSetting.Type.BOOLEAN) {
                    boxes[setting.id()].setFocused(false);
                }
            }
        }
    }

    /**
     * Tab 焦点移动：在面板内可用控件循环；到达首尾返回 false，由 Screen 切到相邻区域。
     */
    boolean moveFocus(int direction) {
        ensureLayout();
        List<String> keys = focusableKeys();
        if (keys.isEmpty()) {
            clearFocus();
            return false;
        }
        int current = focusedKey == null ? -1 : keys.indexOf(focusedKey);
        int next;
        if (current < 0) {
            next = direction > 0 ? 0 : keys.size() - 1;
        } else {
            next = current + direction;
            if (next < 0 || next >= keys.size()) {
                return false;
            }
        }
        setFocusKey(keys.get(next), true);
        return true;
    }

    void focusFirst() {
        ensureLayout();
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(0), true);
        }
    }

    void focusLast() {
        ensureLayout();
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(keys.size() - 1), true);
        }
    }

    private void setFocusKey(String key, boolean scrollIntoView) {
        if (key != null && !Objects.equals(focusedKey, key)) {
            clearFocus();
        }
        focusedKey = key;
        syncBoxFocus();
        if (scrollIntoView && key != null) {
            ensureVisible(key);
        }
        if (key != null && !isTextFocus() && !key.startsWith("slider.")) {
            // 非文本控件聚焦时确保输入框失焦
            syncBoxFocus();
        }
    }

    private void ensureVisible(String key) {
        int id = keyId(key);
        if (id < 0) {
            return;
        }
        RowLayout row = rows.get(id);
        if (row == null) {
            return;
        }
        int top = row.top;
        int bottom = row.top + row.height;
        if (top < scrollOffset) {
            scrollOffset = clampScroll(top);
        } else if (bottom > scrollOffset + viewH) {
            scrollOffset = clampScroll(bottom - viewH);
        }
    }

    private static int keyId(String key) {
        if (key == null) {
            return -1;
        }
        int dot = key.indexOf('.');
        if (dot < 0) {
            return -1;
        }
        try {
            return Integer.parseInt(key.substring(dot + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (focusedKey == null) {
            return false;
        }
        if (isTextFocus()) {
            int id = keyId(focusedKey);
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                clearFocus();
                return true;
            }
            if (id >= 0 && canEditNow()) {
                EditBox box = boxes[id];
                if (box != null) {
                    boolean handled = box.keyPressed(keyCode, scanCode, modifiers);
                    onTextBoxChanged(id);
                    return handled;
                }
            }
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER
                || keyCode == GLFW.GLFW_KEY_SPACE) {
            return activateFocused();
        }
        return false;
    }

    boolean charTyped(char codePoint, int modifiers) {
        if (focusedKey == null) {
            return false;
        }
        if (isTextFocus()) {
            int id = keyId(focusedKey);
            if (id >= 0 && canEditNow()) {
                EditBox box = boxes[id];
                if (box != null) {
                    boolean handled = box.charTyped(codePoint, modifiers);
                    onTextBoxChanged(id);
                    return handled;
                }
            }
            return true;
        }
        return true;
    }

    boolean activateFocused() {
        if (focusedKey == null || isTextFocus()) {
            return false;
        }
        ensureLayout();
        int id = keyId(focusedKey);
        if (id < 0) {
            return false;
        }
        ServerSetting setting = ServerSetting.byId(id);
        if (setting == null) {
            return false;
        }
        if (focusedKey.startsWith("reset.")) {
            if (resetEnabled(setting)) {
                resetField(setting);
            }
            return true;
        }
        if (focusedKey.startsWith("field.") && (setting.type() == ServerSetting.Type.BOOLEAN || rowCheckbox(setting))) {
            toggleBoolean(setting);
            return true;
        }
        return false;
    }

    private boolean rowCheckbox(ServerSetting setting) {
        RowLayout row = rows.get(setting.id());
        return row != null && row.checkboxStyle;
    }

    boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!sessionOpen) {
            return false;
        }
        if (!insideView(mouseX, mouseY)) {
            return false;
        }
        if (button != 0) {
            return true;
        }
        ensureLayout();
        if (inTrack(mouseX, mouseY)) {
            int thumbTop = thumbY();
            int thumbH = thumbHeight();
            if (mouseY >= thumbTop && mouseY < thumbTop + thumbH) {
                draggingThumb = true;
                dragGrabOffset = (int) mouseY - thumbTop;
            } else {
                scrollOffset = clampScroll(scrollOffset + (mouseY < thumbTop ? -viewH : viewH));
            }
            return true;
        }
        if (mouseX < contentX || mouseX >= contentX + contentW) {
            return true;
        }
        RowLayout row = rowAt(mouseY);
        if (row == null) {
            clearFocus();
            return true;
        }
        ServerSetting setting = row.setting;
        int id = setting.id();
        double rowTop = screenY(row);

        // 恢复默认
        if (mouseY >= rowTop + row.resetY && mouseY < rowTop + row.resetY + RESET_SIZE
                && mouseX >= row.resetX && mouseX < row.resetX + RESET_SIZE) {
            if (resetEnabled(setting)) {
                setFocusKey(resetKey(id), false);
                resetField(setting);
            }
            return true;
        }

        if (row.checkboxStyle) {
            if (mouseX >= row.checkboxX && mouseX < row.resetX - 4 && mouseY >= rowTop && mouseY < rowTop + row.baseHeight) {
                if (canEditControl()) {
                    setFocusKey(fieldKey(id), false);
                    toggleBoolean(setting);
                }
            }
            return true;
        }

        double ctrlTop = rowTop + row.ctrlY;
        double ctrlBottom = ctrlTop + row.ctrlH;
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            if (mouseX >= row.ctrlX && mouseX < row.ctrlX + row.ctrlW
                    && mouseY >= ctrlTop && mouseY < ctrlBottom) {
                if (canEditControl()) {
                    setFocusKey(fieldKey(id), false);
                    toggleBoolean(setting);
                }
            }
            return true;
        }

        // 滑块
        if (setting.control() == ServerSetting.Control.SLIDER && row.sliderW > 0) {
            double sTop = rowTop + row.sliderY;
            double sBottom = sTop + row.sliderH;
            if (mouseX >= row.sliderX && mouseX < row.sliderX + row.sliderW
                    && mouseY >= sTop && mouseY < sBottom) {
                if (canEditControl()) {
                    setFocusKey(sliderKey(id), false);
                    int thumbX = sliderThumbX(row, id);
                    if (mouseX >= thumbX && mouseX < thumbX + SLIDER_THUMB_WIDTH) {
                        // 按住手柄只取得拖动权，横向拖动后才写值
                        draggingSliderId = id;
                        sliderDragGrabX = mouseX - thumbX;
                        sliderDragPressX = mouseX;
                        sliderDragOriginalRaw = draft.raw[id];
                    } else {
                        // 点手柄外轨道：按手柄中心对准点击处立即跳转，后续沿用该抓取方式
                        draggingSliderId = id;
                        sliderDragGrabX = SLIDER_THUMB_WIDTH / 2.0D;
                        sliderDragPressX = mouseX;
                        sliderDragOriginalRaw = null;
                        updateFromSlider(id, mouseX);
                    }
                }
                return true;
            }
        }

        // 输入框
        double iTop = rowTop + row.inputY;
        double iBottom = iTop + row.inputH;
        if (row.inputW > 0 && mouseX >= row.inputX && mouseX < row.inputX + row.inputW
                && mouseY >= iTop && mouseY < iBottom) {
            if (canEditControl()) {
                setFocusKey(fieldKey(id), false);
                EditBox box = boxes[id];
                if (box != null) {
                    box.mouseClicked(mouseX, mouseY, button);
                }
            }
            return true;
        }
        return true;
    }

    boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (!sessionOpen) {
            return false;
        }
        if (button == 0) {
            draggingThumb = false;
            clearSliderDrag();
            if (isTextFocus()) {
                int id = keyId(focusedKey);
                if (id >= 0 && boxes[id] != null) {
                    boxes[id].mouseReleased(mouseX, mouseY, button);
                }
            }
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!sessionOpen) {
            return false;
        }
        if (button != 0) {
            return true;
        }
        ensureLayout();
        if (draggingThumb) {
            int range = viewH - thumbHeight();
            if (range > 0 && maxScroll > 0) {
                int thumbTop = (int) mouseY - dragGrabOffset - viewY;
                scrollOffset = clampScroll(Math.round((float) thumbTop * maxScroll / range));
            }
            return true;
        }
        if (draggingSliderId >= 0) {
            updateFromSlider(draggingSliderId, mouseX);
            return true;
        }
        if (isTextFocus()) {
            int id = keyId(focusedKey);
            if (id >= 0 && boxes[id] != null) {
                boxes[id].mouseDragged(mouseX, mouseY, button, dragX, dragY);
                return true;
            }
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!sessionOpen || !insideView(mouseX, mouseY)) {
            return false;
        }
        ensureLayout();
        if (maxScroll > 0 && delta != 0.0D) {
            scrollOffset = clampScroll(scrollOffset - (int) Math.round(delta * SCROLL_STEP));
        }
        return true;
    }

    private boolean insideView(double mouseX, double mouseY) {
        return mouseX >= viewX && mouseX < viewX + viewW && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private boolean inTrack(double mouseX, double mouseY) {
        return mouseX >= trackX && mouseX < trackX + trackW && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private int thumbHeight() {
        if (maxScroll <= 0 || contentHeight <= 0) {
            return viewH;
        }
        return Math.max(16, viewH * viewH / contentHeight);
    }

    private int thumbY() {
        int range = viewH - thumbHeight();
        if (maxScroll <= 0 || range <= 0) {
            return viewY;
        }
        return viewY + scrollOffset * range / maxScroll;
    }

    private RowLayout rowAt(double mouseY) {
        for (Block block : blocks) {
            if (block.kind != BlockKind.SETTING || block.row == null) {
                continue;
            }
            double top = viewY + block.contentY - scrollOffset;
            if (mouseY >= top && mouseY < top + block.height) {
                return block.row;
            }
        }
        return null;
    }

    // ===== 渲染 =====

    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, boolean modal) {
        if (!sessionOpen) {
            return;
        }
        ensureLayout();
        boolean hoverEnabled = !modal && insideView(mouseX, mouseY);
        int effMouseX = hoverEnabled ? mouseX : -10000;
        int effMouseY = hoverEnabled ? mouseY : -10000;

        // 裁剪内容区
        graphics.enableScissor(viewX, viewY, viewX + viewW, viewY + viewH);
        for (Block block : blocks) {
            int y = viewY + block.contentY - scrollOffset;
            if (y + block.height < viewY || y > viewY + viewH) {
                continue;
            }
            switch (block.kind) {
                case HEADING -> renderHeading(graphics, block, y);
                case NOTE -> renderNote(graphics, block, y);
                case SETTING -> renderRow(graphics, block.row, y, effMouseX, effMouseY, modal);
                default -> {
                }
            }
        }
        graphics.disableScissor();
        renderScrollbar(graphics);
    }

    private void renderHeading(GuiGraphics graphics, Block block, int y) {
        Component heading = block.text;
        int textY = y + 4;
        int textW = font.width(heading);
        graphics.drawString(font, heading, contentX + 2, textY, SetupUi.C_HI, true);
        int lineY = textY + font.lineHeight / 2;
        int lineX = contentX + 2 + textW + 6;
        int lineEnd = contentX + contentW;
        if (lineX < lineEnd) {
            graphics.fill(lineX, lineY, lineEnd, lineY + 1, 0xFF555466);
        }
    }

    private void renderNote(GuiGraphics graphics, Block block, int y) {
        SetupUi.drawWrapped(graphics, font, block.text.getString(),
                contentX + 1, y, contentW - 2, block.color);
    }

    private void renderRow(GuiGraphics graphics, RowLayout row, int rowTop,
                           int mouseX, int mouseY, boolean modal) {
        ServerSetting setting = row.setting;
        int id = setting.id();
        boolean editable = canEditNow();
        boolean hover = !modal && mouseX >= contentX && mouseX < contentX + contentW
                && mouseY >= rowTop && mouseY < rowTop + row.height;

        // 错误/警告文本
        if (row.errorText != null) {
            graphics.drawString(font, row.errorText, contentX + 1,
                    rowTop + row.errorY, SetupUi.C_ERROR, true);
        }
        if (row.languageWarningText != null) {
            graphics.drawString(font, row.languageWarningText, contentX + 1,
                    rowTop + row.languageWarningY, SetupUi.C_ERROR, true);
        }
        if (row.warningLines != null) {
            int wy = rowTop + row.warningY;
            for (String line : row.warningLines) {
                graphics.drawString(font, line, contentX + 1, wy, SetupUi.C_GOLD, true);
                wy += font.lineHeight;
            }
        }

        if (row.checkboxStyle) {
            boolean checked = draft.boolDraft[id];
            boolean hovered = hover && mouseX >= row.checkboxX && mouseX < row.resetX - 4
                    && mouseY >= rowTop && mouseY < rowTop + row.baseHeight;
            boolean focused = focusedKey != null && focusedKey.equals(fieldKey(id));
            SetupUi.drawCheckbox(graphics, font, row.checkboxX, rowTop + row.checkboxY,
                    checked, Component.literal(row.nameDisplay),
                    hovered, focused, editable, SetupUi.C_TEXT);
        } else {
            // 名称
            int nameY = rowTop + row.nameY;
            int nameColor = editable ? SetupUi.C_TEXT : SetupUi.C_MUTED;
            graphics.drawString(font, row.nameDisplay, row.nameX, nameY, nameColor, true);
            if (!row.suffix.isEmpty()) {
                int suffixX = row.nameX + font.width(row.nameDisplay) + 4;
                graphics.drawString(font, row.suffix, suffixX, nameY, SetupUi.C_MUTED, true);
            }

            if (setting.type() == ServerSetting.Type.BOOLEAN) {
                int ctrlY = rowTop + row.ctrlY;
                boolean hovered = hover && mouseX >= row.ctrlX && mouseX < row.ctrlX + row.ctrlW
                        && mouseY >= ctrlY && mouseY < ctrlY + row.ctrlH;
                boolean focused = focusedKey != null && focusedKey.equals(fieldKey(id));
                Component label = ServerSettingsPanel.onOff(draft.boolDraft[id]);
                SetupUi.drawButton(graphics, font, row.ctrlX, ctrlY, row.ctrlW, row.ctrlH,
                        label, SetupUi.ButtonStyle.TOGGLE, hovered, focused, editable);
            } else {
                renderInputControl(graphics, row, rowTop, mouseX, mouseY, hover, editable);
            }
        }

        // 恢复默认按钮
        int resetY = rowTop + row.resetY;
        boolean resetEnabled = resetEnabled(setting);
        boolean resetHovered = hover && mouseX >= row.resetX && mouseX < row.resetX + RESET_SIZE
                && mouseY >= resetY && mouseY < resetY + RESET_SIZE;
        boolean resetFocused = focusedKey != null && focusedKey.equals(resetKey(id));
        SetupUi.drawButton(graphics, font, row.resetX, resetY, RESET_SIZE, RESET_SIZE,
                Component.empty(), SetupUi.ButtonStyle.TINY, resetHovered, resetFocused, resetEnabled);
    }

    private void renderInputControl(GuiGraphics graphics, RowLayout row, int rowTop,
                                    int mouseX, int mouseY, boolean hover, boolean editable) {
        ServerSetting setting = row.setting;
        int id = setting.id();
        int inputY = rowTop + row.inputY;
        int inputX = row.inputX;
        int inputW = row.inputW;
        int inputH = row.inputH;

        // 单位文本
        String unit = unitText(setting);
        if (!unit.isEmpty()) {
            int unitY = inputY + (CTRL_HEIGHT - font.lineHeight) / 2;
            graphics.drawString(font, unit, row.unitX, unitY, editable ? SetupUi.C_MUTED : 0xFF777785, true);
        }

        // 滑块
        if (setting.control() == ServerSetting.Control.SLIDER && row.sliderW > 0) {
            int sliderX = row.sliderX;
            int sliderW = row.sliderW;
            int sTop = rowTop + row.sliderY;
            int centerY = sTop + row.sliderH / 2;
            boolean focused = focusedKey != null && focusedKey.equals(sliderKey(id));
            boolean hovered = hover && mouseX >= sliderX && mouseX < sliderX + sliderW
                    && mouseY >= sTop && mouseY < sTop + row.sliderH;
            int trackColor = editable ? 0xFF191921 : 0xFF23232C;
            int fillColor = !editable ? 0xFF55545F : (hovered || focused ? 0xFFD6BCFF : 0xFFB99DE9);
            graphics.fill(sliderX, centerY - 2, sliderX + sliderW, centerY + 2, trackColor);
            double fraction = sliderFraction(row, id);
            int thumbW = SLIDER_THUMB_WIDTH;
            int thumbX = sliderThumbX(row, id);
            if (fraction > 0.0D) {
                graphics.fill(sliderX, centerY - 1, thumbX + thumbW / 2, centerY + 1, fillColor);
            }
            int thumbColor = !editable ? 0xFF6E6D7C : (hovered || focused ? 0xFFEFE5FF : 0xFFB99DE9);
            int thumbTop = centerY - 7;
            graphics.fill(thumbX, thumbTop, thumbX + thumbW, thumbTop + 14, SetupUi.C_INK);
            graphics.fill(thumbX + 1, thumbTop + 1, thumbX + thumbW - 1, thumbTop + 13, thumbColor);
        }

        // 输入框外框
        boolean error = row.errorText != null;
        boolean focused = focusedKey != null && focusedKey.equals(fieldKey(id));
        boolean hoveredInput = hover && mouseX >= inputX && mouseX < inputX + inputW
                && mouseY >= inputY && mouseY < inputY + inputH;
        int bg = editable ? SetupUi.C_INPUT : 0xFF23232C;
        int border;
        if (!editable) {
            border = 0xFF444453;
        } else if (error) {
            border = 0xFFFF7979;
        } else if (focused || hoveredInput) {
            border = SetupUi.C_INPUT_FOCUS;
        } else {
            border = SetupUi.C_INPUT_BORDER;
        }
        graphics.fill(inputX, inputY, inputX + inputW, inputY + inputH, border);
        graphics.fill(inputX + 1, inputY + 1, inputX + inputW - 1, inputY + inputH - 1, bg);
        if (editable) {
            graphics.fill(inputX + 2, inputY + 2, inputX + inputW - 2, inputY + 3, 0xFF10101B);
        }
        SettingsInputBox box = boxes[id];
        if (box != null) {
            placeInputBox(box, row, rowTop);
            box.setTextColor(error ? 0xFFFFABA9 : 0xFFFFFFFF);
            box.setTextColorUneditable(0xFF9999AD);
            box.render(graphics, editable ? mouseX : -10000, editable ? mouseY : -10000, 0.0F);
        }
    }

    private void renderScrollbar(GuiGraphics graphics) {
        graphics.fill(trackX, viewY, trackX + trackW, viewY + viewH, 0xFF191921);
        if (maxScroll <= 0) {
            return;
        }
        int h = thumbHeight();
        int y = thumbY();
        graphics.fill(trackX + 1, y, trackX + trackW - 1, y + h, 0xFF878699);
    }

    static Component onOff(boolean value) {
        return Component.translatable(value
                ? "config.maid_self_talk.screen.player_settings.on"
                : "config.maid_self_talk.screen.player_settings.off");
    }

    // ===== 浮层提示 =====

    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY,
                       int screenWidth, int screenHeight, boolean modal) {
        if (!sessionOpen || modal || !insideView(mouseX, mouseY) || !draft.hasSnapshot) {
            return;
        }
        if (inTrack(mouseX, mouseY)) {
            return;
        }
        RowLayout row = rowAt(mouseY);
        if (row == null) {
            return;
        }
        int rowTop = screenY(row);
        // 正在聚焦的输入框上不显示浮层（避免遮挡输入）
        if (isTextFocus()) {
            int id = keyId(focusedKey);
            if (id >= 0 && row.setting.id() == id) {
                double iTop = rowTop + row.inputY;
                double iBottom = iTop + row.inputH;
                if (mouseX >= row.inputX && mouseX < row.inputX + row.inputW
                        && mouseY >= iTop && mouseY < iBottom) {
                    return;
                }
            }
        }
        ServerSetting setting = row.setting;
        List<Component> lines = null;

        // 恢复默认按钮
        double resetY = rowTop + row.resetY;
        if (mouseX >= row.resetX && mouseX < row.resetX + RESET_SIZE
                && mouseY >= resetY && mouseY < resetY + RESET_SIZE) {
            lines = lockedReasonOr(setting, List.of(Component.translatable(PREFIX + "reset.tooltip")));
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return;
        }

        if (row.checkboxStyle) {
            if (mouseX >= row.checkboxX && mouseX < row.resetX - 4
                    && mouseY >= rowTop && mouseY < rowTop + row.baseHeight) {
                if (!draft.canEdit) {
                    lines = lockedReason(setting);
                } else {
                    lines = helpLines(setting, row.nameTruncated, row);
                }
            }
        } else if (setting.type() == ServerSetting.Type.BOOLEAN) {
            double ctrlTop = rowTop + row.ctrlY;
            if (mouseX >= row.ctrlX && mouseX < row.ctrlX + row.ctrlW
                    && mouseY >= ctrlTop && mouseY < ctrlTop + row.ctrlH) {
                lines = draft.canEdit ? helpLines(setting, false, row) : lockedReason(setting);
            } else if (mouseX >= row.nameHitLeft && mouseX < row.nameHitRight
                    && mouseY >= rowTop && mouseY < rowTop + row.baseHeight) {
                lines = helpLines(setting, row.nameTruncated, row);
            }
        } else {
            double ctrlTop = rowTop + row.ctrlY;
            if (mouseX >= row.ctrlX && mouseX < row.ctrlX + row.ctrlW
                    && mouseY >= ctrlTop && mouseY < ctrlTop + row.ctrlH) {
                lines = draft.canEdit ? helpLines(setting, false, row) : lockedReason(setting);
            } else if (mouseX >= row.nameHitLeft && mouseX < row.nameHitRight
                    && mouseY >= rowTop && mouseY < rowTop + row.baseHeight) {
                lines = helpLines(setting, row.nameTruncated, row);
            }
        }
        if (lines != null && !lines.isEmpty()) {
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
        }
    }

    private List<Component> lockedReason(ServerSetting setting) {
        if (!draft.hasSnapshot) {
            return List.of(Component.translatable(PREFIX + "status.loading"));
        }
        if (!draft.canEdit) {
            return List.of(Component.translatable(PREFIX + "readonly.reason"));
        }
        return helpLines(setting, false, rows.get(setting.id()));
    }

    private List<Component> lockedReasonOr(ServerSetting setting, List<Component> fallback) {
        if (!draft.hasSnapshot) {
            return List.of(Component.translatable(PREFIX + "status.loading"));
        }
        if (!draft.canEdit) {
            return List.of(Component.translatable(PREFIX + "readonly.reason"));
        }
        return fallback;
    }

    private List<Component> helpLines(ServerSetting setting, boolean nameTruncated, RowLayout row) {
        List<Component> lines = new ArrayList<>();
        if (nameTruncated) {
            String name = Component.translatable(PREFIX + "setting." + setting.key() + ".name").getString();
            lines.add(Component.literal(name));
            lines.add(Component.empty());
        }
        Component tip = Component.translatable(PREFIX + "setting." + setting.key() + ".tip");
        if (setting.isNumber()) {
            String unit = unitText(setting);
            String suffix = unit.equals("%") ? "%" : unit.isEmpty() ? "" : " " + unit;
            String range = Component.translatable(PREFIX + "tooltip.range",
                    ServerSettingsDraft.formatDecimal(setting.min()),
                    ServerSettingsDraft.formatDecimal(setting.max()) + suffix).getString();
            lines.add(tip);
            lines.add(Component.literal(range));
        } else {
            lines.add(tip);
        }
        String defaultVal;
        if (setting.type() == ServerSetting.Type.BOOLEAN) {
            defaultVal = onOff((Boolean) setting.defaultValue()).getString();
        } else if (setting.type() == ServerSetting.Type.STRING) {
            defaultVal = String.valueOf(setting.defaultValue());
        } else {
            String unit = unitText(setting);
            String suffix = unit.equals("%") ? "%" : unit.isEmpty() ? "" : " " + unit;
            defaultVal = ServerSettingsDraft.formatDisplayValue(setting, setting.defaultValue()) + suffix;
        }
        lines.add(Component.literal(Component.translatable(PREFIX + "tooltip.default", defaultVal).getString()));
        if (setting.hasWarning()) {
            Component warning = Component.translatable(PREFIX + "setting." + setting.key() + ".warning")
                    .withStyle(ChatFormatting.GOLD);
            lines.add(Component.empty());
            lines.add(warning);
        }
        return lines;
    }

    // ===== 内部数据结构 =====

    private enum BlockKind {
        HEADING, NOTE, SETTING
    }

    private static final class Block {
        BlockKind kind;
        int contentY;
        int height;
        Component text;
        int color;
        RowLayout row;
    }

    private static final class RowLayout {
        ServerSetting setting;
        int top;
        int height;
        int baseHeight;
        boolean checkboxStyle;

        String nameText;
        String nameDisplay;
        boolean nameTruncated;
        String suffix = "";
        int nameX;
        int nameY;
        int nameMaxW;
        int nameTextWidth;
        int nameHitLeft;
        int nameHitRight;

        int checkboxX;
        int checkboxY;
        int labelY;

        int ctrlX;
        int ctrlY;
        int ctrlW;
        int ctrlH;

        int sliderX;
        int sliderY;
        int sliderW;
        int sliderH;

        int inputX;
        int inputY;
        int inputW;
        int inputH;
        int inputTextBoxX;
        int inputTextBoxY;
        int inputTextBoxW;
        int unitX;

        int resetX;
        int resetY;

        String errorText;
        int errorY;
        String languageWarningText;
        int languageWarningY;
        List<String> warningLines;
        int warningY;
    }
}
