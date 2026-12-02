package dev.kizuna.meridian.human.fabric;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import java.util.UUID;

/**
 * 采集功法宿主事实不许载区块。区块卸载时原版在 DistanceManager.runAllUpdates 里逐个降级区块、发实体卸载回调；
 * 若这时有人重新采集事实并读脚下方块，原版判降级中的区块不在，同步再跑一遍 runAllUpdates，服务器崩在
 * ReferenceOpenHashSet 上（生人 0c6abc0 那一次）。这里用一个远处、没有票的区块代替「降级中」：两者对
 * hasChunk 都是假，读方块都会走同步载入。玩家只构造不登录，免得登录给它所在区块上票。
 */
public final class HumanTechniqueFactsGameTest {
    /** 离测试结构足够远，测试服不会有票压着这里。 */
    private static final int FAR = 20_000;

    @GameTest
    public void inspectingFactsNeverLoadsTheChunk(GameTestHelper context) {
        // 玩家站在不就绪的区块上，采集事实前后区块都不该载入，攀爬按否回报。
        var level = context.getLevel();
        var at = context.absolutePos(BlockPos.ZERO).offset(FAR, 0, FAR);
        int chunkX = SectionPos.blockToSectionCoord(at.getX());
        int chunkZ = SectionPos.blockToSectionCoord(at.getZ());
        context.assertTrue(!level.hasChunk(chunkX, chunkZ), "远处区块本来就是就绪的，这一测不成立");
        var player = new ServerPlayer(level.getServer(), level,
                new GameProfile(UUID.randomUUID(), "facts_probe"), ClientInformation.createDefault());
        player.setPos(Vec3.atBottomCenterOf(at));
        var facts = HumanTechniqueFacts.inspect(player);
        context.assertTrue(!level.hasChunk(chunkX, chunkZ), "采集功法事实时把不就绪的区块同步载了进来");
        context.assertTrue(!facts.getClimbing(), "区块不就绪却报了在攀爬");
        context.succeed();
    }
}
