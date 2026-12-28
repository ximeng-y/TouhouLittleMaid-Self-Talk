package com.maidmod.selftalk.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * 无边框设置输入框：文字从框自身 Y 起绘制，原版点击判定也直接使用该坐标。
 * 文字垂直居中会让框体 Y 下移，因此把鼠标命中范围单独保存，避免上方区域失去定位能力。
 */
@OnlyIn(Dist.CLIENT)
final class SettingsInputBox extends EditBox {
    private int hitY = -1000;
    private int hitHeight;

    SettingsInputBox(Font font) {
        super(font, 0, -1000, 10, 16, Component.empty());
    }

    void setHitBounds(int hitY, int hitHeight) {
        this.hitY = hitY;
        this.hitHeight = Math.max(0, hitHeight);
    }

    @Override
    protected boolean clicked(double mouseX, double mouseY) {
        return this.active && this.visible
                && mouseX >= getX() && mouseX < getX() + getWidth()
                && mouseY >= hitY && mouseY < hitY + hitHeight;
    }
}
