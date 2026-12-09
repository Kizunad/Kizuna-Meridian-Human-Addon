package dev.kizuna.meridian.human.fabric.mixin;

import dev.kizuna.meridian.human.fabric.HumanControl;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 服务端拒绝受控玩家主动发来的物品、攻击与方块操作，并把不照意图走的移动拉回。 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ControlPacketMixin {
    @Shadow public ServerPlayer player;
    @Shadow private Vec3 awaitingPositionFromClient;

    @Inject(method = {"handlePlayerAction", "handleUseItemOn", "handleUseItem", "handleSetCarriedItem",
            "handleAttack", "handleInteract", "handleContainerClick", "handlePlaceRecipe",
            "handleContainerButtonClick", "handleSetCreativeModeSlot", "handlePickItemFromBlock",
            "handlePickItemFromEntity"}, at = @At("HEAD"), cancellable = true)
    private void meridian$rejectControlledAction(CallbackInfo callback) {
        // 网络线程先由原版排入主线程，再检查会话；攻击由 Human 直接调用，不走玩家包。
        if (player.level().getServer().isSameThread() && HumanControl.controlled(player.getUUID())) {
            player.containerMenu.sendAllDataToRemote();
            callback.cancel();
        }
    }

    @Inject(method = "handleMovePlayer", at = @At("HEAD"), cancellable = true)
    private void meridian$holdControlledMovement(ServerboundMovePlayerPacket packet, CallbackInfo callback) {
        // 网络线程的包原版会排回主线程再进来；等客户端确认定位期间原版本来就不收位置，不重复拉回。
        if (!player.level().getServer().isSameThread() || awaitingPositionFromClient != null
                || !packet.hasPosition()) {
            return;
        }
        Vec3 origin = player.position();
        Vec3 step = new Vec3(packet.getX(origin.x), packet.getY(origin.y), packet.getZ(origin.z)).subtract(origin);
        if (!HumanControl.allowsMove(player, step)) {
            // 留在服务端认可的位置，并同步客户端的预测坐标。
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
            callback.cancel();
        }
    }
}
