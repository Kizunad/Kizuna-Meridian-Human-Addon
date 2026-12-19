package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanDrillRules;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.server.EffectHandling;
import dev.kizuna.meridian.technique.server.TechniqueEffectEvent;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 练身器械处理器（经功法库 EFFECT_HANDLER 认领，照打木桩的 block_work 写法）。认哪些处理器 ID、各要什么，
 * 全读 {@link HumanDrillRules} 那张表：主手物品类的每个事件都查主手还拿着；面前方块类和台阶类的第一个事件锁定
 * 面前那块，之后每个事件查它还在（台阶还要顶上空着）。不合要求就拒绝，功法库以 EFFECT_REJECTED 结束这次施放（练法就不记）。
 */
final class HumanTrainingDrills {
    static final String NO_DRILL_ITEM = "主手没有拿练功的器械";
    static final String NO_DRILL_BLOCK = "面前没有练功的器械";
    static final String NO_STEP = "正前方没有能踏上去的半格台阶";
    /** 台阶上面要空出的格数：站上去的人两格高。 */
    private static final int STANDING_ROOM = 2;
    /** 台阶顶面比人脚下高这么多格：动作的根骨就升这么多。 */
    private static final double STEP_RISE = 0.5;
    private static final double RISE_TOLERANCE = 1e-3;
    static final String CASTER_MISSING = "练功的人不在当前服务器";
    /** 面前方块要在正前方这么多度以内（水平面上）。 */
    private static final double FRONT_HALF_ANGLE_DEGREES = 45;
    private static final double BLOCK_CENTER = 0.5;
    private static final Map<CastKey, BlockPos> LOCKED = new HashMap<>();
    private static Supplier<MinecraftServer> server;

    private record CastKey(UUID entityUuid, String castId) { }

    private HumanTrainingDrills() {
        // 状态按施放保存，随施放结束和服务器停止释放。
    }

    static void initialize(Supplier<MinecraftServer> activeServer) {
        // 只认器械表里的处理器 ID，其余 block_work 交给别的附属。
        server = activeServer;
        TechniqueFabric.EFFECT_HANDLER.register(HumanTrainingDrills::handle);
        TechniqueFabric.CAST_ENDED.register(event -> LOCKED.remove(new CastKey(event.entityUuid(), event.castId())));
        ServerLifecycleEvents.SERVER_STOPPED.register(stopped -> LOCKED.clear());
    }

    private static EffectHandling handle(TechniqueEffectEvent event) {
        // 表里查到这个处理器才接手；按要求种类分去查主手或查面前。
        EffectIntent intent = event.intent();
        if (!intent.hasBlockWork()) {
            return EffectHandling.notApplicable();
        }
        Optional<HumanDrillRules.Drill> drill = HumanDrillRules.configured()
                .drill(intent.getBlockWork().getProcessorId());
        if (drill.isEmpty()) {
            return EffectHandling.notApplicable();
        }
        MinecraftServer current = server.get();
        ServerPlayer player = current == null ? null : current.getPlayerList().getPlayer(event.entityUuid());
        if (player == null) {
            return EffectHandling.rejected(CASTER_MISSING);
        }
        var key = new CastKey(event.entityUuid(), intent.getCastId());
        return switch (drill.get().requirement()) {
            case HELD_ITEM -> held(player, drill.get());
            case BLOCK_IN_FRONT -> inFront(player, drill.get(), key,
                    intent.getBlockWork().getMaximumDistance().getValue());
            case STEP_IN_FRONT -> step(player, drill.get(), key);
        };
    }

    private static EffectHandling step(ServerPlayer player, HumanDrillRules.Drill drill, CastKey key) {
        // 台阶类：第一个事件锁定人正前方脚下那一格，之后每个事件查它还是一级能站人的台阶，挖掉或顶上被堵就中断。
        TagKey<Block> tag = blockTag(drill.tag());
        BlockPos locked = LOCKED.get(key);
        if (locked != null) {
            if (isStep(player, locked, tag)) {
                return EffectHandling.handled();
            }
            LOCKED.remove(key);
            return EffectHandling.rejected(NO_STEP);
        }
        BlockPos ahead = player.blockPosition().relative(player.getDirection());
        if (!isStep(player, ahead, tag)) {
            player.sendOverlayMessage(Component.translatable(drill.refusalKey()));
            return EffectHandling.rejected(NO_STEP);
        }
        LOCKED.put(key, ahead.immutable());
        return EffectHandling.handled();
    }

    static boolean isStep(ServerPlayer player, BlockPos pos, TagKey<Block> tag) {
        // 一级台阶：标签里的方块，顶面恰比人脚下高半格（上半砖、双层砖都不算），上面两格没有碰撞箱，人能站上去。
        var level = player.level();
        var state = level.getBlockState(pos);
        var shape = state.getCollisionShape(level, pos);
        if (!state.is(tag) || shape.isEmpty()) {
            return false;
        }
        double rise = pos.getY() + shape.max(Direction.Axis.Y) - player.getY();
        if (Math.abs(rise - STEP_RISE) > RISE_TOLERANCE) {
            return false;
        }
        for (int above = 1; above <= STANDING_ROOM; above++) {
            BlockPos room = pos.above(above);
            if (!level.getBlockState(room).getCollisionShape(level, room).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static EffectHandling held(ServerPlayer player, HumanDrillRules.Drill drill) {
        // 主手物品类：整套里每个事件都要主手是标签里的东西，中途放下或换手就中断。
        if (player.getMainHandItem().is(itemTag(drill.tag()))) {
            return EffectHandling.handled();
        }
        player.sendOverlayMessage(Component.translatable(drill.refusalKey()));
        return EffectHandling.rejected(NO_DRILL_ITEM);
    }

    private static EffectHandling inFront(ServerPlayer player, HumanDrillRules.Drill drill, CastKey key,
            double reach) {
        // 面前方块类：第一个事件找面前够得着的那块并锁住，之后被挖掉或换掉就中断。
        TagKey<Block> tag = blockTag(drill.tag());
        BlockPos locked = LOCKED.get(key);
        if (locked != null) {
            if (player.level().getBlockState(locked).is(tag)) {
                return EffectHandling.handled();
            }
            LOCKED.remove(key);
            return EffectHandling.rejected(NO_DRILL_BLOCK);
        }
        Optional<BlockPos> found = blockInFront(player, reach, tag);
        if (found.isEmpty()) {
            player.sendOverlayMessage(Component.translatable(drill.refusalKey()));
            return EffectHandling.rejected(NO_DRILL_BLOCK);
        }
        LOCKED.put(key, found.get());
        return EffectHandling.handled();
    }

    private static TagKey<Item> itemTag(String id) {
        // 表里的标签名在启动时已校验过带命名空间。
        return TagKey.create(Registries.ITEM, Identifier.parse(id));
    }

    private static TagKey<Block> blockTag(String id) {
        // 同上，方块标签。
        return TagKey.create(Registries.BLOCK, Identifier.parse(id));
    }

    static Optional<BlockPos> blockInFront(ServerPlayer player, double reach, TagKey<Block> tag) {
        // 脚下一层到腰高一层里，水平距离够得着、偏离正前方不超过 45° 的标签方块，取最近的一个（器械放在地上，不要求低头瞄）。
        BlockPos feet = player.blockPosition();
        int radius = (int) Math.ceil(reach);
        Vec3 facing = Vec3.directionFromRotation(0, player.getYRot());
        double cos = Math.cos(Math.toRadians(FRONT_HALF_ANGLE_DEGREES));
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(feet.offset(-radius, -1, -radius), feet.offset(radius, 1, radius))) {
            if (!player.level().getBlockState(pos).is(tag)) {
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
