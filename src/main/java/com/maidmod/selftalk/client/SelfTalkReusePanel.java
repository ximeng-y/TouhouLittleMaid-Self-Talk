package com.maidmod.selftalk.client;

import com.maidmod.selftalk.PrebuiltReuseParameters;
import com.maidmod.selftalk.network.ReuseConfigRequestMessage;
import com.maidmod.selftalk.network.ReuseConfigResponseMessage;
import com.maidmod.selftalk.network.ReuseConfigSetMessage;
import com.maidmod.selftalk.network.SelfTalkPackets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * 玩家设置 →「预制回复」分类的嵌入式面板。
 * <p>
 * 仅保留个人控件与跟随所需的服务器数据：所有女仆默认使用、当前女仆三态、使用条件。
 * 管理员写入已迁到「服务器设置」，本面板不再有管理员区。
 * 会话与同步沿用旧浮层：新会话换 UUID，Request/Set 共用 seq，只接受打开+会话+最新 seq；
 * Set 超时改新 seq 查询不重发 Set，Request 超时同序号重查；空闲每 40 tick 查询。
 * 回包的女仆 UUID 为空时只更新玩家和服务器参数，不清空单只选择。
 */
@OnlyIn(Dist.CLIENT)
public final class SelfTalkReusePanel {

    private static final int POLL_TICKS = 40;
    private static final int SET_CONFIRM_TIMEOUT_TICKS = 40;
    private static final int ROW_HEIGHT = 26;
    private static final int BUTTON_HEIGHT = 20;
    private static final int TRACK_WIDTH = 6;
    private static final int MIN_THUMB_HEIGHT = 16;
    private static final int SCROLL_STEP = 48;
    private static final Pattern INT_PATTERN = Pattern.compile("^\\d+$");

    private final Font font;
    private BooleanSupplier historyConfirmedFull = () -> false;

    // ===== 会话 =====
    private boolean sessionOpen;
    private UUID maidUuid;
    private UUID sessionId;
    private long seq;
    private long latestIssuedSeq;
    private boolean awaitingResponse;
    private boolean pendingSet;
    private int ticksSinceIssue;
    private boolean hasSnapshot;
    private boolean adminEnabled = true;
    private boolean globalEnabled;
    private String maidState = ReuseConfigResponseMessage.MAID_INHERIT;

    // ===== 权威参数（只来自快照） =====
    private int serverMinEligible = PrebuiltReuseParameters.DEFAULT_MIN_ELIGIBLE_ENTRIES;
    private int serverHitChance = PrebuiltReuseParameters.DEFAULT_HIT_CHANCE_PERCENT;
    private boolean playerParametersAllowed;
    private boolean followingServer = true;
    private int playerMinEligible = PrebuiltReuseParameters.DEFAULT_MIN_ELIGIBLE_ENTRIES;
    private int playerHitChance = PrebuiltReuseParameters.DEFAULT_HIT_CHANCE_PERCENT;
    private boolean prebuiltAudioEnabled;

    // ===== 个人字段草稿 =====
    private static final int FIELD_MIN = 0;
    private static final int FIELD_CHANCE = 1;
    private final String[] drafts = new String[]{"", ""};
    private final boolean[] dirtyField = new boolean[]{false, false};
    private final SettingsInputBox[] boxes = new SettingsInputBox[2];
    private boolean suppressBoxEdit;

    // ===== 布局 =====
    private int viewX;
    private int viewY;
    private int viewW;
    private int viewH;
    private int rowX;
    private int rowW;
    private int trackX;
    private int contentHeight;
    private int maxScroll;
    private int scrollOffset;
    private int introY;
    private int introHeight;
    private int globalRowY;
    private int globalRowH;
    private int maidRowY;
    private int maidRowH;
    private int headingY;
    private int followRowY;
    private int followRowH;
    private int minRowY;
    private int minRowH;
    private int chanceRowY;
    private int chanceRowH;
    private int noteY;
    private int noteH;
    private int fullNoticeY;
    private int fullNoticeH;
    private int noCustomY;
    private int noCustomH;
    private int loadingY;
    private int loadingH;
    private int globalRowIndex;
    private int maidRowIndex;
    private int followRowIndex;
    private int fieldRowIndex[] = new int[]{-1, -1};

    // 行几何（内容坐标）
    private RowGeo globalGeo;
    private RowGeo maidGeo;
    private RowGeo followGeo;
    private RowGeo fieldGeo[] = new RowGeo[2];

    // ===== 交互 =====
    private String focusedKey;
    private boolean draggingThumb;
    private int dragGrabOffset;

    private static final class RowGeo {
        int labelX;
        int labelY;
        List<String> labelLines = List.of();
        int ctrlX;
        int ctrlY;
        int ctrlW;
        int ctrlH;
        int inputX;
        int inputY;
        int inputW;
        int inputH;
        int unitX;
        int checkboxX;
        int checkboxY;
        boolean checkboxStyle;
        String errorText;
        int errorY;
    }

    public SelfTalkReusePanel(Font font) {
        this.font = font;
        for (int i = 0; i < 2; i++) {
            final int index = i;
            SettingsInputBox box = new SettingsInputBox(font);
            box.setBordered(false);
            box.setMaxLength(7);
            box.setTextColor(0xFFFFFFFF);
            box.setTextColorUneditable(0xFF9999AD);
            box.setResponder(text -> {
                if (suppressBoxEdit) {
                    return;
                }
                drafts[index] = text;
                dirtyField[index] = true;
            });
            boxes[i] = box;
        }
    }

    void setHistoryConfirmedFullSupplier(BooleanSupplier supplier) {
        this.historyConfirmedFull = supplier == null ? () -> false : supplier;
    }

    // ===== 会话入口 =====

    boolean isSessionOpen() {
        return sessionOpen;
    }

    void open(UUID maidUuid) {
        this.sessionOpen = true;
        this.maidUuid = maidUuid;
        this.sessionId = UUID.randomUUID();
        this.seq = 0;
        this.latestIssuedSeq = 0;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.ticksSinceIssue = 0;
        this.hasSnapshot = false;
        this.adminEnabled = true;
        this.globalEnabled = false;
        this.maidState = ReuseConfigResponseMessage.MAID_INHERIT;
        this.playerParametersAllowed = false;
        this.followingServer = true;
        this.prebuiltAudioEnabled = false;
        this.serverMinEligible = PrebuiltReuseParameters.DEFAULT_MIN_ELIGIBLE_ENTRIES;
        this.serverHitChance = PrebuiltReuseParameters.DEFAULT_HIT_CHANCE_PERCENT;
        this.playerMinEligible = PrebuiltReuseParameters.DEFAULT_MIN_ELIGIBLE_ENTRIES;
        this.playerHitChance = PrebuiltReuseParameters.DEFAULT_HIT_CHANCE_PERCENT;
        this.drafts[FIELD_MIN] = String.valueOf(playerMinEligible);
        this.drafts[FIELD_CHANCE] = String.valueOf(playerHitChance);
        this.dirtyField[FIELD_MIN] = false;
        this.dirtyField[FIELD_CHANCE] = false;
        this.scrollOffset = 0;
        this.draggingThumb = false;
        this.focusedKey = null;
        clearBoxDisplay();
        sendRequest(true);
    }

    /** 新会话清空上一会话的控件显示与焦点，不提前填入占位宽度下的文本 */
    private void clearBoxDisplay() {
        suppressBoxEdit = true;
        for (EditBox box : boxes) {
            box.setValue("");
            box.setFocused(false);
        }
        suppressBoxEdit = false;
    }

    /** 允许外部导航前结算仍可提交的个人有效输入并清焦点（不结束会话） */
    void prepareForNavigation() {
        if (sessionOpen) {
            settleAllPersonalFields();
        }
        clearFocus();
    }

    /** 离开预制页：先结算仍可编辑的合法个人输入，再关闭会话（断线不发包） */
    void close() {
        if (sessionOpen) {
            settleAllPersonalFields();
        }
        this.sessionOpen = false;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.draggingThumb = false;
        clearFocus();
    }

    private void sendRequest(boolean newSeq) {
        if (newSeq) {
            seq++;
            latestIssuedSeq = seq;
        }
        awaitingResponse = true;
        pendingSet = false;
        ticksSinceIssue = 0;
        if (sessionId != null && Minecraft.getInstance().getConnection() != null) {
            SelfTalkPackets.CHANNEL.sendToServer(
                    new ReuseConfigRequestMessage(sessionId, latestIssuedSeq, maidUuid));
        }
    }

    private void sendSet(int opcode, int value, UUID setMaidUuid) {
        if (sessionId == null || Minecraft.getInstance().getConnection() == null) {
            return;
        }
        seq++;
        latestIssuedSeq = seq;
        awaitingResponse = true;
        pendingSet = true;
        ticksSinceIssue = 0;
        SelfTalkPackets.CHANNEL.sendToServer(
                new ReuseConfigSetMessage(sessionId, latestIssuedSeq, setMaidUuid, opcode, value));
    }

    void tick() {
        for (EditBox box : boxes) {
            box.tick();
        }
        if (!sessionOpen) {
            return;
        }
        ticksSinceIssue++;
        if (awaitingResponse) {
            if (pendingSet) {
                if (ticksSinceIssue > SET_CONFIRM_TIMEOUT_TICKS) {
                    sendRequest(true);
                }
            } else if (ticksSinceIssue >= SET_CONFIRM_TIMEOUT_TICKS) {
                sendRequest(false);
            }
            return;
        }
        if (ticksSinceIssue >= POLL_TICKS) {
            sendRequest(true);
        }
    }

    void applyResponse(ReuseConfigResponseMessage msg) {
        if (!sessionOpen || sessionId == null || !sessionId.equals(msg.sessionId())) {
            return;
        }
        if (msg.seq() != latestIssuedSeq) {
            return;
        }
        this.adminEnabled = msg.adminEnabled();
        this.globalEnabled = msg.globalEnabled();
        // 单只选择：回包 maidUuid 为空（全局/个人参数 Set 的回包）时保留当前选择
        if (msg.maidUuid() != null && msg.maidUuid().equals(this.maidUuid)
                && msg.maidStateId() != null && !msg.maidStateId().isEmpty()) {
            this.maidState = msg.maidStateId();
        }
        this.serverMinEligible = msg.serverMinEligible();
        this.serverHitChance = msg.serverHitChance();
        this.playerParametersAllowed = msg.playerParametersAllowed();
        this.followingServer = msg.followingServer();
        this.playerMinEligible = msg.playerMinEligible();
        this.playerHitChance = msg.playerHitChance();
        this.prebuiltAudioEnabled = msg.prebuiltAudioEnabled();
        this.hasSnapshot = true;
        this.awaitingResponse = false;
        this.pendingSet = false;
        this.ticksSinceIssue = 0;
        if (!playerParametersAllowed || followingServer) {
            // 跟随或权限被收回：丢弃未提交草稿，回显服务器值；重新可编辑时取已存个人值
            drafts[FIELD_MIN] = String.valueOf(playerMinEligible);
            drafts[FIELD_CHANCE] = String.valueOf(playerHitChance);
            dirtyField[FIELD_MIN] = false;
            dirtyField[FIELD_CHANCE] = false;
        } else {
            if (!dirtyField[FIELD_MIN]) {
                drafts[FIELD_MIN] = String.valueOf(playerMinEligible);
            }
            if (!dirtyField[FIELD_CHANCE]) {
                drafts[FIELD_CHANCE] = String.valueOf(playerHitChance);
            }
        }
    }

    // ===== 状态 =====

    private boolean reuseEditable() {
        return sessionOpen && hasSnapshot && adminEnabled;
    }

    private boolean personalEditable() {
        return reuseEditable() && playerParametersAllowed && !followingServer;
    }

    private boolean followEditable() {
        return reuseEditable() && playerParametersAllowed;
    }

    private boolean effectiveFollowing() {
        return !playerParametersAllowed || followingServer;
    }

    private boolean maidEffectiveOn() {
        if (ReuseConfigResponseMessage.MAID_ON.equals(maidState)) {
            return true;
        }
        if (ReuseConfigResponseMessage.MAID_OFF.equals(maidState)) {
            return false;
        }
        return globalEnabled;
    }

    private boolean showFullHistoryNotice() {
        return sessionOpen && hasSnapshot && adminEnabled && maidEffectiveOn()
                && historyConfirmedFull.getAsBoolean();
    }

    private String personalValueText(int field) {
        if (effectiveFollowing()) {
            return String.valueOf(field == FIELD_MIN ? serverMinEligible : serverHitChance);
        }
        String draft = drafts[field];
        return draft == null ? "" : draft;
    }

    private int authoritativePlayerValue(int field) {
        return field == FIELD_MIN ? playerMinEligible : playerHitChance;
    }

    private Integer parseDraft(int field) {
        String text = drafts[field];
        if (text == null || !INT_PATTERN.matcher(text.trim()).matches()) {
            return null;
        }
        long value;
        try {
            value = Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (field == FIELD_MIN) {
            return value >= PrebuiltReuseParameters.MIN_ELIGIBLE_MIN
                    && value <= PrebuiltReuseParameters.MIN_ELIGIBLE_MAX ? (int) value : null;
        }
        return value >= PrebuiltReuseParameters.HIT_CHANCE_MIN
                && value <= PrebuiltReuseParameters.HIT_CHANCE_MAX ? (int) value : null;
    }

    private String errorText(int field) {
        if (parseDraft(field) != null) {
            return null;
        }
        return Component.translatable(field == FIELD_MIN
                ? "config.maid_self_talk.screen.player_settings.reuse.error.min_eligible"
                : "config.maid_self_talk.screen.player_settings.reuse.error.hit_chance").getString();
    }

    private String disabledReasonKey() {
        if (!hasSnapshot) {
            return "config.maid_self_talk.screen.player_settings.context.loading";
        }
        if (!adminEnabled) {
            return "config.maid_self_talk.screen.player_settings.reuse.disabled.admin_locked";
        }
        if (!playerParametersAllowed) {
            return "config.maid_self_talk.screen.player_settings.reuse.disabled.not_allowed";
        }
        return null;
    }

    private String personalDisabledReasonKey() {
        String base = disabledReasonKey();
        if (base != null) {
            return base;
        }
        if (effectiveFollowing()) {
            return "config.maid_self_talk.screen.player_settings.reuse.disabled.follow";
        }
        return null;
    }

    // ===== 操作 =====

    private void toggleGlobal() {
        if (!reuseEditable()) {
            return;
        }
        boolean next = !globalEnabled;
        globalEnabled = next;
        sendSet(next ? ReuseConfigSetMessage.OP_GLOBAL_ON : ReuseConfigSetMessage.OP_GLOBAL_OFF, 0, null);
    }

    private void cycleMaidState() {
        if (!reuseEditable()) {
            return;
        }
        int op;
        String next;
        if (ReuseConfigResponseMessage.MAID_INHERIT.equals(maidState)) {
            next = ReuseConfigResponseMessage.MAID_ON;
            op = ReuseConfigSetMessage.OP_MAID_ON;
        } else if (ReuseConfigResponseMessage.MAID_ON.equals(maidState)) {
            next = ReuseConfigResponseMessage.MAID_OFF;
            op = ReuseConfigSetMessage.OP_MAID_OFF;
        } else {
            next = ReuseConfigResponseMessage.MAID_INHERIT;
            op = ReuseConfigSetMessage.OP_MAID_INHERIT;
        }
        maidState = next;
        sendSet(op, 0, maidUuid);
    }

    private void toggleFollow() {
        if (!followEditable()) {
            return;
        }
        boolean next = !followingServer;
        if (next) {
            // 切到跟随前先提交合法个人输入
            settleAllPersonalFields();
        }
        followingServer = next;
        if (next) {
            drafts[FIELD_MIN] = String.valueOf(playerMinEligible);
            drafts[FIELD_CHANCE] = String.valueOf(playerHitChance);
            dirtyField[FIELD_MIN] = false;
            dirtyField[FIELD_CHANCE] = false;
        } else {
            // 重新显示已存个人值，不把未提交草稿当成已存值
            drafts[FIELD_MIN] = String.valueOf(playerMinEligible);
            drafts[FIELD_CHANCE] = String.valueOf(playerHitChance);
            dirtyField[FIELD_MIN] = false;
            dirtyField[FIELD_CHANCE] = false;
        }
        sendSet(ReuseConfigSetMessage.OP_FOLLOW_SERVER, next ? 1 : 0, null);
    }

    private void settleField(int field) {
        if (!personalEditable() || !dirtyField[field]) {
            return;
        }
        Integer value = parseDraft(field);
        if (value == null) {
            // 非法原文保留并标红，不发包，不阻碍离开
            return;
        }
        if (Minecraft.getInstance().getConnection() == null) {
            return;
        }
        int oldValue = authoritativePlayerValue(field);
        if (field == FIELD_MIN) {
            playerMinEligible = value;
        } else {
            playerHitChance = value;
        }
        dirtyField[field] = false;
        drafts[field] = String.valueOf(value);
        if (value != oldValue) {
            sendSet(field == FIELD_MIN
                    ? ReuseConfigSetMessage.OP_PLAYER_MIN_ELIGIBLE
                    : ReuseConfigSetMessage.OP_PLAYER_HIT_CHANCE, value, null);
        }
    }

    private void settleAllPersonalFields() {
        if (!sessionOpen || !personalEditable()) {
            return;
        }
        settleField(FIELD_MIN);
        settleField(FIELD_CHANCE);
    }

    private void syncBoxValues() {
        for (int i = 0; i < 2; i++) {
            String desired = personalValueText(i);
            suppressBoxEdit = true;
            if (!boxes[i].getValue().equals(desired)) {
                boxes[i].setValue(desired);
                if (!boxes[i].isFocused()) {
                    boxes[i].setCursorPosition(0);
                    boxes[i].setHighlightPos(0);
                }
            }
            suppressBoxEdit = false;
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

    /** 定位预制回复数值框：文字垂直居中，命中区覆盖外框内缩区域 [T+2, T+18) */
    private void placeFieldBox(int field) {
        RowGeo rg = fieldGeo[field];
        SettingsInputBox box = boxes[field];
        if (rg == null || box == null) {
            return;
        }
        int top = contentToScreenY(rg.inputY);
        int targetWidth = Math.max(10, rg.inputW - 4);
        boolean widthChanged = box.getWidth() != targetWidth;
        box.setX(rg.inputX + 2);
        box.setY(top + (rg.inputH - font.lineHeight) / 2);
        box.setWidth(targetWidth);
        box.setHitBounds(top + 2, Math.max(0, rg.inputH - 4));
        if (widthChanged && !box.isFocused()) {
            normalizeBoxViewStart(box);
        }
    }

    private void syncBoxFocus() {
        for (int i = 0; i < 2; i++) {
            boolean focused = focusedKey != null && focusedKey.equals(fieldKey(i)) && personalEditable();
            if (boxes[i].isFocused() != focused) {
                boxes[i].setFocused(focused);
            }
        }
    }

    // ===== 布局 =====

    private static String fieldKey(int field) {
        return field == FIELD_MIN ? "reuse.min" : "reuse.chance";
    }

    void layout(int x, int y, int width, int height) {
        this.viewX = x;
        this.viewY = y;
        this.viewW = Math.max(120, width);
        this.viewH = Math.max(60, height);
        this.trackX = x + viewW - 8;
        this.rowX = x + 2;
        this.rowW = Math.max(80, trackX - 4 - rowX);
        layoutFromCurrent();
    }

    private void layoutFromCurrent() {
        int y = viewY + 2;
        int labelX = rowX + 4;
        int ctrlW = Math.max(96, Math.min(150, (int) Math.round(rowW * 0.33)));
        int ctrlX = rowX + rowW - ctrlW;
        int labelMaxW = Math.max(40, ctrlX - 6 - labelX);

        // 引言
        String intro = Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.entry.tooltip").getString();
        List<String> introLines = SetupUi.wrapText(font, intro, rowW);
        introY = y;
        introHeight = introLines.size() * font.lineHeight;
        y += introHeight + 4;

        // 所有女仆默认使用
        RowGeo g = new RowGeo();
        Component globalLabel = Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.global");
        g.labelX = labelX;
        g.labelLines = SetupUi.wrapText(font, globalLabel.getString(), labelMaxW);
        g.ctrlX = ctrlX;
        g.ctrlW = ctrlW;
        g.ctrlH = BUTTON_HEIGHT;
        globalRowH = Math.max(ROW_HEIGHT, g.labelLines.size() * font.lineHeight + 10);
        globalRowY = y;
        g.labelY = globalRowY + (globalRowH - g.labelLines.size() * font.lineHeight) / 2;
        g.ctrlY = globalRowY + (globalRowH - BUTTON_HEIGHT) / 2;
        globalGeo = g;
        y += globalRowH;

        // 当前女仆的设置
        RowGeo m = new RowGeo();
        String maidName = currentMaidNameForDisplay();
        m.labelX = labelX;
        m.labelLines = SetupUi.wrapText(font, Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.maid_title", maidName).getString(), labelMaxW);
        m.ctrlX = ctrlX;
        m.ctrlW = ctrlW;
        m.ctrlH = BUTTON_HEIGHT;
        maidRowH = Math.max(ROW_HEIGHT, m.labelLines.size() * font.lineHeight + 10);
        maidRowY = y;
        m.labelY = maidRowY + (maidRowH - m.labelLines.size() * font.lineHeight) / 2;
        m.ctrlY = maidRowY + (maidRowH - BUTTON_HEIGHT) / 2;
        maidGeo = m;
        y += maidRowH;

        // 使用条件标题
        headingY = y + 2;
        y += font.lineHeight + 10;

        // 跟随复选框
        RowGeo f = new RowGeo();
        f.checkboxStyle = true;
        Component followLabel = Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.follow");
        int followLabelMaxW = Math.max(40, rowW - 11 - 4 - 2);
        f.labelLines = SetupUi.wrapText(font, followLabel.getString(), followLabelMaxW);
        f.labelX = rowX + 2 + 11 + 4;
        f.checkboxX = rowX + 2;
        followRowH = Math.max(24, f.labelLines.size() * font.lineHeight + 10);
        followRowY = y;
        f.checkboxY = followRowY + (followRowH - 11) / 2;
        f.labelY = followRowY + (followRowH - f.labelLines.size() * font.lineHeight) / 2;
        followGeo = f;
        y += followRowH;

        // 两个个人数值行
        int unitMinW = font.width(Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.unit.min").getString());
        int unitChanceW = font.width("%");
        for (int i = 0; i < 2; i++) {
            RowGeo rg = new RowGeo();
            int fieldCtlW = Math.max(96, Math.min(150, (int) Math.round(rowW * 0.33)));
            int fCtrlX = rowX + rowW - fieldCtlW;
            int fLabelMaxW = Math.max(40, fCtrlX - 6 - labelX);
            Component label = Component.translatable(i == FIELD_MIN
                    ? "config.maid_self_talk.screen.player_settings.reuse.player_min_eligible"
                    : "config.maid_self_talk.screen.player_settings.reuse.player_hit_chance");
            rg.labelX = labelX;
            rg.labelLines = SetupUi.wrapText(font, label.getString(), fLabelMaxW);
            int rowBase = Math.max(30, rg.labelLines.size() * font.lineHeight + 12);
            int rowTop = y;
            rg.labelY = rowTop + (rowBase - rg.labelLines.size() * font.lineHeight) / 2;
            int unitW = i == FIELD_MIN ? unitMinW : unitChanceW;
            int inputW = Math.max(24, fieldCtlW - unitW - (unitW > 0 ? 4 : 0));
            rg.inputX = fCtrlX;
            rg.inputW = inputW;
            rg.inputH = 20;
            rg.inputY = rowTop + (rowBase - 20) / 2;
            rg.unitX = rg.inputX + inputW + 4;
            rg.ctrlX = fCtrlX;
            rg.ctrlW = fieldCtlW;
            rg.ctrlY = rg.inputY;
            rg.ctrlH = 20;
            String error = errorText(i);
            rg.errorText = error;
            int totalH = rowBase;
            if (error != null) {
                rg.errorY = rowTop + rowBase + 2;
                totalH += 2 + font.lineHeight;
            }
            if (i == FIELD_MIN) {
                fieldGeo[0] = rg;
                minRowY = rowTop;
                minRowH = totalH;
            } else {
                fieldGeo[1] = rg;
                chanceRowY = rowTop;
                chanceRowH = totalH;
            }
            y += totalH;
        }

        // 共用说明
        String note = Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.note").getString();
        List<String> noteLines = SetupUi.wrapText(font, note, rowW);
        noteY = y + 4;
        noteH = noteLines.size() * font.lineHeight;
        y = noteY + noteH;

        // 全量历史提示
        if (showFullHistoryNotice()) {
            String text = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.reuse.full_history_notice").getString();
            fullNoticeY = y + 6;
            fullNoticeH = SetupUi.wrappedHeight(font, text, rowW);
            y = fullNoticeY + fullNoticeH;
        } else {
            fullNoticeY = -1;
            fullNoticeH = 0;
        }

        // 无权限 / 管理员禁用 / 读取中说明
        String noCustomText = null;
        if (!hasSnapshot) {
            noCustomText = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.context.loading").getString();
        } else if (!adminEnabled) {
            noCustomText = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.reuse.locked_warning").getString();
        } else if (!playerParametersAllowed) {
            noCustomText = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.reuse.disabled.not_allowed").getString();
        }
        if (noCustomText != null) {
            noCustomY = y + 6;
            noCustomH = SetupUi.wrappedHeight(font, noCustomText, rowW);
            y = noCustomY + noCustomH;
        } else {
            noCustomY = -1;
            noCustomH = 0;
        }

        contentHeight = y - viewY + 4;
        maxScroll = Math.max(0, contentHeight - viewH);
        scrollOffset = clampScroll(scrollOffset);

        // 同步输入框屏幕位置（内容坐标 → 屏幕）
        for (int i = 0; i < 2; i++) {
            RowGeo rg = fieldGeo[i];
            if (rg == null) {
                continue;
            }
            SettingsInputBox box = boxes[i];
            placeFieldBox(i);
            box.setVisible(true);
            boolean editable = personalEditable();
            box.setEditable(editable);
            boolean error = rg.errorText != null;
            box.setTextColor(error ? 0xFFFFABA9 : 0xFFFFFFFF);
            box.setTextColorUneditable(0xFF9999AD);
        }
        syncBoxValues();
        syncBoxFocus();
    }

    private int clampScroll(int value) {
        return Math.max(0, Math.min(value, maxScroll));
    }

    private java.util.function.Supplier<String> maidNameSupplier = () -> "";

    void setMaidNameSupplier(java.util.function.Supplier<String> supplier) {
        this.maidNameSupplier = supplier == null ? () -> "" : supplier;
    }

    private String currentMaidNameForDisplay() {
        String name = maidNameSupplier.get();
        return name == null || name.isEmpty() ? "女仆" : name;
    }

    private int contentToScreenY(int contentY) {
        return contentY - scrollOffset;
    }

    // ===== 焦点 =====

    private List<String> focusableKeys() {
        List<String> keys = new ArrayList<>();
        if (!sessionOpen) {
            return keys;
        }
        if (reuseEditable()) {
            keys.add("reuse.global");
            keys.add("reuse.maid");
        }
        if (followEditable()) {
            keys.add("reuse.follow");
        }
        if (personalEditable()) {
            keys.add("reuse.min");
            keys.add("reuse.chance");
        }
        return keys;
    }

    boolean hasFocus() {
        return focusedKey != null;
    }

    boolean isTextInputFocused() {
        return "reuse.min".equals(focusedKey) || "reuse.chance".equals(focusedKey);
    }

    void clearFocus() {
        if (isTextInputFocused()) {
            int field = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            settleField(field);
        }
        focusedKey = null;
        draggingThumb = false;
        boxes[FIELD_MIN].setFocused(false);
        boxes[FIELD_CHANCE].setFocused(false);
    }

    boolean moveFocus(int direction) {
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
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(0), true);
        }
    }

    void focusLast() {
        List<String> keys = focusableKeys();
        if (!keys.isEmpty()) {
            setFocusKey(keys.get(keys.size() - 1), true);
        }
    }

    private void setFocusKey(String key, boolean scrollIntoView) {
        if (focusedKey != null && !focusedKey.equals(key)
                && ("reuse.min".equals(focusedKey) || "reuse.chance".equals(focusedKey))) {
            int oldField = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            settleField(oldField);
        }
        focusedKey = key;
        syncBoxFocus();
        if (scrollIntoView && key != null) {
            ensureVisible(key);
        }
    }

    private void ensureVisible(String key) {
        int top = -1;
        int bottom = -1;
        if ("reuse.global".equals(key)) {
            top = globalRowY;
            bottom = globalRowY + globalRowH;
        } else if ("reuse.maid".equals(key)) {
            top = maidRowY;
            bottom = maidRowY + maidRowH;
        } else if ("reuse.follow".equals(key)) {
            top = followRowY;
            bottom = followRowY + followRowH;
        } else if ("reuse.min".equals(key)) {
            top = minRowY;
            bottom = minRowY + minRowH;
        } else if ("reuse.chance".equals(key)) {
            top = chanceRowY;
            bottom = chanceRowY + chanceRowH;
        }
        if (top < 0) {
            return;
        }
        int relTop = top - viewY;
        int relBottom = bottom - viewY;
        if (relTop < scrollOffset) {
            scrollOffset = clampScroll(relTop);
        } else if (relBottom > scrollOffset + viewH) {
            scrollOffset = clampScroll(relBottom - viewH);
        }
        layoutFromCurrent();
    }

    boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (focusedKey == null) {
            return false;
        }
        if (isTextInputFocused()) {
            int field = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                settleField(field);
                clearFocus();
                return true;
            }
            if (personalEditable()) {
                boolean handled = boxes[field].keyPressed(keyCode, scanCode, modifiers);
                if (!suppressBoxEdit) {
                    drafts[field] = boxes[field].getValue();
                    dirtyField[field] = true;
                }
                return handled;
            }
            return true;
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
        if (isTextInputFocused()) {
            int field = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            if (personalEditable()) {
                boolean handled = boxes[field].charTyped(codePoint, modifiers);
                if (!suppressBoxEdit) {
                    drafts[field] = boxes[field].getValue();
                    dirtyField[field] = true;
                }
                return handled;
            }
            return true;
        }
        return true;
    }

    boolean activateFocused() {
        if ("reuse.global".equals(focusedKey)) {
            toggleGlobal();
            return true;
        }
        if ("reuse.maid".equals(focusedKey)) {
            cycleMaidState();
            return true;
        }
        if ("reuse.follow".equals(focusedKey)) {
            toggleFollow();
            return true;
        }
        return false;
    }

    // ===== 鼠标 =====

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
        layoutFromCurrent();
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
        if (mouseX < rowX || mouseX >= rowX + rowW) {
            return true;
        }
        if (overControl(globalGeo, mouseY)) {
            if (reuseEditable()) {
                setFocusKey("reuse.global", false);
                toggleGlobal();
            }
            return true;
        }
        if (overControl(maidGeo, mouseY)) {
            if (reuseEditable()) {
                setFocusKey("reuse.maid", false);
                cycleMaidState();
            }
            return true;
        }
        if (mouseY >= contentToScreenY(followRowY) && mouseY < contentToScreenY(followRowY + followRowH)) {
            if (followEditable()) {
                setFocusKey("reuse.follow", false);
                toggleFollow();
            }
            return true;
        }
        for (int i = 0; i < 2; i++) {
            RowGeo rg = fieldGeo[i];
            if (rg == null) {
                continue;
            }
            int top = contentToScreenY(rg.inputY - 2);
            int bottom = contentToScreenY(rg.inputY + rg.inputH + 2);
            if (mouseX >= rg.inputX && mouseX < rg.inputX + rg.inputW + (rg.unitX - (rg.inputX + rg.inputW))
                    && mouseY >= top && mouseY < bottom) {
                if (personalEditable()) {
                    setFocusKey(fieldKey(i), false);
                    boxes[i].mouseClicked(mouseX, mouseY, button);
                    if (!suppressBoxEdit) {
                        drafts[i] = boxes[i].getValue();
                        dirtyField[i] = true;
                    }
                }
                return true;
            }
        }
        // 点击空白清除焦点（失焦结算）
        if (isTextInputFocused()) {
            clearFocus();
        }
        return true;
    }

    private boolean overControl(RowGeo geo, double mouseY) {
        if (geo == null) {
            return false;
        }
        int top = contentToScreenY(geo.ctrlY);
        return mouseY >= top && mouseY < top + geo.ctrlH;
    }

    boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (!sessionOpen) {
            return false;
        }
        draggingThumb = false;
        if (isTextInputFocused()) {
            int field = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            boxes[field].mouseReleased(mouseX, mouseY, button);
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!sessionOpen) {
            return false;
        }
        if (draggingThumb) {
            int range = viewH - thumbHeight();
            if (range > 0 && maxScroll > 0) {
                int thumbTop = (int) mouseY - dragGrabOffset - viewY;
                scrollOffset = clampScroll(Math.round((float) thumbTop * maxScroll / range));
                layoutFromCurrent();
            }
            return true;
        }
        if (isTextInputFocused()) {
            int field = "reuse.min".equals(focusedKey) ? FIELD_MIN : FIELD_CHANCE;
            boxes[field].mouseDragged(mouseX, mouseY, button, dragX, dragY);
            return true;
        }
        return insideView(mouseX, mouseY);
    }

    boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!sessionOpen || !insideView(mouseX, mouseY)) {
            return false;
        }
        layoutFromCurrent();
        if (maxScroll > 0 && delta != 0.0D) {
            scrollOffset = clampScroll(scrollOffset - (int) Math.round(delta * SCROLL_STEP));
            layoutFromCurrent();
        }
        return true;
    }

    private boolean insideView(double mouseX, double mouseY) {
        return mouseX >= viewX && mouseX < viewX + viewW && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private boolean inTrack(double mouseX, double mouseY) {
        return mouseX >= trackX && mouseX < trackX + TRACK_WIDTH && mouseY >= viewY && mouseY < viewY + viewH;
    }

    private int thumbHeight() {
        if (maxScroll <= 0 || contentHeight <= 0) {
            return viewH;
        }
        return Math.max(MIN_THUMB_HEIGHT, viewH * viewH / contentHeight);
    }

    private int thumbY() {
        int range = viewH - thumbHeight();
        if (maxScroll <= 0 || range <= 0) {
            return viewY;
        }
        return viewY + scrollOffset * range / maxScroll;
    }

    // ===== 渲染 =====

    void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, boolean modal) {
        if (!sessionOpen) {
            return;
        }
        layoutFromCurrent();
        boolean hoverEnabled = !modal && insideView(mouseX, mouseY);
        int effMouseX = hoverEnabled ? mouseX : -10000;
        int effMouseY = hoverEnabled ? mouseY : -10000;

        graphics.enableScissor(viewX, viewY, viewX + viewW, viewY + viewH);
        // 引言
        int y = contentToScreenY(introY);
        for (String line : SetupUi.wrapText(font, Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.entry.tooltip").getString(), rowW)) {
            graphics.drawString(font, line, rowX + 2, y, 0xFFDFDFEE, true);
            y += font.lineHeight;
        }
        // 默认使用行
        renderActionRow(graphics, globalGeo, globalRowY, globalRowH,
                Component.translatable("config.maid_self_talk.screen.player_settings.reuse.global"),
                ServerSettingsPanel.onOff(globalEnabled), reuseEditable(), "reuse.global",
                true, effMouseX, effMouseY, modal);
        // 单只三态行
        renderActionRow(graphics, maidGeo, maidRowY, maidRowH,
                Component.translatable("config.maid_self_talk.screen.player_settings.reuse.maid_title",
                        currentMaidNameForDisplay()),
                Component.translatable(maidStateKey(maidState)), reuseEditable(), "reuse.maid",
                false, effMouseX, effMouseY, modal);

        // 使用条件标题
        int hy = contentToScreenY(headingY);
        String heading = Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.conditions").getString();
        graphics.drawString(font, heading, rowX + 2, hy, SetupUi.C_HI, true);
        int lineX = rowX + 2 + font.width(heading) + 6;
        if (lineX < rowX + rowW) {
            graphics.fill(lineX, hy + font.lineHeight / 2, rowX + rowW, hy + font.lineHeight / 2 + 1, 0xFF555466);
        }

        // 跟随复选框
        renderFollowRow(graphics, effMouseX, effMouseY, modal);

        // 两个数值行
        renderFieldRow(graphics, FIELD_MIN, effMouseX, effMouseY, modal);
        renderFieldRow(graphics, FIELD_CHANCE, effMouseX, effMouseY, modal);

        // 共用说明
        int ny = contentToScreenY(noteY);
        for (String line : SetupUi.wrapText(font, Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.note").getString(), rowW)) {
            graphics.drawString(font, line, rowX + 2, ny, SetupUi.C_MUTED, true);
            ny += font.lineHeight;
        }

        // 全量历史提示
        if (showFullHistoryNotice()) {
            SetupUi.drawWrapped(graphics, font,
                    Component.translatable("config.maid_self_talk.screen.player_settings.reuse.full_history_notice")
                            .getString(),
                    rowX + 2, contentToScreenY(fullNoticeY), rowW, SetupUi.C_GOLD);
        }

        // 权限/读取说明
        String noCustom = null;
        int noCustomColor = SetupUi.C_GOLD;
        if (!hasSnapshot) {
            noCustom = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.context.loading").getString();
            noCustomColor = SetupUi.C_MUTED;
        } else if (!adminEnabled) {
            noCustom = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.reuse.locked_warning").getString();
        } else if (!playerParametersAllowed) {
            noCustom = Component.translatable(
                    "config.maid_self_talk.screen.player_settings.reuse.disabled.not_allowed").getString();
        }
        if (noCustom != null) {
            SetupUi.drawWrapped(graphics, font, noCustom, rowX + 2, contentToScreenY(noCustomY),
                    rowW, noCustomColor);
        }
        graphics.disableScissor();

        // 滚动条
        graphics.fill(trackX, viewY, trackX + TRACK_WIDTH, viewY + viewH, 0xFF191921);
        if (maxScroll > 0) {
            int h = thumbHeight();
            int ty = thumbY();
            graphics.fill(trackX + 1, ty, trackX + TRACK_WIDTH - 1, ty + h, 0xFF878699);
        }
    }

    private void renderActionRow(GuiGraphics graphics, RowGeo geo, int contentY, int rowH,
                                 Component label, Component buttonLabel, boolean editable, String focusKey,
                                 boolean toggleColors, int mouseX, int mouseY, boolean modal) {
        int y = contentToScreenY(contentY);
        if (y + rowH < viewY || y > viewY + viewH) {
            return;
        }
        int gy = contentToScreenY(geo.labelY);
        for (String line : geo.labelLines) {
            graphics.drawString(font, line, geo.labelX, gy, editable ? SetupUi.C_TEXT : SetupUi.C_MUTED, true);
            gy += font.lineHeight;
        }
        int cy = contentToScreenY(geo.ctrlY);
        boolean focused = focusKey.equals(focusedKey);
        boolean hovered = !modal && mouseX >= geo.ctrlX && mouseX < geo.ctrlX + geo.ctrlW
                && mouseY >= cy && mouseY < cy + geo.ctrlH;
        if (toggleColors) {
            SetupUi.drawButton(graphics, font, geo.ctrlX, cy, geo.ctrlW, geo.ctrlH,
                    buttonLabel, SetupUi.ButtonStyle.TOGGLE, hovered, focused, editable);
        } else {
            int labelColor = editable ? SetupUi.C_TEXT : SetupUi.C_MUTED;
            if (ReuseConfigResponseMessage.MAID_ON.equals(maidState)) {
                labelColor = SetupUi.C_GREEN;
            } else if (ReuseConfigResponseMessage.MAID_OFF.equals(maidState)) {
                labelColor = SetupUi.C_RED;
            }
            SetupUi.drawColoredButton(graphics, font, geo.ctrlX, cy, geo.ctrlW, geo.ctrlH,
                    buttonLabel, labelColor, hovered, focused, editable);
        }
    }

    private void renderFollowRow(GuiGraphics graphics, int mouseX, int mouseY, boolean modal) {
        int y = contentToScreenY(followRowY);
        if (y + followRowH < viewY || y > viewY + viewH) {
            return;
        }
        boolean editable = followEditable();
        boolean checked = effectiveFollowing();
        boolean focused = "reuse.follow".equals(focusedKey);
        boolean hovered = !modal && mouseX >= rowX && mouseX < rowX + rowW
                && mouseY >= y && mouseY < y + followRowH;
        SetupUi.drawCheckbox(graphics, font, followGeo.checkboxX, contentToScreenY(followGeo.checkboxY),
                checked, Component.empty(), hovered, focused, editable, SetupUi.C_TEXT);
        int ly = contentToScreenY(followGeo.labelY);
        int color = !editable ? SetupUi.C_MUTED : (hovered || focused ? SetupUi.C_HI : SetupUi.C_TEXT);
        for (String line : followGeo.labelLines) {
            graphics.drawString(font, line, followGeo.labelX, ly, color, true);
            ly += font.lineHeight;
        }
    }

    private void renderFieldRow(GuiGraphics graphics, int field, int mouseX, int mouseY, boolean modal) {
        RowGeo rg = fieldGeo[field];
        if (rg == null) {
            return;
        }
        int rowY = contentToScreenY(field == FIELD_MIN ? minRowY : chanceRowY);
        int rowH = field == FIELD_MIN ? minRowH : chanceRowH;
        if (rowY + rowH < viewY || rowY > viewY + viewH) {
            return;
        }
        boolean editable = personalEditable();
        // 标签
        int ly = contentToScreenY(rg.labelY);
        for (String line : rg.labelLines) {
            graphics.drawString(font, line, rg.labelX, ly, editable ? SetupUi.C_TEXT : SetupUi.C_MUTED, true);
            ly += font.lineHeight;
        }
        // 单位
        String unit = field == FIELD_MIN
                ? Component.translatable("config.maid_self_talk.screen.player_settings.reuse.unit.min").getString()
                : "%";
        int unitY = contentToScreenY(rg.inputY) + (rg.inputH - font.lineHeight) / 2;
        graphics.drawString(font, unit, rg.unitX, unitY, editable ? SetupUi.C_MUTED : 0xFF777785, true);
        // 输入框边框
        int inputY = contentToScreenY(rg.inputY);
        boolean error = rg.errorText != null;
        boolean focused = fieldKey(field).equals(focusedKey);
        boolean hovered = !modal && mouseX >= rg.inputX && mouseX < rg.inputX + rg.inputW
                && mouseY >= inputY && mouseY < inputY + rg.inputH;
        int bg = editable ? SetupUi.C_INPUT : 0xFF23232C;
        int border;
        if (!editable) {
            border = 0xFF444453;
        } else if (error) {
            border = 0xFFFF7979;
        } else if (focused || hovered) {
            border = SetupUi.C_INPUT_FOCUS;
        } else {
            border = SetupUi.C_INPUT_BORDER;
        }
        graphics.fill(rg.inputX, inputY, rg.inputX + rg.inputW, inputY + rg.inputH, border);
        graphics.fill(rg.inputX + 1, inputY + 1, rg.inputX + rg.inputW - 1, inputY + rg.inputH - 1, bg);
        if (editable) {
            graphics.fill(rg.inputX + 2, inputY + 2, rg.inputX + rg.inputW - 2, inputY + 3, 0xFF10101B);
        }
        SettingsInputBox box = boxes[field];
        placeFieldBox(field);
        box.setTextColor(error ? 0xFFFFABA9 : 0xFFFFFFFF);
        box.setTextColorUneditable(0xFF9999AD);
        box.render(graphics, editable ? mouseX : -10000, editable ? mouseY : -10000, 0.0F);
        // 错误文本
        if (rg.errorText != null) {
            graphics.drawString(font, rg.errorText, rowX + 2, contentToScreenY(rg.errorY),
                    SetupUi.C_ERROR, true);
        }
    }

    private static String maidStateKey(String stateId) {
        if (ReuseConfigResponseMessage.MAID_ON.equals(stateId)) {
            return "config.maid_self_talk.screen.player_settings.reuse.state.on";
        }
        if (ReuseConfigResponseMessage.MAID_OFF.equals(stateId)) {
            return "config.maid_self_talk.screen.player_settings.reuse.state.off";
        }
        return "config.maid_self_talk.screen.player_settings.reuse.state.inherit";
    }

    // ===== 浮层提示 =====

    void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY,
                       int screenWidth, int screenHeight, boolean modal) {
        if (!sessionOpen || modal || !insideView(mouseX, mouseY)) {
            return;
        }
        layoutFromCurrent();
        // 文本输入聚焦时不在其上弹提示
        if (isTextInputFocused()) {
            for (int i = 0; i < 2; i++) {
                RowGeo rg = fieldGeo[i];
                if (rg == null) {
                    continue;
                }
                int top = contentToScreenY(rg.inputY);
                if (fieldKey(i).equals(focusedKey) && mouseX >= rg.inputX && mouseX < rg.inputX + rg.inputW
                        && mouseY >= top && mouseY < top + rg.inputH) {
                    return;
                }
            }
        }
        boolean labelHover = mouseX >= rowX && mouseX < rowX + rowW;

        if (overControl(globalGeo, mouseY) || (isOverRow(globalRowY, globalRowH, mouseY) && labelHover
                && !overControl(globalGeo, mouseY))) {
            List<Component> lines = overControl(globalGeo, mouseY)
                    ? lockedOr(helpGlobal()) : helpGlobal();
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return;
        }
        if (overControl(maidGeo, mouseY) || (isOverRow(maidRowY, maidRowH, mouseY) && labelHover
                && !overControl(maidGeo, mouseY))) {
            List<Component> lines = overControl(maidGeo, mouseY)
                    ? lockedOr(helpMaid()) : helpMaid();
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return;
        }
        if (isOverRow(followRowY, followRowH, mouseY) && labelHover) {
            List<Component> lines;
            String reason = followEditable() ? null : disabledReasonKey();
            if (reason == null && !playerParametersAllowed) {
                reason = "config.maid_self_talk.screen.player_settings.reuse.disabled.not_allowed";
            }
            if (reason != null) {
                lines = List.of(Component.translatable(reason));
            } else {
                lines = List.of(Component.translatable(
                        "config.maid_self_talk.screen.player_settings.reuse.follow.tooltip"));
            }
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return;
        }
        for (int i = 0; i < 2; i++) {
            RowGeo rg = fieldGeo[i];
            if (rg == null) {
                continue;
            }
            int top = contentToScreenY(rg.inputY);
            boolean overInput = mouseX >= rg.inputX && mouseX < rg.ctrlX + rg.ctrlW
                    && mouseY >= top && mouseY < top + rg.inputH;
            boolean overLabel = labelHover && isOverRow(i == FIELD_MIN ? minRowY : chanceRowY,
                    i == FIELD_MIN ? minRowH : chanceRowH, mouseY) && !overInput;
            if (!overInput && !overLabel) {
                continue;
            }
            List<Component> lines;
            String reason = personalDisabledReasonKey();
            if (overInput && reason != null) {
                lines = List.of(Component.translatable(reason));
            } else {
                lines = helpPersonal(i);
            }
            SetupUi.renderTooltip(graphics, font, lines, screenWidth, screenHeight, mouseX, mouseY);
            return;
        }
    }

    private boolean isOverRow(int contentY, int height, double mouseY) {
        int y = contentToScreenY(contentY);
        return mouseY >= y && mouseY < y + height;
    }

    private List<Component> lockedOr(List<Component> help) {
        String reason = disabledReasonKey();
        return reason == null ? help : List.of(Component.translatable(reason));
    }

    private List<Component> helpGlobal() {
        return List.of(Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.global.tooltip"));
    }

    private List<Component> helpMaid() {
        return List.of(Component.translatable(
                "config.maid_self_talk.screen.player_settings.reuse.maid_help", currentMaidNameForDisplay()));
    }

    private List<Component> helpPersonal(int field) {
        List<Component> lines = new ArrayList<>();
        String tipKey = field == FIELD_MIN
                ? "config.maid_self_talk.screen.player_settings.reuse.min_eligible.tooltip"
                : "config.maid_self_talk.screen.player_settings.reuse.hit_chance.tooltip";
        String rangeKey = field == FIELD_MIN
                ? "config.maid_self_talk.screen.player_settings.reuse.range.min_eligible"
                : "config.maid_self_talk.screen.player_settings.reuse.range.hit_chance";
        lines.add(Component.translatable(tipKey));
        lines.add(Component.translatable(rangeKey));
        return lines;
    }
}
