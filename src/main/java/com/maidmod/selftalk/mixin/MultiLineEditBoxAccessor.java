package com.maidmod.selftalk.mixin;

import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 只读访问原版 {@code MultiLineEditBox.textField}。
 * <p>
 * 用途：宽度变化重建 Prompt 输入框时，从旧控件读取当前文本光标与选区锚点；
 * 原版内部文本宽度不可变，重建是获得正确换行宽度的唯一途径。
 */
@Mixin(value = MultiLineEditBox.class, remap = false)
public interface MultiLineEditBoxAccessor {

    @Accessor(value = "textField", remap = false)
    MultilineTextField maid_self_talk$textField();
}
