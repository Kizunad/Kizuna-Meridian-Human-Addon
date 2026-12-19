package dev.kizuna.meridian.human.fabric;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

import dev.kizuna.meridian.human.server.HumanGrowth;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

/**
 * 练身器械和日常练法经正式玩家宿主走一遍：石锁、砂盆是有形方块（不是整块）；铁砂掌找得到面前的砂盆、背对时找不到；
 * 踏阶认正前方一格顶面实心、上面两格空着的台阶；闭气潜水按份记、当天记满 20 份后不再记，第二天从头记。
 */
public final class HumanTrainingPropsGameTest {
    private static final long MILLIS_PER_TICK = 50;
    private static final double REACH = 2;
    private static final float FACING_SOUTH = 0;
    private static final float FACING_NORTH = 180;
    private static final int DAILY_CAP = 20;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void propsAreShapedBlocksAndStoneLockIsTagged(GameTestHelper context) {
        // 放下来的石锁和砂盆外形都比一整格小；石锁物品在举石锁要的物品标签里，一次只拿一个。
        BlockPos lock = new BlockPos(1, 1, 1);
        BlockPos basin = new BlockPos(3, 1, 1);
        context.setBlock(lock, HumanTrainingProps.STONE_LOCK);
        context.setBlock(basin, HumanTrainingProps.SAND_BASIN);
        for (BlockPos pos : new BlockPos[] {lock, basin}) {
            var state = context.getBlockState(pos);
            var shape = state.getShape(context.getLevel(), context.absolutePos(pos));
            context.assertFalse(shape.isEmpty(), "器械没有碰撞外形");
            context.assertTrue(shape.bounds().maxY < 1, "器械外形顶满了一整格：" + shape.bounds());
        }
        var stack = new ItemStack(HumanTrainingProps.STONE_LOCK_ITEM);
        context.assertTrue(stack.is(HumanTrainingProps.STONE_LOCKS), "石锁物品不在 stone_locks 标签里");
        context.assertTrue(stack.getMaxStackSize() == 1, "石锁该一次只拿一个");
        context.assertTrue(context.getBlockState(basin).is(HumanTrainingProps.SAND_BASINS), "砂盆不在 sand_basins 标签里");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sandPalmFindsTheBasinInFrontOnly(GameTestHelper context) {
        // 人站在 (1,1,1)，砂盆在正南一格：面朝南找得到，转身朝北找不到。
        BlockPos basin = new BlockPos(1, 1, 2);
        context.setBlock(basin, HumanTrainingProps.SAND_BASIN);
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            Vec3 feet = Vec3.atBottomCenterOf(context.absolutePos(new BlockPos(1, 1, 1)));
            fixture.player.snapTo(feet.x, feet.y, feet.z, FACING_SOUTH, 0);
            var found = HumanTrainingDrills.blockInFront(fixture.player, REACH, HumanTrainingProps.SAND_BASINS);
            context.assertTrue(found.isPresent() && found.get().equals(context.absolutePos(basin)),
                    "面朝砂盆没找到：" + found);
            fixture.player.snapTo(feet.x, feet.y, feet.z, FACING_NORTH, 0);
            context.assertTrue(HumanTrainingDrills.blockInFront(fixture.player, REACH, HumanTrainingProps.SAND_BASINS)
                    .isEmpty(), "背对砂盆也找到了");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void stepUpNeedsABottomSlabWithRoomAbove(GameTestHelper context) {
        // 人站在 (1,1,1) 面朝南：正南一块下半砖算台阶；顶上压一格石头、换成上半砖、双层砖、整块石头、挖空，都不算。
        BlockPos step = new BlockPos(1, 1, 2);
        var slab = Blocks.STONE_SLAB.defaultBlockState();
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            Vec3 feet = Vec3.atBottomCenterOf(context.absolutePos(new BlockPos(1, 1, 1)));
            fixture.player.snapTo(feet.x, feet.y, feet.z, FACING_SOUTH, 0);
            BlockPos ahead = fixture.player.blockPosition().relative(fixture.player.getDirection());
            context.assertTrue(ahead.equals(context.absolutePos(step)), "正前方算错了：" + ahead);
            context.setBlock(step, slab);
            context.assertTrue(isStep(fixture, ahead), "下半砖不算台阶");
            context.setBlock(step.above(2), Blocks.STONE);
            context.assertFalse(isStep(fixture, ahead), "台阶顶上被堵还算台阶");
            context.setBlock(step.above(2), Blocks.AIR);
            context.setBlock(step, slab.setValue(SlabBlock.TYPE, SlabType.TOP));
            context.assertFalse(isStep(fixture, ahead), "上半砖也算半格台阶");
            context.setBlock(step, slab.setValue(SlabBlock.TYPE, SlabType.DOUBLE));
            context.assertFalse(isStep(fixture, ahead), "双层砖也算半格台阶");
            context.setBlock(step, Blocks.STONE);
            context.assertFalse(isStep(fixture, ahead), "整块石头也算半格台阶");
            context.setBlock(step, Blocks.AIR);
            context.assertFalse(isStep(fixture, ahead), "空地也算台阶");
        }
        context.succeed();
    }

    private static boolean isStep(HumanTechniqueTestPlayer fixture, BlockPos pos) {
        // 用随包的踏阶标签查这一格。
        return HumanTrainingDrills.isStep(fixture.player, pos, HumanTrainingProps.DRILL_STEPS);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void divingSharesStopAtTheDailyCapAndResetNextDay(GameTestHelper context) {
        // 随包配置：闭气潜水当天记满 20 份后再记不进；换一天又能记，份数从 1 重数。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            HumanPlayerBody body = fixture.body();
            long now = Math.multiplyExact(context.getLevel().getServer().overworld().getGameTime(), MILLIS_PER_TICK);
            for (int share = 0; share < DAILY_CAP; share++) {
                context.assertTrue(body.recordTimedShare(now, HumanTimedMethods.DIVE, 3), "第 " + share + " 份没记上");
            }
            context.assertFalse(body.recordTimedShare(now, HumanTimedMethods.DIVE, 3), "记满 20 份还在记");
            context.assertTrue(body.recordTimedShare(now, HumanTimedMethods.DIVE, 4), "第二天没有从头记");
            var shares = HumanGrowth.read(BodyProtobuf.toMessage(body.snapshot()))
                    .getDailySharesOrThrow(HumanTimedMethods.DIVE);
            context.assertTrue(shares.getDay() == 4 && shares.getCount() == 1, "份数没跨日重数：" + shares);
        }
        context.succeed();
    }
}
