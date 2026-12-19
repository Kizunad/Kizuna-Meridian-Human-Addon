package dev.kizuna.meridian.human.fabric;

import net.minecraft.world.phys.Vec3;

/** 实拍用的定死机位（放在 mixin 包外，mixin 包里的类不许被直接引用）：练身卷客户端测试拍侧面、正面时摆上，拍完收掉。 */
public final class FixedCamera {
    /** 当前机位，没有时为空、镜头照原版走（只在客户端线程读写）。 */
    public static Pose pose;

    private FixedCamera() {
        // 只有静态机位。
    }

    /** 一个机位：镜头的世界坐标、朝向（度）和竖向视场角（度）。 */
    public record Pose(Vec3 position, float yaw, float pitch, float fov) { }
}
