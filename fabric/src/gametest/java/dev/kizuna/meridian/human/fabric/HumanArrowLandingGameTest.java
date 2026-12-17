package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.fabric.HumanTimingGameTest.DosedPlayer;
import dev.kizuna.meridian.human.fabric.HumanTimingGameTest.Duel;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Exploit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ExploitCondition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ExploitState;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectileIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ProjectileWeaponCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;
import static dev.kizuna.meridian.human.fabric.HumanTechniqueTestCatalog.quantity;

/**
 * 箭的落点和接续：落点按箭真扎进的地方分组，组在式允许的里面才用；蹲着、骑着、躺着的人各量一回。
 * 接续看射中那一刻对方身上有什么。没写这两项的箭照旧。
 */
public final class HumanArrowLandingGameTest {
    private static final Placement ANY_GROUP = Placement.newBuilder()
            .setMain("torso").setLow("legs").setHigh("head").build();
    private static final Placement LEGS_ONLY = Placement.newBuilder().setMain("legs").build();
    /** 站着的人：腿、躯干、头各瞄一处，离脚底的高度（米）。 */
    private static final double SHIN = 0.3;
    private static final double CHEST = 1.1;
    private static final double BROW = 1.7;
    /**
     * 同一个瞄点：站着打在躯干，蹲下（碰撞箱矮了）就是头。箭从射手眼下一点出手、几乎平飞，扎中点离脚底约 1.3 米：
     * 站着的 1.8 米箱子里是七成二（躯干，肩线 1.44 米），蹲着的 1.5 米箱子里是八成七（头，肩线 1.2 米），两边各留一掌。
     */
    private static final double CROUCH_AIM = 1.3;
    /** 站着的人碰撞箱高；蹲下以后要比这个矮。 */
    private static final double STANDING_HEIGHT = 1.8;
    /** 坐着的人：瞄身高的九成是头，六成是躯干。 */
    private static final double HEAD_SHARE = 0.9;
    private static final double TORSO_SHARE = 0.6;
    private static final double PILLOW = 0.1;
    private static final double DOSE = 2;
    private static final long EXPLOIT_STAGGER_MILLIS = 400;
    private static final long PRE_STAGGER_MILLIS = 3000;
    private static final double LOOSE = 1e-3;
    private static final int FLIGHT_LIMIT = 20;
    private static final double SEARCH_RADIUS = 8;
    /** 伤害附属受击僵直最长 1000 毫秒，即 20 刻；多等两刻。 */
    private static final int HIT_STAGGER_CLEAR_TICKS = 22;
    private static final double SAVED_SCALE = 1.25;
    private static final double FOOT_END = 1.4;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowLandsInTheGroupItSticksIn(GameTestHelper context) {
        // 站着的人：瞄小腿、胸口、眉心各一箭，落点组就是腿、躯干、头，和瞄的高度一致。
        HumanTimingGameTest.duel(context, duel -> {
            expect(context, "legs", shootAt(context, duel, SHIN, landing(ANY_GROUP)), "瞄小腿");
            expect(context, "torso", shootAt(context, duel, CHEST, landing(ANY_GROUP)), "瞄胸口");
            expect(context, "head", shootAt(context, duel, BROW, landing(ANY_GROUP)), "瞄眉心");
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowOutsideTheAllowedGroupsFallsBackToTheUsualRoll(GameTestHelper context) {
        // 式只许落腿，箭扎在头上：不挪到腿上，照没写落点结算（落点作用域给不出组）。
        HumanTimingGameTest.duel(context, duel -> {
            expect(context, "", shootAt(context, duel, BROW, landing(LEGS_ONLY)), "只许腿却扎在头上");
            expect(context, "legs", shootAt(context, duel, SHIN, landing(LEGS_ONLY)), "只许腿、扎在腿上");
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void crouchingTargetIsMeasuredOnItsShorterBox(GameTestHelper context) {
        // 同一个瞄点：站着落在躯干；蹲下碰撞箱矮了，同一高度已经是头。
        HumanTimingGameTest.duel(context, duel -> {
            expect(context, "torso", shootAt(context, duel, CROUCH_AIM, landing(ANY_GROUP)), "站着");
            ServerPlayer defender = duel.defender().human.player;
            defender.setShiftKeyDown(true /* shiftKeyDown */);
            defender.setPose(Pose.CROUCHING);
            context.assertTrue(defender.getBbHeight() < STANDING_HEIGHT, "蹲下碰撞箱没变矮：" + defender.getBbHeight());
            expect(context, "head", shootAt(context, duel, CROUCH_AIM, landing(ANY_GROUP)), "蹲着");
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void ridingTargetIsMeasuredOnItsOwnBoxNotTheMount(GameTestHelper context) {
        // 坐在船上的人：按人自己的碰撞箱量，人身高九成处是头、六成处是躯干，船不算进身高。
        // 人坐进船里只露出头肩，平射的箭先撞船，所以和睡着量脚那头一样只量、不射。
        HumanTimingGameTest.duel(context, duel -> {
            ServerPlayer defender = duel.defender().human.player;
            var boat = EntityTypes.OAK_BOAT.create(context.getLevel(), EntitySpawnReason.COMMAND);
            context.assertTrue(boat != null, "造不出船");
            boat.snapTo(defender.getX(), defender.getY(), defender.getZ(), 0, 0);
            context.getLevel().addFreshEntity(boat);
            context.assertTrue(defender.startRiding(boat, true /* force */, false /* sendEventAndTriggers */),
                    "人没坐上船");
            double height = defender.getBbHeight();
            Vec3 head = defender.position().add(0, height * HEAD_SHARE, 0);
            Vec3 chest = defender.position().add(0, height * TORSO_SHARE, 0);
            context.assertTrue(TechniquePlacementScope.impactBand(defender, head).equals("head"),
                    "骑着身高九成处没量成头：" + TechniquePlacementScope.impactBand(defender, head));
            context.assertTrue(TechniquePlacementScope.impactBand(defender, chest).equals("torso"),
                    "骑着身高六成处没量成躯干：" + TechniquePlacementScope.impactBand(defender, chest));
            // 按船加人的总高量，人胸口那一点会掉到腿上；人自己的箱子量才对。
            Vec3 boatChest = boat.position().add(0, (defender.getBoundingBox().maxY - boat.getY()) * TORSO_SHARE, 0);
            System.out.println("[twist] 骑船：人脚 " + defender.getY() + "，船底 " + boat.getY() + "，人高 " + height
                    + "，按船加人量的六成处 " + boatChest.y + " 落在 " + TechniquePlacementScope.impactBand(defender, boatChest));
            defender.stopRiding();
            boat.discard();
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sleepingTargetIsMeasuredAlongTheBody(GameTestHelper context) {
        // 睡在床上的人碰撞箱只剩枕头那一小块：扎中那儿是头；同一个人脚那头量出来是腿（箭射不到，只量）。
        HumanTimingGameTest.duel(context, duel -> {
            ServerPlayer defender = duel.defender().human.player;
            BlockPos head = defender.blockPosition();
            BlockPos foot = head.relative(Direction.SOUTH);
            var bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH);
            context.getLevel().setBlockAndUpdate(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
            context.getLevel().setBlockAndUpdate(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
            defender.startSleeping(head);
            context.assertTrue(defender.getPose() == Pose.SLEEPING, "人没睡下：" + defender.getPose());
            double pillow = defender.getY() - duel.attacker().human.player.getY() + PILLOW;
            expect(context, "head", shootAt(context, duel, pillow, landing(ANY_GROUP)), "睡着瞄枕头");
            Vec3 feet = defender.position().add(Vec3.atLowerCornerOf(Direction.SOUTH.getUnitVec3i()).scale(FOOT_END));
            context.assertTrue(TechniquePlacementScope.impactBand(defender, feet).equals("legs"),
                    "睡着的人脚那头没量成腿：" + TechniquePlacementScope.impactBand(defender, feet));
            defender.stopSleeping();
            context.getLevel().setBlockAndUpdate(head, Blocks.AIR.defaultBlockState());
            context.getLevel().setBlockAndUpdate(foot, Blocks.AIR.defaultBlockState());
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowExploitDosesOnlyAStaggeredTarget(GameTestHelper context) {
        // 同一支写了接续的箭：对方没硬直时原剂量；对方硬直中，剂量乘二。
        LaunchProjectile.Builder exploiting = HumanProjectileGameTest.settings(ProjectileWeaponCategory.BOW)
                .setExploit(Exploit.newBuilder()
                        .addAny(ExploitCondition.newBuilder().setState(ExploitState.EXPLOIT_STAGGERED))
                        .setDoseMultiplier(quantity(DOSE, Unit.RATIO))
                        .setStaggerMillis(EXPLOIT_STAGGER_MILLIS));
        HumanTimingGameTest.duel(context, duel -> {
            shootAt(context, duel, CHEST, exploiting);
            double plain = dosed(duel).doses.getLast();
            context.runAfterDelay(HIT_STAGGER_CLEAR_TICKS, () -> duel.closingOnFailure(() -> {
                ServerPlayer defender = duel.defender().human.player;
                TechniqueFabric.service().stagger(defender.getUUID(),
                        new TechniqueService.Stagger(PRE_STAGGER_MILLIS, 1));
                defender.invulnerableTime = 0;
                shootAt(context, duel, CHEST, exploiting);
                double ratio = dosed(duel).doses.getLast() / plain;
                context.assertTrue(Math.abs(ratio - DOSE) < LOOSE, "硬直中接续没乘剂量：" + dosed(duel).doses);
                duel.end();
            }));
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void unwrittenArrowsCarryNothingAndSavesRoundTrip(GameTestHelper context) {
        // 没写落点和接续的箭不挂东西（旧书照旧）；写了的随区块存读不变，坏档当没有。
        LaunchProjectile plain = HumanProjectileGameTest.settings(ProjectileWeaponCategory.BOW).build();
        context.assertTrue(HumanArrowLanding.of(plain, 1).isEmpty(), "没写的箭也挂了落点接续");
        var landing = HumanArrowLanding.of(landing(ANY_GROUP).build(), SAVED_SCALE).orElseThrow();
        context.assertTrue(HumanArrowLanding.load(landing.save()).equals(Optional.of(landing)), "存读以后落点变了");
        for (String bad : List.of("", "garbage", "@", "!!@1", "@NaN")) {
            context.assertTrue(HumanArrowLanding.load(bad).isEmpty(), "坏档被当成落点：" + bad);
        }
        context.succeed();
    }

    private static LaunchProjectile.Builder landing(Placement placement) {
        // 平射一箭，写上允许的组。
        return HumanProjectileGameTest.settings(ProjectileWeaponCategory.BOW).setPlacement(placement);
    }

    private static void expect(GameTestHelper context, String group, String actual, String what) {
        // 落点作用域给的组和该落的一致。
        context.assertTrue(group.equals(actual), what + "：该落「" + group + "」，实际「" + actual + "」");
    }

    private static DosedPlayer dosed(Duel duel) {
        // 对方是记剂量和落点组的玩家。
        return (DosedPlayer) duel.defender().human.player;
    }

    /**
     * 射手眼睛瞄向对方脚底往上 height 米那一点，射一箭，在同一刻里推到扎中为止；回扎中那一下落点作用域给的组。
     * height 从射手脚底量（两人站在同一平面上）。
     */
    private static String shootAt(GameTestHelper context, Duel duel, double height, LaunchProjectile.Builder shot) {
        ServerPlayer shooter = duel.attacker().human.player;
        ServerPlayer defender = duel.defender().human.player;
        defender.invulnerableTime = 0;
        Vec3 eye = shooter.getEyePosition();
        Vec3 aim = new Vec3(defender.getX(), shooter.getY() + height, defender.getZ());
        Vec3 delta = aim.subtract(eye);
        double flat = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, flat));
        shooter.snapTo(shooter.getX(), shooter.getY(), shooter.getZ(), yaw, pitch);
        shooter.setYHeadRot(yaw);
        int before = dosed(duel).groups.size();
        duel.attacker().hold(Items.BOW, Items.ARROW);
        duel.attacker().submit(intent(context, shot.build()));
        List<AbstractArrow> arrows = context.getLevel().getEntitiesOfClass(AbstractArrow.class,
                shooter.getBoundingBox().inflate(SEARCH_RADIUS), arrow -> arrow.getOwner() == shooter);
        context.assertTrue(arrows.size() == 1, "没有射出唯一一支箭：" + arrows.size());
        AbstractArrow arrow = arrows.getFirst();
        for (int tick = 0; tick < FLIGHT_LIMIT && dosed(duel).groups.size() == before && !arrow.isRemoved(); tick++) {
            arrow.tick();
        }
        arrow.discard();
        context.assertTrue(dosed(duel).groups.size() > before, "箭没扎中对方（瞄 " + height + " 米）");
        return dosed(duel).groups.getLast();
    }

    private static EffectIntent intent(GameTestHelper context, LaunchProjectile projectile) {
        // 和时机测试同一种测试射击：独立施放号，正式宿主执行。
        long now = context.getLevel().getServer().overworld().getGameTime() * HumanCombatFixture.MILLIS_PER_TICK;
        return EffectIntent.newBuilder()
                .setCastId(UUID.randomUUID().toString())
                .setEffectId("shot")
                .setSelectedHand(Hand.MAIN_HAND)
                .setScheduledMillis(now)
                .setLaunchProjectile(LaunchProjectileIntent.newBuilder()
                        .setProjectile(projectile)
                        .setHeldItemRules(HumanCombatFixture.rules("knock"))
                        .setCastStartedMillis(now))
                .build();
    }
}
