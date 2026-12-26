package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.ActivityEffort;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathAction;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathControl;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathingView;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringRequest;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringResponse;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.InspectGathering;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.FatigueRelief;
import dev.kizuna.meridian.protocol.pb.HealthMessages.RestoreFatigue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.level.GameType;

/**
 * 睡觉恢复。测试玩家不走原版逐 tick 的玩家更新（没有真实连接驱动），所以由测试自己躺下、记睡足、起床：
 * 躺下用原版 {@code startSleeping}，「睡足」把原版睡眠计数拨到 100，起床用原版 {@code stopSleepInBed}，
 * 和原版跳过夜晚时叫醒所有人是同一个入口。宿主照常在服务 tick 末尾看到这些状态变化。
 */
public final class HumanSleepGameTest {
    private static final int TIMEOUT = 300;
    private static final long MILLIS_PER_TICK = 50;
    private static final int SLEEP_DURATION = 100;
    /** 接上后给自动吐纳这么久去碰到第一颗粒子。 */
    private static final int INTAKE_TICKS = 160;
    /** 宿主每 5 tick 看一次要不要接上，多等一轮。 */
    private static final int SETTLE_TICKS = 11;
    private static final String DIAPHRAGM = "diaphragm";
    private static final double DIAPHRAGM_WATTS = 30;
    /** 躺着比站着多等两轮额外恢复（每 20 tick 一轮）。 */
    private static final int BED_TICKS = 41;
    private static final String DESTROYED_PART = "left_lower_leg";
    private static final String HURT_PART = "right_lower_leg";
    private static final double HURT_DAMAGE = 12;
    private static final double HEAL_RATIO = 0.5;
    /** 归零部位、组织、器官睡满一觉回上限的这一比例，不扣饱食度（用户 12-04 定「很慢地自愈」）。 */
    private static final double SLOW_HEAL_RATIO = 0.05;
    private static final String HURT_ORGAN = "liver";
    private static final double EPSILON = 1e-9;
    private static final double BRAIN_WATTS = 20;
    private static final double BRAIN_SECONDS = 20;
    private static final double ATTENTION_WATTS = 50;
    private static final double ATTENTION_SECONDS = 4;
    private static final int FULL_FOOD = 20;
    private static final float SATURATION = 5;
    /** 睡满回血每 1 HP 扣 3 exhaustion、4 exhaustion 折 1 点；回 9 HP 扣 6.75 点：饱和度 5 扣光，饱食度扣 2。 */
    private static final int FOOD_AFTER_HEAL = 18;
    private static final int FOOD_TICKS = 10;
    private static final int BED_HEALING_SPEED = 4;
    /** 时刻不变、往后拨一整天：下一夜。 */
    private static final String NEXT_NIGHT = "time add 24000";

    @GameTest(maxTicks = TIMEOUT)
    public void fullSleepClearsFatigueAndHealsLivingParts(GameTestHelper context) {
        // 脑和精力打到低位、一条小腿打断、另一条打掉一半，睡满一觉起床。
        var fixture = new HumanTechniqueTestPlayer(context);
        fixture.player.setGameMode(GameType.SURVIVAL);
        tire(context, fixture);
        damage(context, fixture, DESTROYED_PART, partMax(fixture, DESTROYED_PART));
        damage(context, fixture, HURT_PART, HURT_DAMAGE);
        double organMax = organMax(fixture, HURT_ORGAN);
        damageOrgan(context, fixture, HURT_ORGAN, organMax / 2);
        double organHurt = organHp(fixture, HURT_ORGAN);
        double hurt = partHp(fixture, HURT_PART);
        double expected = Math.min(partMax(fixture, HURT_PART), hurt + partMax(fixture, HURT_PART) * HEAL_RATIO);
        context.assertTrue(partHp(fixture, DESTROYED_PART) == 0, "小腿没打断");
        fixture.player.getFoodData().setFoodLevel(FULL_FOOD);
        fixture.player.getFoodData().setSaturation(SATURATION);
        sleep(context, fixture, true, () -> {
            try (fixture) {
                var body = message(fixture);
                for (var state : body.getTissueStatesList()) {
                    context.assertTrue(state.getFatigue() == 0, "睡满后组织 " + state.getId() + " 还有疲劳 " + state.getFatigue());
                }
                for (var state : body.getOrganStatesList()) {
                    context.assertTrue(state.getFatigueJoules() == 0,
                            "睡满后器官 " + state.getId() + " 还有疲劳 " + state.getFatigueJoules());
                }
                double destroyed = partHp(fixture, DESTROYED_PART);
                double slow = partMax(fixture, DESTROYED_PART) * SLOW_HEAL_RATIO;
                context.assertTrue(Math.abs(destroyed - slow) < EPSILON,
                        "HP 归零的部位睡一觉应回上限的 5%（" + slow + "），实际 " + destroyed);
                double organ = organHp(fixture, HURT_ORGAN);
                context.assertTrue(Math.abs(organ - (organHurt + organMax * SLOW_HEAL_RATIO)) < EPSILON,
                        "器官睡一觉应回上限的 5%：睡前 " + organHurt + "，睡后 " + organ);
                double healed = partHp(fixture, HURT_PART);
                context.assertTrue(Math.abs(healed - expected) < EPSILON,
                        "受伤部位睡后 HP " + healed + "，应为 " + expected + "（睡前 " + hurt + "）");
                var food = fixture.player.getFoodData();
                context.assertTrue(food.getSaturationLevel() == 0 && food.getFoodLevel() == FOOD_AFTER_HEAL,
                        "回血扣饱食度不对：饱食度 " + food.getFoodLevel() + "，饱和度 " + food.getSaturationLevel());
                context.assertTrue(restedMessages(fixture) == 1, "睡醒提示不是一条：" + restedMessages(fixture));
            }
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void fullSleepCountsOncePerNight(GameTestHelper context) {
        // 原版躺满 100 tick 就算睡足，起床再躺不用等：同一夜反复小睡只有第一次算睡满，下一夜照常。
        var fixture = new HumanTechniqueTestPlayer(context);
        tire(context, fixture);
        sleep(context, fixture, true, () -> {
            context.assertTrue(brain(fixture) == 0 && restedMessages(fixture) == 1, "第一次睡满没有生效");
            tire(context, fixture);
            sleep(context, fixture, true, () -> {
                context.assertTrue(brain(fixture) > 0, "同一夜第二次小睡又清了脑疲劳");
                context.assertTrue(restedMessages(fixture) == 1, "同一夜第二次小睡又给了睡醒提示");
                var server = context.getLevel().getServer();
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), NEXT_NIGHT);
                sleep(context, fixture, true, () -> {
                    try (fixture) {
                        context.assertTrue(brain(fixture) == 0, "下一夜睡满没有清脑疲劳");
                        context.assertTrue(restedMessages(fixture) == 2, "下一夜睡满没有睡醒提示");
                    }
                    context.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void lyingInBedRecoversFasterButShortNapIsNotFullSleep(GameTestHelper context) {
        // 两人同样累，一人躺床上一人站着；躺的恢复更快。没睡足就起床不算睡满：疲劳不清零、没有提示。
        var lying = new HumanTechniqueTestPlayer(context);
        var standing = new HumanTechniqueTestPlayer(context);
        tire(context, lying);
        tire(context, standing);
        lying.player.startSleeping(lying.player.blockPosition());
        context.runAfterDelay(BED_TICKS, () -> {
            long now = now(context);
            lying.body().settle(now);
            standing.body().settle(now);
            double lyingBrain = brain(lying);
            double standingBrain = brain(standing);
            double lyingAttention = tissue(lying, "attention_network");
            double standingAttention = tissue(standing, "attention_network");
            standing.close();
            context.assertTrue(lyingBrain < standingBrain - EPSILON,
                    "躺着的脑疲劳 " + lyingBrain + " 不比站着的 " + standingBrain + " 低");
            context.assertTrue(lyingAttention < standingAttention - EPSILON,
                    "躺着的精力疲劳 " + lyingAttention + " 不比站着的 " + standingAttention + " 低");
            lying.player.stopSleepInBed(false /* wakeImmediately */, true /* updateLevelForSleepingPlayers */);
            context.runAfterDelay(1, () -> {
                try (lying) {
                    context.assertTrue(brain(lying) > 0, "没睡足就起床却清了脑疲劳");
                    context.assertTrue(restedMessages(lying) == 0, "没睡足却给了睡醒提示");
                }
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void lyingInBedSpeedsUpNaturalHealing(GameTestHelper context) {
        // 原版饱食度回血计时（饱食度 20、饱和度 0 时满 80 回一次）：同样受伤、同样走 10 次饱食度 tick，
        // 躺着的计时走到 40，站着的走到 10。回多少、扣多少照原版或 Vanilla-Healing，这里只看计时快慢。
        try (var lying = new HumanTechniqueTestPlayer(context); var standing = new HumanTechniqueTestPlayer(context)) {
            for (var fixture : java.util.List.of(lying, standing)) {
                fixture.player.setGameMode(GameType.SURVIVAL);
                damage(context, fixture, HURT_PART, HURT_DAMAGE);
                // 原版生命只是身体的投影：装了 Vanilla-Healing 时 setHealth 会按身体 HP 比例重算，没装时就是这个值，都算受伤。
                fixture.player.setHealth(fixture.player.getMaxHealth() / 2);
                context.assertTrue(fixture.player.isHurt(), "打伤部位后原版生命不算受伤");
                fixture.player.getFoodData().setFoodLevel(FULL_FOOD);
                fixture.player.getFoodData().setSaturation(0);
            }
            lying.player.startSleeping(lying.player.blockPosition());
            for (int tick = 0; tick < FOOD_TICKS; tick++) {
                lying.player.getFoodData().tick(lying.player);
                standing.player.getFoodData().tick(standing.player);
            }
            int lyingTimer = regenerationTimer(lying.player);
            int standingTimer = regenerationTimer(standing.player);
            context.assertTrue(standingTimer == FOOD_TICKS, "站着的回血计时 " + standingTimer + "，应为 " + FOOD_TICKS);
            context.assertTrue(lyingTimer == FOOD_TICKS * BED_HEALING_SPEED,
                    "躺着的回血计时 " + lyingTimer + "，应为 " + FOOD_TICKS * BED_HEALING_SPEED);
        }
        context.succeed();
    }

    private static int regenerationTimer(Player player) {
        try {
            Field timer = FoodData.class.getDeclaredField("tickTimer");
            timer.setAccessible(true);
            return timer.getInt(player.getFoodData());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("读不到原版回血计时", failure);
        }
    }

    @GameTest(maxTicks = TIMEOUT)
    public void fullSleepPausesAutomaticBreathingAndResumesIt(GameTestHelper context) {
        // 用户 12-26：睡一觉起来自动吐纳要自己接上。躺着时照旧不吐纳，睡满的结果与之前在不在修炼无关。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        begin(context, fixture, true /* automatic */);
        fixture.player.startSleeping(fixture.player.blockPosition());
        context.runAfterDelay(1, () -> {
            context.assertTrue(!fixture.body().breathingActive() && !fixture.body().gatheringConnected(),
                    "躺下后还在吐纳");
            context.assertTrue(fixture.body().breathingToResume(), "躺下没记住自动吐纳开着");
            setSleepCounter(fixture.player, SLEEP_DURATION);
            context.runAfterDelay(1, () -> {
                getUp(fixture);
                context.runAfterDelay(1, () -> {
                    context.assertTrue(fixture.body().breathingActive() && fixture.body().breathingAutomatic(),
                            "睡满起床没接上自动吐纳");
                    context.assertTrue(!fixture.body().breathingToResume(), "接上以后意图没清");
                    context.assertTrue(overlays(fixture, HumanLang.SLEEP_RESTED_BREATHING) == 1
                            && restedMessages(fixture) == 0 && overlays(fixture, HumanLang.BREATHING_RESUMED) == 0,
                            "睡满又接上吐纳应只有一句合起来的提示");
                    context.runAfterDelay(INTAKE_TICKS, () -> {
                        try (fixture) {
                            var breath = inspect(context, fixture);
                            context.assertTrue(breath.getActive() && breath.getAbsorbedQi() > 0,
                                    "接上以后没真的吸到气：" + breath.getStatus() + " " + breath.getAbsorbedQi());
                        }
                        context.succeed();
                    });
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void shortNapResumesAutomaticBreathing(GameTestHelper context) {
        // 没睡满就起床（自己起来、被打醒、床没了，都是原版叫醒这一个入口）也接上。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        begin(context, fixture, true /* automatic */);
        sleep(context, fixture, false, () -> {
            try (fixture) {
                context.assertTrue(fixture.body().breathingActive(), "没睡满起床没接上自动吐纳");
                context.assertTrue(overlays(fixture, HumanLang.BREATHING_RESUMED) == 1, "接上了没提示");
            }
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void onlyAutomaticBreathingResumes(GameTestHelper context) {
        // 躺下前没开吐纳的、手动吐纳的、躺着时按了结束的，起床后都不许自己开。
        var idle = new HumanTechniqueTestPlayer(context);
        var manual = new HumanTechniqueTestPlayer(context);
        var ended = new HumanTechniqueTestPlayer(context);
        var all = List.of(idle, manual, ended);
        all.forEach(HumanBodyViewTrafficGameTest::unlock);
        begin(context, manual, false /* automatic */);
        begin(context, ended, true /* automatic */);
        all.forEach(fixture -> fixture.player.startSleeping(fixture.player.blockPosition()));
        context.runAfterDelay(1, () -> {
            context.assertTrue(ended.body().breathingToResume() && !manual.body().breathingToResume()
                    && !idle.body().breathingToResume(), "躺下时记的意图不对");
            send(context, ended, BreathControl.newBuilder().setAction(BreathAction.END_BREATHING).setSequence(2));
            all.forEach(HumanSleepGameTest::getUp);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                try (idle; manual; ended) {
                    context.assertTrue(!idle.body().breathingActive(), "没开过吐纳，起床自己开了");
                    context.assertTrue(!manual.body().breathingActive(), "手动吐纳起床自己开了");
                    context.assertTrue(!ended.body().breathingActive(), "躺着时按了结束，起床又自己开了");
                }
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void relogWhileAsleepResumesAfterGettingUp(GameTestHelper context) {
        // 躺着下线：存档里带着意图；同一玩家再进来，人醒着就接上。
        var first = new HumanTechniqueTestPlayer(context);
        UUID id = first.player.getUUID();
        HumanBodyViewTrafficGameTest.unlock(first);
        begin(context, first, true /* automatic */);
        first.player.startSleeping(first.player.blockPosition());
        context.runAfterDelay(1, () -> {
            first.close();
            var saved = HumanWorldState.read(HumanTechniqueHost.state().save(new CompoundTag())).find(id);
            context.assertTrue(saved.breathingToResume(), "存档读回来丢了躺下前的自动吐纳");
            var again = new HumanTechniqueTestPlayer(context, id);
            if (again.player.isSleeping()) {
                getUp(again);
            }
            context.runAfterDelay(SETTLE_TICKS, () -> {
                try (again) {
                    context.assertTrue(again.body().breathingActive() && again.body().breathingAutomatic(),
                            "睡着时重登，起来后没接上自动吐纳");
                    context.assertTrue(overlays(again, HumanLang.BREATHING_RESUMED) == 1, "重登接上了没提示");
                }
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void leavingAwakeStillEndsAutomaticBreathing(GameTestHelper context) {
        // 没睡觉的断线照旧结束自动吐纳，再进来不自己开。
        var first = new HumanTechniqueTestPlayer(context);
        UUID id = first.player.getUUID();
        HumanBodyViewTrafficGameTest.unlock(first);
        begin(context, first, true /* automatic */);
        first.close();
        var again = new HumanTechniqueTestPlayer(context, id);
        context.runAfterDelay(SETTLE_TICKS, () -> {
            try (again) {
                context.assertTrue(!again.body().breathingActive(), "清醒着重登后自动吐纳自己开了");
            }
            context.succeed();
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void travelFromBedResumesAutomaticBreathing(GameTestHelper context) {
        // 躺着时被传送去别的维度，起身后在新维度接上。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        begin(context, fixture, true /* automatic */);
        fixture.player.startSleeping(fixture.player.blockPosition());
        context.runAfterDelay(1, () -> {
            HumanBodyViewTrafficGameTest.travelToNether(context, fixture);
            if (fixture.player.isSleeping()) {
                getUp(fixture);
            }
            context.runAfterDelay(SETTLE_TICKS, () -> {
                try (fixture) {
                    context.assertTrue(fixture.body().breathingActive(), "从床上换维度，起来后没接上自动吐纳");
                }
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void tiredDiaphragmWaitsThenResumes(GameTestHelper context) {
        // 起床时膈肌耐力在暂停线下：不硬开，窗口里自动仍勾着；养回来再自己接上。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        begin(context, fixture, true /* automatic */);
        fixture.player.startSleeping(fixture.player.blockPosition());
        context.runAfterDelay(1, () -> {
            exhaustDiaphragm(context, fixture);
            getUp(fixture);
            context.runAfterDelay(1, () -> {
                var waiting = inspect(context, fixture);
                context.assertTrue(!waiting.getActive() && waiting.getAutomatic()
                                && waiting.getStatus().equals(HumanBreathingIntent.WAITING_STAMINA),
                        "耐力不够时应等着：" + waiting.getActive() + " " + waiting.getAutomatic() + " "
                                + waiting.getStatus() + " " + waiting.getStaminaRatio());
                context.assertTrue(overlays(fixture, HumanLang.BREATHING_RESUMED) == 0, "还没接上就提示了");
                restDiaphragm(context, fixture);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    try (fixture) {
                        context.assertTrue(fixture.body().breathingActive(), "耐力养回来没接上自动吐纳");
                        context.assertTrue(overlays(fixture, HumanLang.BREATHING_RESUMED) == 1, "接上了没提示");
                    }
                    context.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = TIMEOUT)
    public void windedInBedDropsTheResume(GameTestHelper context) {
        // 岔气那条路照旧：打断的自动吐纳不自己接，躺着时挨上也一样。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        begin(context, fixture, true /* automatic */);
        fixture.player.startSleeping(fixture.player.blockPosition());
        context.runAfterDelay(1, () -> {
            context.assertTrue(fixture.body().breathingToResume(), "躺下没记住自动吐纳开着");
            TechniqueAfflictions.apply(fixture.player,
                    TargetStatus.newBuilder().setStatusId(HumanDazeWinding.WINDED).build(), 1 /* scale */);
            context.runAfterDelay(2, () -> {
                getUp(fixture);
                context.runAfterDelay(SETTLE_TICKS, () -> {
                    try (fixture) {
                        context.assertTrue(!fixture.body().breathingActive(), "岔气打断的自动吐纳起床又开了");
                    }
                    context.succeed();
                });
            });
        });
    }

    private static void begin(GameTestHelper context, HumanTechniqueTestPlayer fixture, boolean automatic) {
        // 和吐纳窗口点「开始」一样。
        var response = send(context, fixture, BreathControl.newBuilder().setAction(BreathAction.BEGIN_BREATHING)
                .setAutomatic(automatic).setSequence(1));
        context.assertTrue(response.hasView() && fixture.body().breathingActive(), "吐纳没开起来：" + response);
    }

    private static GatheringResponse send(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                          BreathControl.Builder control) {
        return fixture.body().gather(now(context), GatheringRequest.newBuilder().setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString()).setBodyId(fixture.player.getStringUUID())
                .setBreath(control).build());
    }

    private static BreathingView inspect(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 和打开吐纳窗口时的查询一样，不改吐纳。
        var response = fixture.body().gather(now(context), GatheringRequest.newBuilder().setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString()).setBodyId(fixture.player.getStringUUID())
                .setInspect(InspectGathering.getDefaultInstance()).build());
        context.assertTrue(response.hasView(), "查不到吐纳：" + response);
        return response.getView().getBreathing();
    }

    private static void getUp(HumanTechniqueTestPlayer fixture) {
        fixture.player.stopSleepInBed(false /* wakeImmediately */, true /* updateLevelForSleepingPlayers */);
    }

    private static void exhaustDiaphragm(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 走可信活动记膈肌做功，直到疲劳占到耐力的四成（余六成，低于八成的暂停线）。
        fixture.body().settle(now(context));
        double endurance = message(fixture).getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getId().equals(DIAPHRAGM)).findFirst().orElseThrow()
                .getCapacity().getEnduranceJoules();
        fixture.body().applyInheritance(BodyActivity.newBuilder()
                .addEfforts(ActivityEffort.newBuilder().setTissueId(DIAPHRAGM)
                        .setWatts(DIAPHRAGM_WATTS).setSeconds(endurance * 0.4 / DIAPHRAGM_WATTS)).build());
        context.assertTrue(tissue(fixture, DIAPHRAGM) > 0, "膈肌没累着");
    }

    private static void restDiaphragm(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 用健康事务把膈肌疲劳清掉，等于歇够了。
        fixture.body().settle(now(context));
        var body = message(fixture);
        var relief = RestoreFatigue.newBuilder().setSourceId(HumanSleep.SOURCE_ID)
                .addDoses(FatigueRelief.newBuilder().setTissueId(DIAPHRAGM).setAmount(tissue(fixture, DIAPHRAGM)));
        var response = fixture.body().applyHealth(now(context), RequestEnvelope.newBuilder().setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString())
                .setBodyCommand(BodyCommand.newBuilder().setBodyId(body.getId())
                        .setExpectedRevision(body.getRevision()).setRestoreFatigue(relief)).build());
        context.assertTrue(!response.hasFailure(), "清膈肌疲劳被拒：" + response);
    }

    @GameTest(maxTicks = TIMEOUT)
    public void breathingWorksAgainAfterGettingUp(GameTestHelper context) {
        // 躺下关掉了修炼场景；起床后要重新接上，否则再开吐纳时会话为空，宿主报错把身体暂停到重登。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        sleep(context, fixture, false, () -> {
            try (fixture) {
                var control = BreathControl.newBuilder().setAction(BreathAction.BEGIN_BREATHING)
                        .setAutomatic(true /* automatic */).setSequence(1).build();
                var request = GatheringRequest.newBuilder().setProtocolVersion(1)
                        .setRequestId(UUID.randomUUID().toString())
                        .setBodyId(fixture.player.getStringUUID()).setBreath(control).build();
                RuntimeException failure = null;
                try {
                    var response = fixture.body().gather(now(context), request);
                    context.assertTrue(response.hasView() && fixture.body().breathingActive(),
                            "起床后吐纳开不起来：" + response);
                } catch (RuntimeException thrown) {
                    failure = thrown;
                }
                context.assertTrue(failure == null, "起床后开吐纳出错：" + failure);
            }
            context.succeed();
        });
    }

    /** 躺下，等宿主看到；按需记睡足；起床，等宿主结算完再往下。 */
    private static void sleep(GameTestHelper context, HumanTechniqueTestPlayer fixture, boolean full, Runnable next) {
        fixture.player.startSleeping(fixture.player.blockPosition());
        context.runAfterDelay(1, () -> {
            if (full) {
                setSleepCounter(fixture.player, SLEEP_DURATION);
            }
            context.assertTrue(fixture.player.isSleepingLongEnough() == full, "睡足状态没拨对");
            context.runAfterDelay(1, () -> {
                fixture.player.stopSleepInBed(false /* wakeImmediately */, true /* updateLevelForSleepingPlayers */);
                context.runAfterDelay(1, next);
            });
        });
    }

    private static void setSleepCounter(Player player, int ticks) {
        try {
            Field counter = Player.class.getDeclaredField("sleepCounter");
            counter.setAccessible(true);
            counter.setInt(player, ticks);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("拨不了原版睡眠计数", failure);
        }
    }

    private static void tire(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 走可信活动记一笔脑和精力（注意组织）做功，与修炼扣耐力同一条事务。
        var body = fixture.body();
        body.settle(now(context));
        body.applyInheritance(BodyActivity.newBuilder()
                .addEfforts(ActivityEffort.newBuilder().setOrganId("brain").setWatts(BRAIN_WATTS).setSeconds(BRAIN_SECONDS))
                .addEfforts(ActivityEffort.newBuilder().setTissueId("attention_network")
                        .setWatts(ATTENTION_WATTS).setSeconds(ATTENTION_SECONDS))
                .build());
        context.assertTrue(brain(fixture) > 0 && tissue(fixture, "attention_network") > 0, "没打出疲劳");
    }

    private static void damage(GameTestHelper context, HumanTechniqueTestPlayer fixture, String part, double hp) {
        // 可信健康协议提交精确损伤，CUSTOM 不另分到组织。
        var body = BodyProtobuf.toMessage(fixture.body().snapshot());
        var damage = DamageBody.newBuilder().setSourceId("human_test:sleep").setDamageType("human_test:sleep")
                .setKind(DamageKind.CUSTOM).setHit(HealthTarget.newBuilder().setPartId(part)).setDamageHp(hp).build();
        var command = BodyCommand.newBuilder().setBodyId(body.getId()).setExpectedRevision(body.getRevision())
                .setDamageBody(damage).build();
        String id = UUID.randomUUID().toString();
        var effect = RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(id).setBodyCommand(command).build();
        var request = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setSubjectId(fixture.player.getStringUUID()).setEffect(effect).build();
        var response = HealthHostProtobuf.decodeResponse(new HumanHealthHost().exchange(
                HealthHostProtobuf.encodeRequest(request)));
        context.assertTrue(response.hasBody(), "损伤提交失败：" + response);
    }

    private static void damageOrgan(GameTestHelper context, HumanTechniqueTestPlayer fixture, String organ,
                                    double hp) {
        // 同 damage，目标换成器官。
        var body = BodyProtobuf.toMessage(fixture.body().snapshot());
        var damage = DamageBody.newBuilder().setSourceId("human_test:sleep").setDamageType("human_test:sleep")
                .setKind(DamageKind.CUSTOM).setHit(HealthTarget.newBuilder().setOrganId(organ)).setDamageHp(hp).build();
        var command = BodyCommand.newBuilder().setBodyId(body.getId()).setExpectedRevision(body.getRevision())
                .setDamageBody(damage).build();
        String id = UUID.randomUUID().toString();
        var effect = RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(id).setBodyCommand(command).build();
        var request = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setSubjectId(fixture.player.getStringUUID()).setEffect(effect).build();
        var response = HealthHostProtobuf.decodeResponse(new HumanHealthHost().exchange(
                HealthHostProtobuf.encodeRequest(request)));
        context.assertTrue(response.hasBody(), "器官损伤提交失败：" + response);
    }

    private static double organHp(HumanTechniqueTestPlayer fixture, String id) {
        return message(fixture).getOrganStatesList().stream().filter(state -> state.getId().equals(id))
                .findFirst().orElseThrow().getHp();
    }

    private static double organMax(HumanTechniqueTestPlayer fixture, String id) {
        return message(fixture).getStructure().getOrgansList().stream().filter(organ -> organ.getId().equals(id))
                .findFirst().orElseThrow().getMaxHp();
    }

    private static long restedMessages(HumanTechniqueTestPlayer fixture) {
        return overlays(fixture, HumanLang.SLEEP_RESTED);
    }

    private static long overlays(HumanTechniqueTestPlayer fixture, String key) {
        // 发到动作条的某一句有几条。
        return fixture.connection.packets().stream()
                .filter(ClientboundSystemChatPacket.class::isInstance)
                .map(ClientboundSystemChatPacket.class::cast)
                .filter(ClientboundSystemChatPacket::overlay)
                .filter(packet -> packet.content().getContents() instanceof TranslatableContents contents
                        && contents.getKey().equals(key))
                .count();
    }

    private static BodyMessages.BodySnapshot message(HumanTechniqueTestPlayer fixture) {
        return BodyProtobuf.toMessage(fixture.body().snapshot());
    }

    private static double brain(HumanTechniqueTestPlayer fixture) {
        return message(fixture).getOrganStatesList().stream().filter(state -> state.getId().equals("brain"))
                .findFirst().orElseThrow().getFatigueJoules();
    }

    private static double tissue(HumanTechniqueTestPlayer fixture, String id) {
        return message(fixture).getTissueStatesList().stream().filter(state -> state.getId().equals(id))
                .findFirst().orElseThrow().getFatigue();
    }

    private static double partHp(HumanTechniqueTestPlayer fixture, String id) {
        return message(fixture).getPartStatesList().stream().filter(state -> state.getId().equals(id))
                .findFirst().orElseThrow().getHp();
    }

    private static double partMax(HumanTechniqueTestPlayer fixture, String id) {
        return message(fixture).getStructure().getPartsList().stream().filter(part -> part.getId().equals(id))
                .findFirst().orElseThrow().getMaxHp();
    }

    private static long now(GameTestHelper context) {
        return context.getLevel().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
    }
}
