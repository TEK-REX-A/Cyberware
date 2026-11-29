package com.dsh.cyberware.client.post;

import com.dsh.cyberware.Cyberware;
import com.dsh.cyberware.client.BerserkClientState;
import com.dsh.cyberware.client.ClientTimeDilation;
import com.dsh.cyberware.config.CyberwareConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.ComputeFovModifierEvent;

/**
 * 斯安威斯坦 · 屏幕后处理（边缘径向模糊 + 内侧压缩 + 色散）。
 *
 * <p>1.21.1 的资产布局（和 1.21.2+ / 26.x 完全不同，改了会加载失败）：
 * <ul>
 *   <li>{@code assets/cyberware/shaders/post/sandevistan.json} —— PostChain 链，
 *       {@code targets/passes(intarget, outtarget)} 老 schema；</li>
 *   <li>{@code assets/cyberware/shaders/program/post/*.json} —— 每个 pass 的“程序”定义
 *       （{@code vertex/fragment/attributes/samplers/uniforms}）；
 *       {@code EffectInstance} 用 {@code <ns>:<path>} 自动拼 {@code shaders/program/<path>.json|.vsh|.fsh}；</li>
 *   <li>{@code assets/cyberware/shaders/program/post/*.vsh|*.fsh} —— 真正的 GLSL。</li>
 * </ul>
 * 链的形状：读 {@code minecraft:main} → 写 {@code swap} → 再原样拷回 {@code minecraft:main}。
 *
 * <h3>1.21.1 的移植要点（和 26.x 的差别很大）</h3>
 * <ul>
 *   <li><b>没有 {@code getShaderManager()}</b>：26.x 用 {@code Minecraft#getShaderManager()}
 *       + 「链 id + 目标集合」拿 {@link PostChain}；1.21.1 是直接
 *       {@code new PostChain(textureManager, resourceManager, mainRenderTarget, id)} ——
 *       构造器吃 {@code TextureManager + ResourceProvider + RenderTarget + ResourceLocation}（javap 确认）。</li>
 *   <li><b>没有帧图</b>：26.x 的 {@code FrameGraphSetupEvent} / {@code LevelTargetBundle} /
 *       {@code chain.addToFrame(...)} 在 1.21.1 <b>全部不存在</b>（1.21.1 还是老的光栅直通）。
 *       1.21.1 的用法简单直接：{@code chain.resize(w,h)} 然后 {@code chain.process(partialTick)}，
 *       PostChain 自己拿构造器传进去的那个 target 当 {@code minecraft:main}。</li>
 *   <li><b>没有 UBO 热改</b>：26.x 的 {@code PostPass} 把 uniform 烤进 {@code GpuBuffer}，
 *       所以那边靠 accessor 换整块 buffer（{@code Std140Builder} + {@code GpuBuffer}）。
 *       1.21.1 的 {@code PostChain#setUniform(String, float)} 直接按名字改单个 uniform ——
 *       反过来要求 shader 里把 {@code CyberConfig} 这个 UBO 摊成
 *       <b>11 个独立的 {@code uniform float}</b>（见 {@code sandevistan_edge.fsh} 的注释）。</li>
 * </ul>
 *
 * <p>整段 try/catch：链没加载、shader 编译失败、驱动不支持 —— 任何一种都只意味着
 * <b>没有这个特效</b>，不该把游戏一起带走（一旦出错永久停用，避免每帧刷屏）。
 */
public final class SandevistanPostProcessor {

    /**
     * 后处理链的**完整资源路径**。
     *
     * <p>1.21.1 的 {@code PostChain.load} 直接 {@code resourceProvider.getResourceOrThrow(id)}，
     * 内部不做任何目录拼接（javap 确认：类里没有 "shaders" 之类的路径常量），
     * 所以这里必须写全 {@code shaders/post/sandevistan.json}；
     * 写成 {@code cyberware:sandevistan} 就是线上那条
     * {@code FileNotFoundException: cyberware:sandevistan}（后处理永久不生效）。
     */
    private static final ResourceLocation CHAIN_ID =
            ResourceLocation.fromNamespaceAndPath("cyberware", "shaders/post/sandevistan.json");

    // ---- 效果参数。TODO(主人填写): 这些是手感初值，按观感调 ----
    private static final float STRENGTH = 0.085F;
    private static final float BLUR_START = 0.06F;
    private static final float BLUR_FULL = 1.0F;
    private static final float WARP_AMOUNT = 0.28F;
    private static final float CHROMATIC = 0.0100F;
    /** 采样数别调太高 —— 全屏模糊在手机上很吃 GPU，10 次已经是性价比拐点 */
    private static final float SAMPLES = 10.0F;

    // ---- 淡入淡出（tick） ----
    private static final float FADE_IN_TICKS = 3.5F;
    private static final float FADE_OUT_TICKS = 12.0F;
    /** 强度变化小于这个值就不重传 uniform，省掉每帧的上传开销。 */
    private static final float UPLOAD_EPSILON = 0.02F;

    /** 激活时视野拉伸比例（0.28 = 视野 +28%）。速度感的主要来源。 */
    private static final float FOV_BOOST = 0.45F;
    /** FOV 收缩到位的时长（tick）。2.5 → 1.0：主人要「FOV 缩放加速」 */
    private static final float FOV_FADE_TICKS = 1.0F;

    /** 斯安威斯坦：冷青蓝 —— 压红、抬蓝，做出「高度冷静」的观感 */
    private static final float[] TINT_DILATION = {0.62F, 1.02F, 1.32F};
    /** 狂暴：红 */
    private static final float[] TINT_BERSERK = {1.38F, 0.52F, 0.50F};

    private static float intensity;
    private static float previousIntensity;
    private static float lastUploaded = -1.0F;
    private static long pulseStartTick;
    private static boolean wasActive;
    /** 一旦出错就永久停用，避免每帧刷屏。 */
    private static boolean disabled;

    private static float tintR = 0.62F;
    private static float tintG = 1.02F;
    private static float tintB = 1.32F;

    /** FOV 专用的平滑值（4 tick 到位），与滤镜强度解耦 */
    private static float fovIntensity;

    private static boolean diagnosed;
    private static boolean chainMissingLogged;

    /**
     * 调试开关：{@code -Dcyberware.postdebug=true} 时把强度顶到 1.0、BlurStart 顶到 0.0，
     * 让整屏都被效果覆盖 —— 专门给主人肉眼验证「这条链到底有没有出画面」用。
     *
     * <p>为什么要它：后处理的失败模式有三种（链加载失败 / shader 编译失败 / 参数太弱），
     * 前两种日志能看出来，第三种只能肉眼看。打开这个开关后如果屏幕出现明显的径向模糊+色散，
     * 就证明链和 shader 都是好的，剩下的只是参数问题。正式游玩不要开。
     */
    private static final boolean DEBUG_FORCE = Boolean.getBoolean("cyberware.postdebug");

    /**
     * 链加载失败后的**重试节流**（毫秒）。
     *
     * <p>旧代码里 {@code chain} 恒为 null 时会**每帧**重新 new PostChain（= 读 3 个资源 +
     * 解析 2 份 json + 抛一次异常），而这条链一旦坏掉就是永久坏掉 —— 于是每帧白烧一次 CPU。
     * 真机上「一开斯安威斯坦就掉帧」有它一份。失败后至少隔这么久才再试一次。
     */
    private static final long CHAIN_RETRY_MS = 1000L;
    /** 上次失败的时刻（0 = 还没失败过 / 已恢复正常）。 */
    private static long chainFailAt;
    /** 累计失败次数（写进日志，主人下次的日志里能看出是不是每帧都在重试）。 */
    private static long chainFailCount;
    /** 一次性诊断：链加载成功（真机日志里能直接看到断点是否已通）。 */
    private static boolean chainLoadedLogged;
    /** 一次性诊断：因为强度不足而早退（配 {@link #diagnosed} 一起看，能区分「没跑」和「跑了没强度」）。 */
    private static boolean idleSkipLogged;

    /**
     * 自己持有的后处理链。
     *
     * <p>// FIXME-1.21.1: 1.21.1 的 PostChain <b>没有</b>全局注册表（26.x 的
     * {@code ShaderManager} 才有），所以要自己在第一次渲染时 new，并在窗口尺寸变化时
     * {@code resize}。窗口最小化时宽高可能是 0，那种情况跳过（下一帧再来）。
     * 资源包重载（F3+T）后链里的 shader 不会自动重编 —— 这里不处理，
     * 真机确认是否需要在 {@code ResourceManagerReloadEvent} 里 close + 置 null。
     */
    private static PostChain chain;
    private static int chainWidth = -1;
    private static int chainHeight = -1;

    private SandevistanPostProcessor() {
    }

    /**
     * 激活时把 FOV 拉大：视野变宽 = 速度感。
     *
     * <p>用 NeoForge 的 {@link ComputeFovModifierEvent} 乘在原有修正值上，
     * 这样疾跑、瞄准、水下等原版修正不会被覆盖掉。
     */
    public static void onComputeFov(ComputeFovModifierEvent event) {
        if (fovIntensity <= 0.01F) {
            return;
        }
        event.setNewFovModifier(event.getNewFovModifier() * (1.0F + FOV_BOOST * fovIntensity));
    }

    /**
     * FOV 修正的「纯函数」版本。
     *
     * <p>给 {@code mixin/client/AbstractClientPlayerMixin} 用（那里把 {@code getFieldOfViewModifier()}
     * 的返回值过一道再返回）。与 {@link #onComputeFov} 同一条曲线，两条路都安全
     * （重复乘不会发生：那边走 mixin，这边走 NeoForge 事件，团队只会二选一）。
     */
    public static float applyFovModifier(float original) {
        if (fovIntensity <= 0.01F) {
            return original;
        }
        return original * (1.0F + FOV_BOOST * fovIntensity);
    }

    /** 客户端每 tick 调一次：把强度朝目标值推进。 */
    public static void tick() {
        previousIntensity = intensity;
        Minecraft minecraft = Minecraft.getInstance();
        // 两个效果共用同一条后处理链：强度取更强的一方，色调由主导者在决定
        boolean dilation = minecraft.level != null && ClientTimeDilation.ratioNow() > 0.01F;
        float berserkIntensity = BerserkClientState.intensity();
        boolean berserk = berserkIntensity > 0.01F;
        boolean active = dilation || berserk;

        float step = active ? 1.0F / FADE_IN_TICKS : 1.0F / FADE_OUT_TICKS;
        intensity = Mth.clamp(intensity + (active ? step : -step), 0.0F, 1.0F);

        float[] want = (berserk && berserkIntensity >= (dilation ? 1.0F : 0.0F))
                ? TINT_BERSERK : TINT_DILATION;
        tintR = want[0];
        tintG = want[1];
        tintB = want[2];

        // FOV 单独一条曲线：8 tick 内拉到位，结束时同样 8 tick 收回
        float fovStep = 1.0F / FOV_FADE_TICKS;
        fovIntensity = Mth.clamp(fovIntensity + (active ? fovStep : -fovStep), 0.0F, 1.0F);

        if (active && !wasActive) {
            // 退出世界时 level 会是 null，这里必须判空（之前漏了，日志里一串 NPE）
            pulseStartTick = minecraft.level == null ? 0L : minecraft.level.getGameTime();
        }
        wasActive = active;
    }

    /**
     * 换世界时清掉与本世界绑定的渲染状态（由 {@code CyberwareClient} 在检测到 Level 变化时调用）。
     *
     * <p>为什么要清：{@code pulseStartTick} 与上传给 shader 的 {@code gameTime} 都是**绝对游戏刻**，
     * 新世界又从 0 开始；而 {@code intensity / previousIntensity / fovIntensity} 是上一世界的
     * 残留值 —— 不清的话进新世界的第一帧会以旧强度闪一下屏幕特效。
     *
     * <p>**故意不清**这三个：
     * <ul>
     *   <li>{@code disabled}　—— 一次出错永久停用（清了会反复尝试已经坏掉的链）</li>
     *   <li>{@code diagnosed} / {@code chainMissingLogged}　—— 一次性日志去重标志（清了会刷屏）</li>
     * </ul>
     * 也不 close {@link #chain}：它跟世界无关，重进世界继续用同一条（尺寸变化由 resize 兜）。
     */
    public static void resetWorldState() {
        intensity = 0.0F;
        previousIntensity = 0.0F;
        fovIntensity = 0.0F;
        pulseStartTick = 0L;
        wasActive = false;
        lastUploaded = -1.0F;
    }

    /**
     * 世界画完、GUI 还没开始画的时候，自己把后处理链跑一遍。
     *
     * <p>调用点：{@code mixin/client/GameRendererMixin}（原版 {@code doEntityOutline()} 之后）。
     *
     * <p><b>1.21.1 没有 {@code PostChain#process(target, allocator)}，只有
     * {@code process(float partialTick)}</b> —— 目标就是构造时传进来的主渲染目标，
     * 不需要外部分配器（所以这个方法也<b>不再收参数</b>；调用方的
     * {@code this.resourcePool} 是 26.x 的字段，1.21.1 的 GameRenderer 里不存在）。
     */
    public static void applyPostProcess() {
        if (disabled || !CyberwareConfig.POST_EFFECT_ENABLED.get()) {
            return;
        }
        try {
            if (DEBUG_FORCE) {
                intensity = 1.0F;      // -Dcyberware.postdebug=true：不激活也全强度出画面
            }
            if (intensity <= 0.001F) {
                if (!idleSkipLogged) {
                    idleSkipLogged = true;
                    Cyberware.LOGGER.info("[cyberware][diag] 后处理早退: 强度未达阈值（特效关闭期属正常）");
                }
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            PostChain activeChain = ensureChain(minecraft);
            if (activeChain == null) {
                return;
            }
            if (!diagnosed) {
                diagnosed = true;
                Cyberware.LOGGER.info("[cyberware] 后处理已在原版执行点运行, intensity={}", intensity);
            }
            upload(activeChain, intensity, minecraft.level == null ? 0L : minecraft.level.getGameTime());
            activeChain.process(minecraft.getTimer().getGameTimeDeltaPartialTick(false));
        } catch (Throwable t) {
            disabled = true;
            Cyberware.LOGGER.warn("[cyberware] 后处理已停用（{}）", t.toString());
        }
    }

    /** 拿（必要时新建 / 改尺寸）后处理链；失败返回 {@code null} 并只记一次日志。 */
    private static PostChain ensureChain(Minecraft minecraft) {
        int width = minecraft.getWindow().getWidth();
        int height = minecraft.getWindow().getHeight();
        if (width <= 0 || height <= 0) {
            return null;                                  // 最小化：这一帧不画
        }
        if (chain == null) {
            long nowMs = System.currentTimeMillis();
            if (chainFailAt != 0L && nowMs - chainFailAt < CHAIN_RETRY_MS) {
                return null;          // 刚失败过：这一帧不重试（见 CHAIN_RETRY_MS 注释）
            }
            try {
                chain = new PostChain(minecraft.getTextureManager(), minecraft.getResourceManager(),
                        minecraft.getMainRenderTarget(), CHAIN_ID);
                chain.resize(width, height);
                chainWidth = width;
                chainHeight = height;
                chainFailAt = 0L;
                if (!chainLoadedLogged) {
                    chainLoadedLogged = true;
                    Cyberware.LOGGER.info("[cyberware][diag] 后处理链已加载: cyberware:shaders/post/sandevistan.json");
                }
            } catch (Throwable t) {
                chainFailAt = nowMs;
                chainFailCount++;
                if (!chainMissingLogged) {
                    chainMissingLogged = true;
                    Cyberware.LOGGER.warn("[cyberware] PostChain 加载失败，后处理不会生效"
                            + "（check assets/cyberware/shaders/post/sandevistan.json 与 "
                            + "assets/cyberware/shaders/program/post/*.json；"
                            + "之后每 " + CHAIN_RETRY_MS + "ms 最多重试一次）", t);
                }
                return null;
            }
        } else if (width != chainWidth || height != chainHeight) {
            chain.resize(width, height);
            chainWidth = width;
            chainHeight = height;
        }
        return chain;
    }

    /**
     * 把当前强度与色调推进 shader。
     *
     * <p>1.21.1 是「按名字改单个 float uniform」（{@code PostChain#setUniform(String, float)}），
     * 所以名字必须与 {@code sandevistan_edge.fsh} 里的 {@code uniform float} 一字不差。
     * 顺序无所谓，但这里保持与 26.x 的 UBO 布局一致，便于对照。
     */
    private static void upload(PostChain chain, float value, long gameTime) {
        if (Math.abs(value - lastUploaded) < UPLOAD_EPSILON && lastUploaded >= 0.0F) {
            return;
        }
        lastUploaded = value;

        float pulse = (gameTime % 40L) / 40.0F;
        chain.setUniform("Intensity", value);
        chain.setUniform("Strength", STRENGTH);
        // 调试模式下 BlurStart = 0 → 整屏都在效果区里（含屏幕中心），肉眼最好认
        chain.setUniform("BlurStart", DEBUG_FORCE ? 0.0F : BLUR_START);
        chain.setUniform("BlurFull", BLUR_FULL);
        chain.setUniform("WarpAmount", WARP_AMOUNT);
        chain.setUniform("Chromatic", CHROMATIC);
        chain.setUniform("Samples", SAMPLES);
        chain.setUniform("Pulse", pulse);
        chain.setUniform("TintR", tintR);
        chain.setUniform("TintG", tintG);
        chain.setUniform("TintB", tintB);
    }
}
