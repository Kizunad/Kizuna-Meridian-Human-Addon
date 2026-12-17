package dev.kizuna.meridian.human.fabric;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueSettleFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectileIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Penetration;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ProjectileWeaponCategory;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TimingKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueService;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;
import static dev.kizuna.meridian.human.fabric.HumanTechniqueTestCatalog.quantity;

/**
 * 时机在真身体上：对方正在出测试拳（100 毫秒出击、再收 100 毫秒，受击打不断），
 * 拳和箭在起手窗口里打中就截断，拳在收招窗口里打中就加重。
 */
public final class HumanTimingGameTest {
    private static final int JOIN_INVULNERABILITY_TICKS = 60;
    /** 起手后第 3 刻是 150 毫秒，测试拳已出击、正在收势。 */
    private static final int RECOVERING_TICKS = 3;
    private static final long STAGGER_MILLIS = 400;
    /** 伤害附属受击僵直最长 1000 毫秒，即 20 刻；多等两刻。 */
    private static final int HIT_STAGGER_CLEAR_TICKS = 22;
    private static final double PUNISH_MULTIPLIER = 2;
    private static final double LOOSE = 1e-3;
    private static final int FLIGHT_LIMIT = 20;
    private static final double SEARCH_RADIUS = 8;
    private static final double SAVED_SCALE = 1.25;
    /** 透劲：一半进脏腑、护甲按一半算；写了就走直接路。 */
    private static final double ORGAN_SHARE = 0.5;
    private static final double HALF_ARMOR = 0.5;
    private static final Timing INTERCEPT = Timing.newBuilder()
            .setKind(TimingKind.INTERCEPT).setStaggerMillis(STAGGER_MILLIS).build();
    private static final Timing PUNISH = Timing.newBuilder().setKind(TimingKind.PUNISH)
            .setPunishMultiplier(quantity(PUNISH_MULTIPLIER, Unit.RATIO)).setStaggerMillis(STAGGER_MILLIS).build();

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fistInterceptsAnUninterruptibleWindup(GameTestHelper context) {
        // 对方刚起手就挨截击拳：受击打不断的拳也当场断掉，并进硬直。
        duel(context, duel -> {
            start(context, duel);
            duel.attacker().submit(punch(INTERCEPT));
            context.assertTrue(!casting(duel), "截击没有断掉对方的起手");
            context.assertTrue(staggered(duel), "截断以后没有硬直");
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowInterceptsWhereItLandsNotWhereItLeft(GameTestHelper context) {
        // 撒放时对方还站着没动，箭飞到时对方已经起手：看射中那一刻，照样截断。
        duel(context, duel -> {
            duel.attacker().hold(Items.BOW, Items.ARROW);
            duel.attacker().submit(shot(context, INTERCEPT));
            start(context, duel);
            fly(context, duel);
            context.assertTrue(!casting(duel), "箭射中起手的人没有截断；剂量 " + duel.doses());
            context.assertTrue(staggered(duel), "箭截断以后没有硬直");
            duel.end();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fistPunishesTheRecovery(GameTestHelper context) {
        // 同一拳，对方闲着时打中是原剂量；收势时打中剂量翻倍、进硬直，收势不被打断。
        // 闲着挨的那一拳也会吃伤害附属自己的受击僵直（同是受击一种），等它退了对方才起得了手。
        duel(context, duel -> {
            duel.attacker().submit(punch(PUNISH));
            context.assertTrue(duel.doses().size() == 1, "闲着时那一拳没打中或打了不止一下：" + duel.doses());
            double plain = duel.doses().getFirst();
            context.runAfterDelay(HIT_STAGGER_CLEAR_TICKS, () -> duel.closingOnFailure(() -> {
                context.assertTrue(!staggered(duel), "闲着挨的那一拳僵直还没退：" + staggerLeft(duel) + " 毫秒");
                punishRecovery(context, duel, plain);
            }));
        });
    }

    private static void punishRecovery(GameTestHelper context, Duel duel, double plain) {
        // 对方起手，等到收势再打同一拳：剂量是闲着时的加重倍，那一式还在收，人进了硬直。
        start(context, duel);
        context.runAfterDelay(RECOVERING_TICKS, () -> duel.closingOnFailure(() -> {
            context.assertTrue(casting(duel), "对方已经收完势，测不到收招窗口");
            duel.defender().human.player.invulnerableTime = 0;
            duel.attacker().submit(punch(PUNISH));
            context.assertTrue(duel.doses().size() == 2, "收招时那一拳没打中：" + duel.doses());
            double ratio = duel.doses().get(1) / plain;
            context.assertTrue(Math.abs(ratio - PUNISH_MULTIPLIER) < LOOSE, "加重倍率不对：" + duel.doses());
            context.assertTrue(casting(duel), "加重把收势打断了");
            context.assertTrue(staggered(duel), "加重以后没有硬直");
            duel.end();
        }));
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void throughArmorFistStillSoundsThePunish(GameTestHelper context) {
        // 写了透劲的拳走直接路、不经原版受伤入口：对方收势时打中，照样响加重那一声闷重的，人进硬直。
        duel(context, duel -> {
            start(context, duel);
            context.runAfterDelay(RECOVERING_TICKS, () -> duel.closingOnFailure(() -> {
                context.assertTrue(casting(duel), "对方已经收完势，测不到收招窗口");
                duel.defender().human.player.invulnerableTime = 0;
                List<String> heard = new CopyOnWriteArrayList<>();
                try (var ignored = TechniqueSettleFeel.listen((name, at) -> heard.add(name))) {
                    duel.attacker().submit(throughArmor(punch(PUNISH)));
                }
                context.assertTrue(duel.doses().isEmpty(), "透劲拳进了原版受伤入口，测的不是直接路：" + duel.doses());
                context.assertTrue(staggered(duel), "透劲拳没打中收势的人（没有硬直）");
                context.assertTrue(heard.equals(List.of("punish")), "透劲拳加重了却没响那一声闷重的：" + heard);
                duel.end();
            }));
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowTimingSurvivesSavingAndBadDataIsIgnored(GameTestHelper context) {
        // 箭随区块存下再读回来时机不变；坏档当没有时机，不让区块读不出来。
        var timing = new HumanArrowTiming(PUNISH, SAVED_SCALE);
        context.assertTrue(HumanArrowTiming.load(timing.save()).equals(Optional.of(timing)), "存读以后时机变了");
        for (String bad : List.of("", "garbage", "@", "!!@1", "@NaN")) {
            context.assertTrue(HumanArrowTiming.load(bad).isEmpty(), "坏档被当成时机：" + bad);
        }
        context.succeed();
    }

    private static void start(GameTestHelper context, Duel duel) {
        // 对方从这一刻起手出后手拳。
        duel.defender().human.player.setOnGround(true /* onGround */);
        var outcome = HumanFistGameTest.cast(duel.defender(), "rear");
        context.assertTrue(outcome.getPhase() == CastPhase.WARMUP, "对方没起手：" + outcome);
    }

    private static EffectIntent punch(Timing timing) {
        // 测试拳的后手拳，写上要试的时机。
        EffectIntent punch = HumanFistGameTest.punch("rear");
        var limb = punch.getLimbStrike();
        return punch.toBuilder().setLimbStrike(limb.toBuilder()
                .setStrike(limb.getStrike().toBuilder().setTiming(timing))).build();
    }

    private static EffectIntent throughArmor(EffectIntent punch) {
        // 同一拳加上透劲，改走直接路。
        var limb = punch.getLimbStrike();
        Penetration penetration = Penetration.newBuilder()
                .setOrganShare(quantity(ORGAN_SHARE, Unit.RATIO))
                .setArmorMultiplier(quantity(HALF_ARMOR, Unit.RATIO))
                .build();
        return punch.toBuilder().setLimbStrike(limb.toBuilder()
                .setStrike(limb.getStrike().toBuilder().setPenetration(penetration))).build();
    }

    private static EffectIntent shot(GameTestHelper context, Timing timing) {
        // 平射一箭，写上要试的时机。
        long now = context.getLevel().getServer().overworld().getGameTime() * HumanCombatFixture.MILLIS_PER_TICK;
        LaunchProjectile projectile = HumanProjectileGameTest.settings(ProjectileWeaponCategory.BOW)
                .setTiming(timing).build();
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

    private static void fly(GameTestHelper context, Duel duel) {
        // 在同一刻里把箭推到射中为止，身体时钟不走。
        ServerPlayer shooter = duel.attacker().human.player;
        List<AbstractArrow> arrows = context.getLevel().getEntitiesOfClass(AbstractArrow.class,
                shooter.getBoundingBox().inflate(SEARCH_RADIUS), arrow -> arrow.getOwner() == shooter);
        context.assertTrue(arrows.size() == 1, "没有射出唯一一支箭：" + arrows.size());
        AbstractArrow arrow = arrows.getFirst();
        for (int tick = 0; tick < FLIGHT_LIMIT && duel.doses().isEmpty() && !arrow.isRemoved(); tick++) {
            arrow.tick();
        }
        arrow.discard();
    }

    private static boolean casting(Duel duel) {
        // 读对方身体上还有没有正在进行的施放。
        return TechniqueFabric.service().castWindow(duel.defender().human.player.getUUID()).isPresent();
    }

    private static boolean staggered(Duel duel) {
        // 只看受击这一种硬直。
        return staggerLeft(duel) > 0;
    }

    private static long staggerLeft(Duel duel) {
        // 对方受击硬直还剩多少毫秒。
        return TechniqueFabric.service().staggerRemainingMillis(duel.defender().human.player.getUUID(),
                TechniqueService.StaggerKind.HIT);
    }

    /** 两个玩家一前一后站好、打开 PVP，过了入场无敌再跑；对方背对着打他的人，自己的拳打不到人。 */
    static void duel(GameTestHelper context, Check check) {
        var attacker = new HumanCombatFixture(context);
        var defender = HumanFistGameTest.prepared(context, DosedPlayer::new);
        var server = context.getLevel().getServer();
        boolean originalPvp = server.getGameRules().get(GameRules.PVP);
        server.getGameRules().set(GameRules.PVP, true /* pvp */, server);
        Vec3 pos = attacker.human.player.position().add(0, 0, HumanCombatFixture.TARGET_DISTANCE);
        defender.human.player.snapTo(pos.x, pos.y, pos.z, 0, 0);
        defender.human.player.setGameMode(GameType.SURVIVAL);
        Duel duel = new Duel(context, attacker, defender,
                () -> server.getGameRules().set(GameRules.PVP, originalPvp, server));
        context.runAfterDelay(JOIN_INVULNERABILITY_TICKS + 1, () -> duel.closingOnFailure(() -> check.run(duel)));
    }

    /** 两个玩家摆好以后要做的检查；做完自己调 {@link Duel#end}。 */
    interface Check {
        void run(Duel duel);
    }

    record Duel(GameTestHelper context, HumanCombatFixture attacker, HumanCombatFixture defender,
                        Runnable restore) {
        List<Float> doses() {
            // 对方每次进伤害入口的剂量。
            return ((DosedPlayer) defender.human.player).doses;
        }

        void closingOnFailure(Runnable step) {
            // 断言失败也要收回两个玩家、恢复规则，别影响同批测试。
            try {
                step.run();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        void end() {
            // 检查全过：收场并报成功。
            close();
            context.succeed();
        }

        private void close() {
            // 先还原规则，再让两人下线。
            restore.run();
            attacker.close();
            defender.close();
        }
    }

    /** 只多记每次挨打的剂量和落点组，别的都是原版玩家。 */
    static final class DosedPlayer extends ServerPlayer {
        final List<Float> doses = new ArrayList<>();
        /** 每次挨打时落点作用域给的组；没走落点记空串。 */
        final List<String> groups = new ArrayList<>();

        DosedPlayer(MinecraftServer server, ServerLevel world, GameProfile profile, ClientInformation information) {
            // 参数原样交给原版。
            super(server, world, profile, information);
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            // 26.2 服务端伤害统一走这里。
            doses.add(amount);
            groups.add(TechniquePlacementScope.aimedGroup(this, source).orElse(""));
            return super.hurtServer(level, source, amount);
        }
    }
}
