package com.dsh.cyberware.mixin.client;

import com.dsh.cyberware.client.WeatherTickClock;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 时间减缓时让雨雪也慢下来。
 *
 * <p><b>1.21.1 的挂载点换了类</b>：26.x 的 {@code net.minecraft.client.renderer.WeatherEffectRenderer}
 * 是 1.21.2+ 才从 {@link LevelRenderer} 里拆出来的独立类，1.21.1 <b>整个类不存在</b>；
 * 雨雪渲染在 1.21.1 是 {@code LevelRenderer} 的私有方法（javap 核对，全类只有这一处雨雪绘制）：
 * <pre>
 * private void renderSnowAndRain(net.minecraft.client.renderer.LightTexture, float, double, double, double);
 * public  void tickRain(net.minecraft.client.Camera);
 * </pre>
 * 类名保留（{@code WeatherEffectRendererMixin}）只为不在 {@code cyberware.mixins.json} 里改名，
 * {@code @Mixin} 目标指向 1.21.1 真实存在的 {@link LevelRenderer}。
 *
 * <p><b>关键仍是「两个量一起改」</b>：
 * <ul>
 *   <li>{@code partialTick} —— 方法的 float 参数（argsOnly index=2）用 {@link ModifyVariable}；</li>
 *   <li>{@code ticks} —— 1.21.1 不再是参数，而是 {@code LevelRenderer.ticks} 字段
 *       （javap：{@code private int ticks;} descriptor {@code I}；在 {@code renderSnowAndRain}
 *       字节码里被 {@code getfield} 读 3 次，偏移 12 / 122 / 452），用 MixinExtras
 *       {@link ModifyExpressionValue} 拦截这 3 处读。</li>
 * </ul>
 * 只改其中一个的话，另一个仍按原速走，雨滴就会「不动 → 跳一格」地一顿一顿。
 */
@Mixin(LevelRenderer.class)
public class WeatherEffectRendererMixin {

    private static final String RAIN = "renderSnowAndRain(Lnet/minecraft/client/renderer/LightTexture;FDDD)V";

    /** 小数部分：直接把调用者传进来的 partialTick 换成虚拟时间的。 */
    @ModifyVariable(method = RAIN, at = @At("HEAD"), argsOnly = true, index = 2, require = 0)
    private float cyberware$slowWeatherPartial(float partialTick) {
        try {
            return WeatherTickClock.virtualPartialPart(partialTick, partialTick);
        } catch (Throwable ignored) {
            return partialTick; // 装饰类功能失败不影响游戏
        }
    }

    /**
     * 整数部分：{@code this.ticks} 的三处读取统一换成虚拟刻。
     *
     * <p>真实 partialTick 尚未在本注入里生效（两个注入谁先跑由 Mixin 决定，不能互相依赖），
     * 所以取整时按 0 估算 —— 与 26.x 版 {@code virtualTickPart(ticks, 0.0F)} 的取舍一致。
     */
    @ModifyExpressionValue(
            method = RAIN,
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/LevelRenderer;ticks:I"),
            require = 0)
    private int cyberware$slowWeatherTicks(int ticks) {
        try {
            return WeatherTickClock.virtualTickPart(ticks, 0.0F);
        } catch (Throwable ignored) {
            return ticks;
        }
    }
}
