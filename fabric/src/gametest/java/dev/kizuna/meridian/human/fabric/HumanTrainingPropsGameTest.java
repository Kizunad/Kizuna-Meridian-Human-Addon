package dev.kizuna.meridian.human.fabric;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

import dev.kizuna.meridian.human.server.HumanGrowth;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 练身器械和日常练法经正式玩家宿主走一遍：石锁、砂盆是有形方块（不是整块）；铁砂掌找得到面前的砂盆、背对时找不到；
 * 闭气潜水按份记、当天记满 20 份后不再记，第二天从头记。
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
            var found = HumanTrainingDrills.basinInFront(fixture.player, REACH);
            context.assertTrue(found.isPresent() && found.get().equals(context.absolutePos(basin)),
                    "面朝砂盆没找到：" + found);
            fixture.player.snapTo(feet.x, feet.y, feet.z, FACING_NORTH, 0);
            context.assertTrue(HumanTrainingDrills.basinInFront(fixture.player, REACH).isEmpty(), "背对砂盆也找到了");
        }
        context.succeed();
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
