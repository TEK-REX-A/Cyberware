package com.dsh.cyberware.mixin.client;

import com.dsh.cyberware.client.BerserkClientState;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 狂暴期间隐藏「身体状态」HUD。
 *
 * <p>1.21.1 的对应方法是 {@code renderPlayerHealth}（26.x 叫 {@code extractPlayerHealth}，
 * 参数是 {@code GuiGraphicsExtractor}）。javap 核对：
 * <pre>
 * private void renderPlayerHealth(net.minecraft.client.gui.GuiGraphics);
 * </pre>
 * 它一次画完生命、护甲、食物、氧气 —— 从这里整块掐掉，快捷栏、准星、聊天都还在。
 * 玩家看不到自己的血条，只能看狂暴进度条，这就是「身体感知被抑制」。
 *
 * <p>目标方法在 1.21.1 仍是「画」而不是 26.x 的「收集」阶段，所以这里取消的是绘制本身。
 */
@Mixin(Gui.class)
public class GuiMixin {

    @Inject(method = "renderPlayerHealth", at = @At("HEAD"), cancellable = true, require = 0)
    private void cyberware$hideBodyStatusWhileBerserk(GuiGraphics graphics, CallbackInfo ci) {
        try {
            if (BerserkClientState.active()) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // 装饰类功能失败不影响游戏
        }
    }
}
