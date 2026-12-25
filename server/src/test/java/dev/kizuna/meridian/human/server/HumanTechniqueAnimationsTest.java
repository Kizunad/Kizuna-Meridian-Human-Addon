package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.CastHand;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.GuardMotion;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.GuardStyle;
import org.junit.Test;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;

public class HumanTechniqueAnimationsTest {
    private static final double QUARTER_TURN = 90;

    @Test
    public void playersAndHumanoidsShareDirectionalDash() {
        // 输入始终为世界方向，朝向旋转后仍需选择实体自身的左右前后。
        assertDash("forward", new HumanTechniqueAnimations.Direction(0, 0, 1));
        assertDash("back", new HumanTechniqueAnimations.Direction(0, 0, -1));
        assertDash("left", new HumanTechniqueAnimations.Direction(0, 1, 0));
        assertDash("right", new HumanTechniqueAnimations.Direction(0, -1, 0));
        assertDash("forward", new HumanTechniqueAnimations.Direction(QUARTER_TURN, -1, 0));
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 0);
        assertEquals("technique_charge", HumanTechniqueAnimations.resolve(
                "basic:technique_charge", direction, CastHand.MAIN));
    }

    @Test
    public void everyDoorBreakerMoveUsesItsOwnClipForTheSelectedHand() {
        // 八式各有主手、副手两套剪辑；片段选择只跟随主副手，不能把物理左右手提前镜像一次。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 0);
        for (String move : new String[]{"knock", "cleave", "ram", "hook", "sweep", "close", "chain", "finale"}) {
            String clip = "door_breaker_" + move;
            String presentation = "meridian_door_breaker:" + clip;
            assertEquals(clip, HumanTechniqueAnimations.resolve(presentation, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve(presentation, direction, CastHand.OFF));
        }
    }

    @Test
    public void rivalGuardHasItsOwnThreeClipsAndGenericGuardStillSwitchesByHand() {
        // 陈恪守架不再借通用抱架：保持、受击、收势都用他自己的剪辑；通用格挡仍按主手在抱架和兵器架之间换。
        assertEquals(Optional.of("rival_guard"), HumanTechniqueAnimations.ownGuard("meridian_story:rival_guard"));
        assertEquals(Optional.empty(), HumanTechniqueAnimations.ownGuard("meridian_basic_techniques:guard_arms"));
        assertEquals("rival_guard_hit", HumanTechniqueAnimations.guardClip("rival_guard", GuardMotion.HIT));
        assertEquals("rival_guard_lower", HumanTechniqueAnimations.guardClip("rival_guard", GuardMotion.LOWER));
        assertEquals("guard_weapon_hit", GuardStyle.WEAPON.clip(GuardMotion.HIT));
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 0);
        assertEquals("rival_guard", HumanTechniqueAnimations.resolve("meridian_story:rival_guard", direction, CastHand.MAIN));
    }

    @Test
    public void playbackFollowsTheCastTempoAndFoldsLatenessIntoTheStartTick() {
        // 原速：从剪辑 500 毫秒处开播、迟到 100 毫秒，起点往回 12 tick。
        assertEquals(new HumanTechniqueAnimations.Playback(988, 1), HumanTechniqueAnimations.playback(1000, 500, 100, 1));
        // 半速：剪辑的 500 毫秒要 1000 毫秒真实时间才走到，再加迟到的 100 毫秒，往回 22 tick。
        assertEquals(new HumanTechniqueAnimations.Playback(978, 0.5f), HumanTechniqueAnimations.playback(1000, 500, 100, 0.5));
        // PA 只能放慢：节奏比原速快、或者倍率不合法，都按原速播。
        assertEquals(new HumanTechniqueAnimations.Playback(990, 1), HumanTechniqueAnimations.playback(1000, 500, 0, 1.5));
        assertEquals(new HumanTechniqueAnimations.Playback(990, 1), HumanTechniqueAnimations.playback(1000, 500, 0, 0));
        // 世界刚开始时起点不为负。
        assertEquals(new HumanTechniqueAnimations.Playback(0, 1), HumanTechniqueAnimations.playback(3, 500, 0, 1));
    }

    private static void assertDash(String suffix, HumanTechniqueAnimations.Direction direction) {
        // 以完整内容 ID 进入公开映射，与两个 Fabric 宿主的入口一致。
        assertEquals("technique_dash_" + suffix, HumanTechniqueAnimations.resolve(
                "basic:technique_dash", direction, CastHand.MAIN));
    }

    @Test
    public void wayfarerClipsFollowTheFrozenWeaponHand() {
        // 九式与训练各自保留原片段，副手只加后缀，物理左右手交给动画运行时。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 0);
        for (String move : new String[]{"full_draw", "pearls", "bow_strike", "repeater", "gale", "kneeling",
                "parthian", "arrow_rain", "convergence", "dry_draw"}) {
            String clip = "wayfarer_" + move;
            String presentation = "meridian_wayfarer:" + clip;
            assertEquals(clip, HumanTechniqueAnimations.resolve(presentation, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve(presentation, direction, CastHand.OFF));
        }
    }

    @Test
    public void taijiClipsFollowTheFrozenSwordHand() {
        // 太极剑谱的剪辑按 taiji_ 前缀分主副手，和云溪同一条规则。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String clip : List.of("taiji_huangfeng_rudong", "taiji_fenghuang_zhanchi", "taiji_fengsao_meihua")) {
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void longWeaponClipsFollowTheFrozenSpearHand() {
        // 长兵族（戳、扫、挑、回身刺）按 changbing_ 前缀分主副手，矛法书的副手出招播 _off。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String move : List.of("chuo", "sao", "tiao", "huishen")) {
            String clip = "changbing_" + move;
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void bladeClipsFollowTheFrozenSaberHand() {
        // 刀族（重脊、游踪、定锋三部 15 式，orch 12-04）按 dao_ 前缀分主副手，刀书的副手出招播 _off。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String move : List.of("xiepi", "houliao", "yexia", "dingpi", "tiedi", "chantou", "pumo", "cebai",
                "tuodao", "puliao", "fenliao", "xuansao", "titiao", "fanpi", "beiliao")) {
            String clip = "dao_" + move;
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void hammerClipsFollowTheFrozenHammerHand() {
        // 锤族（崩岳锤 6 式，orch 12-04）按 chui_ 前缀分主副手；内功族 inner_ 不持物、整段镜像，不进这张表。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String move : List.of("duanchui", "gouyan", "bengdi", "hengzhuang", "puzhuang", "xuanzhen")) {
            String clip = "chui_" + move;
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
        assertEquals("inner_quxi", HumanTechniqueAnimations.resolve("meridian_story:inner_quxi", direction, CastHand.OFF));
    }

    @Test
    public void staffClipsFollowTheFrozenStaffHand() {
        // 棍族（第 37–40 部 17 式，orch 12-11）按 gun_ 前缀分主副手，副手持棍播 _off。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String move : List.of("pi_tuishao", "sao_zhuankua", "chuo_chouba", "wuhua_suibu", "cheng_chenggao",
                "wuhua_celun", "wuhua_xuanding", "liao_fenshui", "xuan_dutou", "tui_dengbu", "bo_lizhu", "chu_chenxi",
                "pi_fengpai", "chuo_tuibu", "chuo_dianxi", "liao_dianjian", "chuo_daoba")) {
            String clip = "gun_" + move;
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void weijianClipsFollowTheFrozenSwordHand() {
        // 《苇间剑谱》十七式换成自己的剑族剪辑（orch 12-04），按 wj_ 前缀分主副手，副手出招播 _off。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String move : List.of("chuanwei", "yuebo", "dianshui", "tanwei", "cigen", "pengjian", "fenwei", "juanye",
                "tieshui", "huifeng", "baiwei", "chuansuo", "hengzhou", "jiaolang", "chougao", "huishen", "raozhuang")) {
            String clip = "wj_" + move;
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void zhenqiChainClipsFollowTheFrozenWeaponHand() {
        // 真炁五套整条连招（苇间五剑、重脊四刀、渡舷五枪、守院四棍、崩岳四锤）各一条剪辑，副手出招播 _off。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (String clip : List.of("weijian_zhenqi_chain", "saber_zhenqi_chain", "ferry_zhenqi_chain",
                "gate_zhenqi_chain", "hammer_zhenqi_chain")) {
            assertEquals(clip, HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.MAIN));
            assertEquals(clip + "_off",
                    HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, CastHand.OFF));
        }
    }

    @Test
    public void yunxiClipsFollowTheFrozenSwordHand() {
        // 四式在同一方向下只由施放快照选择出剑侧。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 1);
        var clips = List.of("yunxi_wind_thrust", "yunxi_moon_lift", "yunxi_flash_parry", "yunxi_cloud_cleaver");
        for (var hand : CastHand.values()) {
            String suffix = hand == CastHand.OFF ? "_off" : "";
            var expected = clips.stream().map(clip -> clip + suffix).toList();
            var selected = clips.stream()
                    .map(clip -> HumanTechniqueAnimations.resolve("meridian_story:" + clip, direction, hand))
                    .toList();
            assertEquals(expected, selected);
        }
    }

    @Test
    public void xunxiMovesFollowTheSwordHandAndSideStepFollowsTheInputSide() {
        // 寻隙剑谱三式各有主副手剪辑；错步避锋另按 SIDE 冲量的取向（输入横向朝右才往右，其余往左）挑左右。
        var ahead = new HumanTechniqueAnimations.Direction(0, 0, 1);
        for (var hand : CastHand.values()) {
            String suffix = hand == CastHand.OFF ? "_off" : "";
            assertEquals("xunxi_held_thrust" + suffix,
                    HumanTechniqueAnimations.resolve("meridian_story:xunxi_held_thrust", ahead, hand));
            assertEquals("xunxi_back_lift" + suffix,
                    HumanTechniqueAnimations.resolve("meridian_story:xunxi_back_lift", ahead, hand));
            assertEquals("xunxi_side_step_right" + suffix, HumanTechniqueAnimations.resolve(
                    "meridian_story:xunxi_side_step", new HumanTechniqueAnimations.Direction(0, -1, 0), hand));
            assertEquals("xunxi_side_step_left" + suffix, HumanTechniqueAnimations.resolve(
                    "meridian_story:xunxi_side_step", new HumanTechniqueAnimations.Direction(0, 1, 0), hand));
            assertEquals("xunxi_side_step_left" + suffix, HumanTechniqueAnimations.resolve(
                    "meridian_story:xunxi_side_step", new HumanTechniqueAnimations.Direction(0, 0, 0), hand));
            // 转过身以后仍按自己的左右：面朝西（yaw 90）时往北（−Z）是右手边。
            assertEquals("xunxi_side_step_right" + suffix, HumanTechniqueAnimations.resolve(
                    "meridian_story:xunxi_side_step", new HumanTechniqueAnimations.Direction(QUARTER_TURN, 0, -1), hand));
        }
    }

    @Test
    public void leftHandersTakeTheOppositeSideClipBecausePaMirrorsIt() {
        // 往左挪取右侧那段、往右挪取左侧那段，前后不变；主副手后缀照旧。
        var left = new HumanTechniqueAnimations.Direction(0, 1, 0);
        var right = new HumanTechniqueAnimations.Direction(0, -1, 0);
        assertEquals("technique_dash_right", leftHanded("basic:technique_dash", left, CastHand.MAIN));
        assertEquals("technique_dash_left", leftHanded("basic:technique_dash", right, CastHand.MAIN));
        assertEquals("technique_dash_forward", leftHanded("basic:technique_dash",
                new HumanTechniqueAnimations.Direction(0, 0, 1), CastHand.MAIN));
        assertEquals("technique_dash_back", leftHanded("basic:technique_dash",
                new HumanTechniqueAnimations.Direction(0, 0, -1), CastHand.MAIN));
        for (var hand : CastHand.values()) {
            String suffix = hand == CastHand.OFF ? "_off" : "";
            String step = "meridian_story:xunxi_side_step";
            assertEquals("xunxi_side_step_right" + suffix, leftHanded(step, left, hand));
            assertEquals("xunxi_side_step_left" + suffix, leftHanded(step, right, hand));
            assertEquals("xunxi_side_step_right" + suffix, leftHanded(step,
                    new HumanTechniqueAnimations.Direction(0, 0, 0), hand));
        }
    }

    private static String leftHanded(String presentation, HumanTechniqueAnimations.Direction direction,
                                     CastHand hand) {
        return HumanTechniqueAnimations.resolve(presentation, direction, hand, true /* leftHanded */);
    }

    @Test
    public void piglinSwordMovesFollowTheFrozenWeaponHand() {
        // 绕、抖、弹各有主手、副手两套剪辑；剑在哪只手由起手快照决定，左右镜像交给 PA。
        var direction = new HumanTechniqueAnimations.Direction(0, 0, 0);
        for (String move : new String[]{"wind_around", "quiver", "spring_back"}) {
            String clip = "piglin_sword_" + move;
            String presentation = "meridian_piglin_sword:" + clip;
            assertEquals(clip, HumanTechniqueAnimations.resolve(presentation, direction, CastHand.MAIN));
            assertEquals(clip + "_off", HumanTechniqueAnimations.resolve(presentation, direction, CastHand.OFF));
        }
    }
}
