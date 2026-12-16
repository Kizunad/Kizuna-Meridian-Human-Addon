package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.server.EffectHandling;
import dev.kizuna.meridian.technique.server.TechniqueEffectEvent;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 练身卷两门功法的处理器（经功法库 EFFECT_HANDLER 认领，照打木桩的 block_work 写法）：
 * 举石锁 {@code meridian_human_host:stone_lock_lift} 每个事件查主手还拿着石锁；
 * 铁砂掌 {@code meridian_human_host:sand_palm} 第一个事件锁定面前的砂盆，之后每个事件查砂盆还在。
 * 不合要求就拒绝，功法库以 EFFECT_REJECTED 结束这次施放（练法就不记）。
 */
final class HumanTrainingDrills {
    static final String STONE_LOCK_LIFT = HumanWhetstone.NAMESPACE + ":stone_lock_lift";
    static final String SAND_PALM = HumanWhetstone.NAMESPACE + ":sand_palm";
    static final String NO_STONE_LOCK = "要拿着石锁";
    static final String NO_SAND_BASIN = "要对着砂盆";
    static final String CASTER_MISSING = "练功的人不在当前服务器";
    /** 砂盆要在正前方这么多度以内（水平面上）。 */
    private static final double FRONT_HALF_ANGLE_DEGREES = 45;
    private static final double BLOCK_CENTER = 0.5;
    private static final Map<CastKey, BlockPos> BASINS = new HashMap<>();
    private static Supplier<MinecraftServer> server;

    private record CastKey(UUID entityUuid, String castId) { }

    private HumanTrainingDrills() {
        // 状态按施放保存，随施放结束和服务器停止释放。
    }

    static void initialize(Supplier<MinecraftServer> activeServer) {
        // 只认本仓两个处理器 ID，其余 block_work 交给别的附属。
        server = activeServer;
        TechniqueFabric.EFFECT_HANDLER.register(HumanTrainingDrills::handle);
        TechniqueFabric.CAST_ENDED.register(event -> BASINS.remove(new CastKey(event.entityUuid(), event.castId())));
        ServerLifecycleEvents.SERVER_STOPPED.register(stopped -> BASINS.clear());
    }

    private static EffectHandling handle(TechniqueEffectEvent event) {
        EffectIntent intent = event.intent();
        if (!intent.hasBlockWork()) {
            return EffectHandling.notApplicable();
        }
        String processor = intent.getBlockWork().getProcessorId();
        if (!processor.equals(STONE_LOCK_LIFT) && !processor.equals(SAND_PALM)) {
            return EffectHandling.notApplicable();
        }
        MinecraftServer current = server.get();
        ServerPlayer player = current == null ? null : current.getPlayerList().getPlayer(event.entityUuid());
        if (player == null) {
            return EffectHandling.rejected(CASTER_MISSING);
        }
        if (processor.equals(STONE_LOCK_LIFT)) {
            return lift(player);
        }
        return palm(player, new CastKey(event.entityUuid(), intent.getCastId()),
                intent.getBlockWork().getMaximumDistance().getValue());
    }

    private static EffectHandling lift(ServerPlayer player) {
        // 举石锁：整套里每个事件都要主手拿着石锁，中途放下或换手就中断。
        if (player.getMainHandItem().is(HumanTrainingProps.STONE_LOCKS)) {
            return EffectHandling.handled();
        }
        player.sendOverlayMessage(Component.translatable("message.meridian_human_host.stone_lock_lift.no_lock"));
        return EffectHandling.rejected(NO_STONE_LOCK);
    }

    private static EffectHandling palm(ServerPlayer player, CastKey key, double reach) {
        // 铁砂掌：第一个事件找面前够得着的砂盆并锁住，之后砂盆被挖掉就中断。
        BlockPos locked = BASINS.get(key);
        if (locked != null) {
            if (player.level().getBlockState(locked).is(HumanTrainingProps.SAND_BASINS)) {
                return EffectHandling.handled();
            }
            BASINS.remove(key);
            return EffectHandling.rejected(NO_SAND_BASIN);
        }
        Optional<BlockPos> basin = basinInFront(player, reach);
        if (basin.isEmpty()) {
            player.sendOverlayMessage(Component.translatable("message.meridian_human_host.sand_palm.no_basin"));
            return EffectHandling.rejected(NO_SAND_BASIN);
        }
        BASINS.put(key, basin.get());
        return EffectHandling.handled();
    }

    static Optional<BlockPos> basinInFront(ServerPlayer player, double reach) {
        // 脚下一层到腰高一层里，水平距离够得着、偏离正前方不超过 45° 的砂盆，取最近的一个（砂盆放在地上，不要求低头瞄）。
        BlockPos feet = player.blockPosition();
        int radius = (int) Math.ceil(reach);
        Vec3 facing = Vec3.directionFromRotation(0, player.getYRot());
        double cos = Math.cos(Math.toRadians(FRONT_HALF_ANGLE_DEGREES));
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-radius, -1, -radius), feet.offset(radius, 1, radius))) {
            if (!player.level().getBlockState(pos).is(HumanTrainingProps.SAND_BASINS)) {
                continue;
            }
            Vec3 offset = new Vec3(pos.getX() + BLOCK_CENTER - player.getX(), 0,
                    pos.getZ() + BLOCK_CENTER - player.getZ());
            double distance = offset.length();
            boolean outOfReach = distance > reach || distance < 1e-6 || distance >= bestDistance;
            if (outOfReach || offset.normalize().dot(facing) < cos) {
                continue;
            }
            best = pos.immutable();
            bestDistance = distance;
        }
        return Optional.ofNullable(best);
    }
}
