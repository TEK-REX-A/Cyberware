package com.dsh.cyberware.mixin.client;

import net.minecraft.client.renderer.PostPass;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 取出 {@link PostPass} 的自定义 uniform 缓冲表 —— <b>1.21.1 没有这套东西，本 Mixin 是空壳</b>。
 *
 * <p>原来（26.x）的做法：{@code PostPass} 在构造时把 uniform 烤进
 * {@code com.mojang.blaze3d.buffers.GpuBuffer}，之后没有任何 setter；拿到
 * {@code customUniforms} 这张表才能用新 buffer 顶替旧的，从而让「强度随激活进度平滑变化」。
 *
 * <pre>
 * // FIXME-1.21.1: 1.21.1 里没有 com.mojang.blaze3d.buffers 包（GpuBuffer 是 26.x 的 API），
 * // PostPass 的字段只有 effect / inTarget / outTarget / auxAssets / auxNames /
 * // auxWidths / auxHeights / shaderOrthoMatrix / filterMode（javap 核对），压根没有 customUniforms。
 * // 1.21.1 的等价能力是 PostChain#setUniform(String, float)：按名字改单个 uniform。
 * // client/post/SandevistanPostProcessor.java:263-273 已经走这条路
 * // （chain.setUniform("Intensity", …) 等），所以这条访问器不再需要接入点，
 * // 功能并未失效 —— 只是换了入口。
 * // 保留这个类名是为了不动 cyberware.mixins.json 里的 "client.PostPassAccessor" 条目。
 * </pre>
 */
@Mixin(PostPass.class)
public interface PostPassAccessor {
}
