package com.dsh.cyberware.client;

import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.LivingEntity;

/**
 * 复刻原版 {@code LivingEntityRenderer} 渲染顺序要用到的几个 <b>protected</b> 成员。
 *
 * <p>残影（{@link AfterimageRenderer}）和超频轮廓（{@link OverclockWireframe}）都要
 * 「把同一个模型再画一次」，而 1.21.1 原版的顺序是（javap 反编译
 * {@code LivingEntityRenderer#render} 逐条核对过）：
 * <pre>
 *   poseStack.scale(scale, scale, scale);
 *   setupRotations(entity, poseStack, ageInTicks, bodyRot, partialTick, scale);
 *   poseStack.scale(-1, -1, 1);              // 模型是上下反的，漏了会倒立
 *   scale(entity, poseStack, partialTick);   // 玩家是 0.9375 那层
 *   poseStack.translate(0, -1.501, 0);
 * </pre>
 *
 * <h3>为什么用反射而不是项目里的 mixin accessor</h3>
 * 项目里本来有 {@code mixin/client/LivingEntityRendererAccessor}，但它属于 {@code mixin/} 包
 * （不是 client 子任务的负责范围），而且那里的签名还是 26.x 的
 * {@code LivingEntityRenderState} 版本。这里用**一次性的** MethodHandle / Field 缓存
 * （类加载时解析一次，之后只有 invoke 开销），让 client 包不依赖别人的文件能否编译。
 *
 * <p>// FIXME-1.21.1: 反射解析失败时**不崩、不静默**：打一条日志并跳过那一步
 * （少一层朝向旋转 / 少一层 0.9375 缩放 / 不画图层），残影与轮廓仍然会出来。
 * 后续若把 accessor 改成 1.21.1 签名，可把本类整个删掉换成直接调用。
 */
final class EntityRenderHooks {

    private static final AtomicBoolean REFLECT_LOGGED = new AtomicBoolean(false);

    /**
     * {@code LivingEntityRenderer#setupRotations(T, PoseStack, float ageInTicks, float bodyRot,
     * float partialTick, float scale)}。
     */
    private static final MethodHandle SETUP_ROTATIONS =
            findMethod("setupRotations", PoseStack.class, float.class, float.class, float.class, float.class);

    /** {@code LivingEntityRenderer#scale(T, PoseStack, float partialTick)}（PlayerRenderer 里是 0.9375）。 */
    private static final MethodHandle SCALE = findMethod("scale", PoseStack.class, float.class);

    /** {@code LivingEntityRenderer#layers}。 */
    private static final Field LAYERS = findField("layers");

    private EntityRenderHooks() {
    }

    /** {@code setupRotations(...)}：按身体朝向转，睡姿/游泳/死亡各有分支，所以直接借用原版。 */
    static void setupRotations(LivingEntityRenderer<?, ?> renderer, LivingEntity entity, PoseStack poseStack,
                               float ageInTicks, float bodyRot, float partialTick, float scale) {
        if (SETUP_ROTATIONS == null) {
            fail("setupRotations");
            return;
        }
        try {
            SETUP_ROTATIONS.invoke(renderer, entity, poseStack, ageInTicks, bodyRot, partialTick, scale);
        } catch (Throwable t) {
            fail("setupRotations: " + t);
        }
    }

    /** {@code scale(...)}：玩家那 0.9375 的缩放（原版 {@code PlayerRenderer#scale}）。 */
    static void scale(LivingEntityRenderer<?, ?> renderer, LivingEntity entity, PoseStack poseStack,
                      float partialTick) {
        if (SCALE == null) {
            fail("scale");
            return;
        }
        try {
            SCALE.invoke(renderer, entity, poseStack, partialTick);
        } catch (Throwable t) {
            fail("scale: " + t);
        }
    }

    /** 渲染器挂着的图层表（护甲、披风……）；取不到返回 {@code null}。 */
    @SuppressWarnings("unchecked")
    static List<RenderLayer<LivingEntity, EntityModel<LivingEntity>>> layersOf(LivingEntityRenderer<?, ?> renderer) {
        if (LAYERS == null) {
            fail("layers");
            return null;
        }
        try {
            return (List<RenderLayer<LivingEntity, EntityModel<LivingEntity>>>) LAYERS.get(renderer);
        } catch (Throwable t) {
            fail("layers: " + t);
            return null;
        }
    }

    private static MethodHandle findMethod(String name, Class<?>... params) {
        for (Class<?> cursor = LivingEntityRenderer.class; cursor != null && cursor != Object.class;
                cursor = cursor.getSuperclass()) {
            try {
                Method method = cursor.getDeclaredMethod(name, prependEntity(params));
                method.setAccessible(true);
                return MethodHandles.lookup().unreflect(method);
            } catch (Throwable ignored) {
                // 换下一个类试
            }
        }
        return null;
    }

    /** 官方映射里这两个方法的第一个参数都是实体本身。 */
    private static Class<?>[] prependEntity(Class<?>[] params) {
        Class<?>[] all = new Class<?>[params.length + 1];
        all[0] = LivingEntity.class;
        System.arraycopy(params, 0, all, 1, params.length);
        return all;
    }

    private static Field findField(String name) {
        for (Class<?> cursor = LivingEntityRenderer.class; cursor != null && cursor != Object.class;
                cursor = cursor.getSuperclass()) {
            try {
                Field field = cursor.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (Throwable ignored) {
                // 换下一个类试
            }
        }
        return null;
    }

    private static void fail(String what) {
        if (REFLECT_LOGGED.compareAndSet(false, true)) {
            System.out.println("[cyberware] 反射入口取不到（" + what + "）—— 该步跳过，特效仍会画，只是少一层");
        }
    }
}
