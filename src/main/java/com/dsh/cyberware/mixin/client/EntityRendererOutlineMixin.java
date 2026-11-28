package com.dsh.cyberware.mixin.client;

import com.dsh.cyberware.Cyberware;
import com.dsh.cyberware.core.CyberwareInstallation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.FastColor;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * <b>义眼敌我识别描边</b> —— 装了歧路司义眼的玩家，看生物时按关系套一层描边色：
 * <ul>
 *   <li><b>绿</b> {@link #CYBERWARE_FRIENDLY} = 友好：同一队伍，或属于你的驯服生物</li>
 *   <li><b>黄</b> {@link #CYBERWARE_NEUTRAL}  = 中立：其余一切生物（动物、村民、未结盟玩家……）</li>
 *   <li><b>红</b> {@link #CYBERWARE_HOSTILE}  = 敌对：原版 {@link Enemy} 标记，或正把你当目标的中立怪</li>
 * </ul>
 *
 * <h2>注入点：26.x 的写法在 1.21.1 整类不存在</h2>
 * <p>26.x 注入的是 {@code EntityRenderer#extractRenderState(T, S, float)} 的 {@code TAIL}，
 * 往 {@code state.outlineColor} 里写关系色：
 * <pre>
 * public void extractRenderState(T, S, float)
 *   descriptor: (Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V
 * </pre>
 * 1.21.1 <b>没有</b> {@code EntityRenderState}、没有 {@code extractRenderState}、没有 {@code outlineColor} 字段，
 * 所以目标方法本身就不存在。<b>1.21.1 改为</b>注入
 * {@code EntityRenderDispatcher#render(...)} 的 {@code HEAD}：
 * <pre>
 * public &lt;E extends Entity&gt; void render(E, double, double, double, float, float, PoseStack, MultiBufferSource, int)
 *   descriptor: (Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V
 * </pre>
 * 这是「一个实体即将被画出来」的<b>唯一必经之路</b>（{@code LevelRenderer.renderEntity} 直接转调它），
 * 而且第 8 个实参 {@code buffer} 会告诉我们<b>当前是哪一趟</b>。
 *
 * <h2>1.21.1 的发光/描边机制（javap -p -c 逐条核对，不是猜的）</h2>
 * {@code LevelRenderer} 在渲染每个实体前做了这件事：
 * <pre>
 *   if (shouldShowEntityOutlines() &amp;&amp; minecraft.shouldEntityAppearGlowing(entity)) {
 *       OutlineBufferSource obs = renderBuffers.outlineBufferSource();
 *       buffer = obs;                                     // ← 这一趟的 buffer 就是它
 *       int teamColor = entity.getTeamColor();
 *       obs.setColor(red(teamColor), green(teamColor), blue(teamColor), 255);
 *   } else {
 *       buffer = 正常实体缓冲;                              // ← 不透明主通道
 *   }
 *   renderEntity(entity, x, y, z, partialTick, poseStack, buffer);   // → dispatcher.render(...)
 * </pre>
 * 也就是说描边色是<b>每个实体、每帧、就在 {@code dispatcher.render} 之前</b>设好的，
 * 我们在 {@code HEAD} 把它改成关系色即可 —— 时机天然正确，不需要另找位置。
 *
 * <h2>资格：为什么还要动 {@code glowing} 标记</h2>
 * 上面那个 {@code if} 的第一半是 {@code minecraft.shouldEntityAppearGlowing(entity)}，其实现是：
 * <pre>
 *   entity.isCurrentlyGlowing()
 *     || (player != null &amp;&amp; player.isSpectator() &amp;&amp; options.keySpectatorOutlines.isDown()
 *         &amp;&amp; entity.getType() == EntityType.PLAYER)
 * </pre>
 * 也就是<b>普通生存玩家看不到任何描边</b>——不发光的实体压根进不了 outline 那一趟。
 * 26.x 靠 {@code state.outlineColor != 0} 让 {@code appearsGlowing()} 变真，从而让整条管线跑起来；
 * 1.21.1 的等价开关只有 {@code Entity#setGlowingTag(boolean)}（客户端侧 flag，{@code isCurrentlyGlowing()} 读的就是它）。
 * 所以：
 * <ul>
 *   <li>在<b>不透明主通道</b>（{@code buffer} 不是 {@link OutlineBufferSource}）里，
 *       给「该描边的生物」打上 {@code setGlowingTag(true)}，并记进 {@link #CLAIMED}；</li>
 *   <li>在<b>描边通道</b>里，把 {@link OutlineBufferSource#setColor(int,int,int,int) 颜色}换成关系色。</li>
 * </ul>
 * {@code setGlowingTag} 只写实体的共享 flag（{@code entityData}），<b>不发包</b>、不影响服务端、不影响碰撞与AI；
 * 它带来的「穿墙可见」正是义眼透视描边本来的意图。
 *
 * <p><b>FIXME-1.21.1（已知偏差，可接受但需记录）</b>：
 * <ol>
 *   <li>描边只会在 {@code shouldShowEntityOutlines()} 为真时出现，即<b>光影/描边后处理管线可用时</b>
 *       （非全景模式、{@code entityTarget}/{@code entityEffect} 已创建、{@code player} 非空）。
 *       原版发光怪本来也受这条限制，不属于我们引入的退化。</li>
 *   <li>我们<b>只加</b>发光标记，绝不替玩家摘掉原版发光（光谱箭/队伍发光）；只有「本来不发光、被我们加上」的
 *       实体会在玩家摘掉义眼时被清掉（{@link #CLAIMED} + {@code releaseAll}）——见 {@code cyberware$releaseAll}。</li>
 *   <li>标记是按「看得见的实体」逐帧补的：玩家摘掉义眼后，只有走到 {@code dispatcher.render} 才会触发清标记，
 *       而且清的是<b>全部</b>我们加过的实体（{@link #CLAIMED} 全量遍历），不会漏。</li>
 * </ol>
 *
 * <h2>安全措施</h2>
 * <ul>
 *   <li>{@code require = 0}：匹配不到就安静跳过（{@code injectors.defaultRequire = 1} 的教训），
 *       最坏结果只是「没有描边」，绝不会因为注入失败黑屏。</li>
 *   <li>整段 {@code try/catch(Throwable)}：渲染线程抛异常 = 当场崩客户端，
 *       装饰性功能不该让玩家买单。异常只记一次日志。</li>
 *   <li>认类型判断「是不是本地玩家」（{@code target != viewer}），不靠坐标 ——
 *       监守者贴脸不会骗到我们。</li>
 * </ul>
 *
 * <p><b>未真机验证</b>：本类只保证编译通过；注入是否真的命中必须以真机日志为准
 * （关键字 {@code Mixin apply ... failed} / {@code InvalidInjectionException} / {@code Invalid name:}）。
 */
@Mixin(EntityRenderDispatcher.class)
public class EntityRendererOutlineMixin {

    /** 友好 · 绿 */
    private static final int CYBERWARE_FRIENDLY = 0xFF34D058;
    /** 中立 · 黄 */
    private static final int CYBERWARE_NEUTRAL = 0xFFFFCC00;
    /** 敌对 · 红 */
    private static final int CYBERWARE_HOSTILE = 0xFFFF3B30;

    /**
     * 装了这些型号中的任意一件，就启用敌我识别描边（面部槽的歧路司义眼系列）。
     *
     * <p><b>每条 id 的状态（0.3.12 逐条核对，当前 135 条生效定义）</b>：
     * <ul>
     *   <li><b>已注册 · 生效（6 条）</b>：{@code kiroshi_optics_bare}、{@code kiroshi_optics}、
     *       {@code kiroshi_optics_combined}、{@code kiroshi_optics_hunter}、
     *       {@code kiroshi_optics_wallhack}、{@code iconic_advanced_kiroshi_optics_bare}</li>
     *   <li><b>暂未注册 · 故意保留（2 条）</b>：{@code kiroshi_optics_piercing}（歧路司义眼追猎）与
     *       {@code kiroshi_optics_sensor}（歧路司义眼警戒）。这两个型号因为<b>没有贴图素材</b>，
     *       定义在 {@code CyberwareDefinitions.java} 里被整块注释掉、不在当前 135 条生效定义中
     *       （见 {@code ASSET-MISSING.txt} 第 6、7 条），所以这两条在这里 {@code has()} 恒为 false、
     *       永远不会命中。</li>
     * </ul>
     *
     * <p><b>为什么不把这两行删掉（方案 A 的理由）</b>：它们不是 bug，是「等素材」。留着，将来素材补齐、
     * 定义恢复注册时白名单不需要再改一次——改定义表的人不一定会想到回来改这个渲染 mixin；
     * 代价仅仅是每帧多两次必然为 false 的 {@code has()} 查询。反过来，删掉省下两行，
     * 换来的是「恢复注册后描边悄悄不生效」这种难查的问题，不划算。
     *
     * <p>{@code mask_cw_plus_plus}（行为特征脸板）虽然也是 {@code CyberwareSlot.FACE}，
     * 但它是脸板不是眼睛，<b>故意不在白名单里</b>。
     */
    private static final String[] CYBERWARE_OPTICS_IDS = {
        "kiroshi_optics_bare",
        "kiroshi_optics",
        "kiroshi_optics_combined",
        "kiroshi_optics_hunter",
        // 待素材：定义已被整块注释、暂不注册（ASSET-MISSING.txt #6；CyberwareDefinitions.java 0.3.12 时点约 601-607 行）
        // 保留此条：素材补齐、定义恢复注册后自动生效，本文件无需再改
        "kiroshi_optics_piercing",
        // 待素材：定义已被整块注释、暂不注册（ASSET-MISSING.txt #7；CyberwareDefinitions.java 0.3.12 时点约 609-615 行）
        // 保留此条：素材补齐、定义恢复注册后自动生效，本文件无需再改
        "kiroshi_optics_sensor",
        "kiroshi_optics_wallhack",
        "iconic_advanced_kiroshi_optics_bare"
    };

    /** 渲染线程异常只报一次，避免每帧刷屏把日志冲爆 */
    private static boolean cyberware$outlineErrorLogged;

    /**
     * 被我们<b>主动加上</b>发光标记的实体 —— 摘义眼时要能原样摘回来。
     *
     * <p>只存「本来不发光、由我们点亮」的那些：原版发光（光谱箭、队伍发光）绝不进这个集合，
     * 所以清理时不会误伤。{@link WeakHashMap} 的键是实体本身：实体卸载/被回收后自然出集合。
     *
     * <p>只在渲染线程访问（1.21.1 渲染就在主线程），因此不需要额外加锁。
     */
    private static final Set<Entity> CLAIMED = Collections.newSetFromMap(new WeakHashMap<>());

    @Inject(
        // ⚠ 方法名与左括号之间绝对不能有冒号（javap 显示用的冒号不是描述符的一部分）
        method = "render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
        at = @At("HEAD"),
        require = 0
    )
    private void cyberware$applyFriendFoeOutline(
            Entity entity,
            double x,
            double y,
            double z,
            float rotationYaw,
            float partialTicks,
            PoseStack poseStack,
            MultiBufferSource buffer,
            int packedLight,
            CallbackInfo ci) {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            LocalPlayer viewer = minecraft == null ? null : minecraft.player;
            if (viewer == null || entity == null) {
                return;
            }
            // 1) 没装义眼：把我们点亮的实体全部摘回去（集合通常是空的，开销≈0）
            if (!cyberware$hasOptics(viewer)) {
                cyberware$releaseAll();
                return;
            }
            // 2) 自己和「不是生物」的实体不描边：掉落物/箭矢/矿车/画框套一圈纯属刷屏
            if (!(entity instanceof LivingEntity target) || target == viewer) {
                return;
            }
            if (buffer instanceof OutlineBufferSource outline) {
                // 3) 描边通道：把 LevelRenderer 刚设好的队伍色换成关系色
                int color = cyberware$relationColor(target, viewer);
                outline.setColor(
                        FastColor.ARGB32.red(color),
                        FastColor.ARGB32.green(color),
                        FastColor.ARGB32.blue(color),
                        255);
            } else {
                // 4) 不透明主通道：补「发光资格」，否则普通生存玩家根本进不了描边通道
                cyberware$claimGlow(target);
            }
        } catch (Throwable t) {
            if (!cyberware$outlineErrorLogged) {
                cyberware$outlineErrorLogged = true;
                Cyberware.LOGGER.warn("[cyberware] 义眼敌我识别描边失败，已跳过（不影响游戏本体渲染）", t);
            }
        }
    }

    /**
     * 给「本来不发光」的生物打上发光标记，让 1.21.1 的描边通道愿意画它。
     *
     * <p>已经发光的（光谱箭、队伍发光、观察者模式快捷键）<b>不接管</b>：不打标记、也不记进
     * {@link #CLAIMED}，这样 {@link #cyberware$releaseAll()} 永远不会误摘原版发光。
     */
    private static void cyberware$claimGlow(LivingEntity target) {
        if (target.hasGlowingTag()) {
            return;
        }
        target.setGlowingTag(true);
        CLAIMED.add(target);
    }

    /** 摘义眼（或退出世界）后，把我们点亮的实体恢复成不发光。 */
    private static void cyberware$releaseAll() {
        if (CLAIMED.isEmpty()) {
            return;
        }
        for (Entity claimed : new java.util.ArrayList<>(CLAIMED)) {
            if (claimed != null) {
                claimed.setGlowingTag(false);
            }
        }
        CLAIMED.clear();
    }

    /**
     * 关系 → 颜色。
     *
     * <p>顺序有意义：先判「同盟」（同队/宠物），再判「敌对」，剩下的都算中立。
     * 未结盟的玩家按<b>中立</b>处理而不是敌对——服务器上大多数人不在一队，
     * 一律标红等于没信息，还会误导玩家对队友开枪。
     */
    private static int cyberware$relationColor(LivingEntity target, Player viewer) {
        if (viewer.isAlliedTo(target)) {
            return CYBERWARE_FRIENDLY;
        }
        if (target instanceof Enemy) {
            return CYBERWARE_HOSTILE;
        }
        if (target instanceof Mob mob && mob.getTarget() == viewer) {
            // 僵尸骷髅之外的「中立怪」被激怒后会把玩家设成目标，这里一并标红
            return CYBERWARE_HOSTILE;
        }
        return CYBERWARE_NEUTRAL;
    }

    /**
     * 本地玩家身上有没有装义眼。
     *
     * <p>走 <b>core 侧查询 API</b>：{@code CyberwareInstallation.has(Player, String)}
     * （内部用 {@code getExistingDataOrNull}，不存在的玩家不会被动创建空表，且永不返回 null）。
     * 本类<b>不实现任何玩家存储层</b>——存储与查询全在 core，这里只是调用方。
     *
     * <p>注意：附件是 {@code .sync(...)} 到客户端的，但 NeoForge 只把玩家自己的 Attachment
     * 同步给该玩家的客户端，所以这里只能可靠地查询<b>本地玩家自己</b>装了什么——
     * 本功能恰好只需要这一点。
     */
    private static boolean cyberware$hasOptics(Player viewer) {
        for (String id : CYBERWARE_OPTICS_IDS) {
            if (CyberwareInstallation.has(viewer, id)) {
                return true;
            }
        }
        return false;
    }
}
