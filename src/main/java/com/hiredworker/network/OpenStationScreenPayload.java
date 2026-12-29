package com.hiredworker.network;

import com.hiredworker.HiredWorkerMod;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public record OpenStationScreenPayload(
        BlockPos pos,
        boolean active,
        int remainingSeconds,
        int taskId,
        String ownerName,
        int storedItems,
        int playerDiamonds
) implements CustomPayload {
    public static final Id<OpenStationScreenPayload> ID =
            new Id<>(Identifier.of(HiredWorkerMod.MOD_ID, "open_station_screen"));

    public static final PacketCodec<RegistryByteBuf, OpenStationScreenPayload> CODEC = PacketCodec.of(
            (value, buf) -> {
                buf.writeBlockPos(value.pos);
                buf.writeBoolean(value.active);
                buf.writeVarInt(value.remainingSeconds);
                buf.writeVarInt(value.taskId);
                buf.writeString(value.ownerName);
                buf.writeVarInt(value.storedItems);
                buf.writeVarInt(value.playerDiamonds);
            },
            buf -> new OpenStationScreenPayload(
                    buf.readBlockPos(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readString(),
                    buf.readVarInt(),
                    buf.readVarInt()
            )
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
