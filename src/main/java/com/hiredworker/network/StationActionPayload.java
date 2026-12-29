package com.hiredworker.network;

import com.hiredworker.HiredWorkerMod;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public record StationActionPayload(
        BlockPos pos,
        int actionId,
        int diamondAmount,
        int taskId
) implements CustomPayload {
    public static final int ACTION_HIRE = 0;
    public static final int ACTION_SET_TASK = 1;
    public static final int ACTION_RECALL = 2;
    public static final int ACTION_COLLECT = 3;

    public static final Id<StationActionPayload> ID =
            new Id<>(Identifier.of(HiredWorkerMod.MOD_ID, "station_action"));

    public static final PacketCodec<RegistryByteBuf, StationActionPayload> CODEC = PacketCodec.of(
            (value, buf) -> {
                buf.writeBlockPos(value.pos);
                buf.writeVarInt(value.actionId);
                buf.writeVarInt(value.diamondAmount);
                buf.writeVarInt(value.taskId);
            },
            buf -> new StationActionPayload(
                    buf.readBlockPos(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readVarInt()
            )
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
