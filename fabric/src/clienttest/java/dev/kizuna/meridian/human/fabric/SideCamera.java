package dev.kizuna.meridian.human.fabric;

/** 侧面拍片开关（放在 mixin 包外，mixin 包里的类不许被直接引用）：练身卷客户端测试借隐身架子的眼睛拍侧面时打开，拍完关掉。 */
public final class SideCamera {
    /** 开着时渲染照常画本地玩家（只在客户端线程读写）。 */
    public static boolean active;

    private SideCamera() {
        // 只有静态开关。
    }
}
