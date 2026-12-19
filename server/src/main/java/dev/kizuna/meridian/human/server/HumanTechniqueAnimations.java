package dev.kizuna.meridian.human.server;

import java.util.List;
import java.util.Optional;

/** 玩家与类人共用的人体功法表现映射，不保存播放或身体状态。 */
public final class HumanTechniqueAnimations {
    public record Direction(double yawDegrees, double x, double z) { }
    public enum CastHand { MAIN, OFF }
    public enum GuardMotion { HOLD, LOWER, HIT }
    public enum GuardStyle {
        ARMS("guard_arms"), WEAPON("guard_weapon");

        private final String hold;

        GuardStyle(String hold) {
            // 保持片段的 ID 也是受击、收势片段的词根。
            this.hold = hold;
        }

        public String clip(GuardMotion motion) {
            // 同一种守姿的三个片段使用 PA 的同一组命名。
            return guardClip(hold, motion);
        }
    }

    /**
     * 有自己一套保持、受击、收势剪辑的守式表现：路径就是保持段的 PA 剪辑 ID，不按主手在抱架、兵器架之间换
     * （陈恪守架是独立命名的式，有他自己的横剑架，见 REUSE-FIX A3）。
     */
    private static final List<String> OWN_GUARD_PRESENTATIONS = List.of("meridian_story:rival_guard");
    /** 交给 PA 的起播时刻（世界 tick）和播放倍率。 */
    public record Playback(long startTick, float rate) { }

    /** 寻隙剑谱·错步避锋：左右各一段，主副手各一套（xunxi_side_step_left / _right，副手再加 _off）。 */
    private static final String SIDE_STEP = "xunxi_side_step";
    private static final long MILLIS_PER_TICK = 50;
    private static final float FULL_RATE = 1;
    private static final List<String> HANDED_PRESENTATIONS = List.of(
            "meridian_story:yunxi_",
            "meridian_story:xunxi_",
            "meridian_story:taiji_",
            "meridian_story:changbing_",
            "meridian_door_breaker:door_breaker_",
            "meridian_wayfarer:wayfarer_",
            "meridian_story:dao_",
            "meridian_story:chui_",
            "meridian_story:gun_",
            "meridian_story:wj_",
            "meridian_story:weijian_zhenqi_",
            "meridian_story:saber_zhenqi_",
            "meridian_story:ferry_zhenqi_",
            "meridian_piglin_sword:piglin_sword_");

    public static String resolve(String presentationId, Direction direction, CastHand selectedHand) {
        // 出招手来自起手快照；左右惯用手的镜像由 PA 在客户端处理。
        String path = presentationId.substring(presentationId.indexOf(':') + 1);
        if (path.equals("guard_arms")) {
            return guard(GuardMotion.HOLD);
        }
        // 有主副手两套剪辑的功法沿用起手快照选手。
        boolean handed = HANDED_PRESENTATIONS.stream().anyMatch(presentationId::startsWith);
        String hand = handed && selectedHand == CastHand.OFF ? "_off" : "";
        if (path.equals(SIDE_STEP)) {
            // 错步避锋按功法库 SIDE 冲量的取向挑左右：输入的横向分量朝右才往右挪，其余（含没有输入）往左。
            return path + (across(direction) < 0 ? "_right" : "_left") + hand;
        }
        if (!hand.isEmpty() || !path.equals("technique_dash")) {
            return path + hand;
        }
        double along = along(direction);
        double across = across(direction);
        if (Math.abs(along) >= Math.abs(across)) {
            if (along < 0) {
                return "technique_dash_back";
            }
            return "technique_dash_forward";
        }
        if (across < 0) {
            return "technique_dash_right";
        }
        return "technique_dash_left";
    }

    private static double along(Direction direction) {
        double yaw = Math.toRadians(direction.yawDegrees());
        return direction.x() * -Math.sin(yaw) + direction.z() * Math.cos(yaw);
    }

    /** 输入在面朝方向上的横向分量：负的朝右。 */
    private static double across(Direction direction) {
        double yaw = Math.toRadians(direction.yawDegrees());
        return direction.x() * Math.cos(yaw) - direction.z() * -Math.sin(yaw);
    }

    /**
     * 表现效果现在该从哪个 tick 起播、播多快。
     * 功法的时间轴按身体节奏整体放慢时，动作用同一个倍率放慢，两边才对得上；PA 只能放慢，节奏比原速快时按原速播。
     * 效果迟到了多久（latenessMillis，真实时间）、从剪辑的第几毫秒开播（clipStartMillis，剪辑时间）都折进起播时刻：
     * 剪辑此刻应当走到 clipStartMillis + 迟到 × 倍率，折回真实时间就是 clipStartMillis ÷ 倍率 + 迟到。
     */
    public static Playback playback(long nowTick, long clipStartMillis, long latenessMillis, double speedMultiplier) {
        float rate = FULL_RATE;
        if (Double.isFinite(speedMultiplier) && speedMultiplier > 0 && speedMultiplier < FULL_RATE) {
            rate = (float) speedMultiplier;
        }
        long elapsedTicks = (long) ((clipStartMillis / rate + latenessMillis) / MILLIS_PER_TICK);
        return new Playback(Math.max(0, nowTick - elapsedTicks), rate);
    }

    private HumanTechniqueAnimations() {
        // 仅提供无 Minecraft 依赖的公开内容映射。
    }

    /** 守式表现有没有自己的三段剪辑：有就返回保持段剪辑 ID。 */
    public static Optional<String> ownGuard(String presentationId) {
        if (!OWN_GUARD_PRESENTATIONS.contains(presentationId)) {
            return Optional.empty();
        }
        return Optional.of(presentationId.substring(presentationId.indexOf(':') + 1));
    }

    /** 守式三段的命名：保持段 ID、加 _lower 是收势、加 _hit 是受击。 */
    public static String guardClip(String hold, GuardMotion motion) {
        return switch (motion) {
            case HOLD -> hold;
            case LOWER -> hold + "_lower";
            case HIT -> hold + "_hit";
        };
    }

    public static String guard(GuardMotion motion) {
        // 三段守式动作集中映射到 PA 剪辑，玩法时间仍由功法数据控制。
        return GuardStyle.ARMS.clip(motion);
    }
}
