package com.hiredworker.client;

import com.hiredworker.network.OpenStationScreenPayload;
import com.hiredworker.network.StationActionPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public class WorkerStationScreen extends Screen {
    private final OpenStationScreenPayload data;
    private int selectedDiamonds;
    private int selectedTaskId;
    private int displayedRemainingSeconds;
    private int tickCounter;

    public WorkerStationScreen(OpenStationScreenPayload data) {
        super(Text.literal("Worker Station"));
        this.data = data;
        this.selectedDiamonds = Math.max(1, Math.min(30, Math.max(1, data.playerDiamonds())));
        this.selectedTaskId = data.taskId();
        this.displayedRemainingSeconds = data.remainingSeconds();
    }

    @Override
    public void tick() {
        super.tick();
        boolean paused = data.active() && data.taskId() == 3; // WorkerTask.NONE
        if (data.active() && !paused && displayedRemainingSeconds > 0 && ++tickCounter >= 20) {
            tickCounter = 0;
            displayedRemainingSeconds--;
        }
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int topY = Math.max(24, this.height / 2 - 96);

        if (!data.active()) {
            // Duration buttons (1 diamond = 1 minute)
            addDrawableChild(ButtonWidget.builder(Text.literal("-5"), button -> adjustDiamonds(-5))
                    .dimensions(centerX - 125, topY + 62, 42, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("-1"), button -> adjustDiamonds(-1))
                    .dimensions(centerX - 79, topY + 62, 42, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("+1"), button -> adjustDiamonds(1))
                    .dimensions(centerX - 33, topY + 62, 42, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("+5"), button -> adjustDiamonds(5))
                    .dimensions(centerX + 13, topY + 62, 42, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("+10"), button -> adjustDiamonds(10))
                    .dimensions(centerX + 59, topY + 62, 46, 20).build());

            addDrawableChild(ButtonWidget.builder(
                    Text.literal("Hire Worker (" + selectedDiamonds + " Diamonds = " + selectedDiamonds + " min)"),
                    button -> sendAction(StationActionPayload.ACTION_HIRE)
            ).dimensions(centerX - 125, topY + 90, 250, 20).build());
        } else {
            addDrawableChild(ButtonWidget.builder(
                    Text.literal("Recall Worker to Station"),
                    button -> sendAction(StationActionPayload.ACTION_RECALL)
            ).dimensions(centerX - 125, topY + 72, 250, 20).build());
        }

        addDrawableChild(ButtonWidget.builder(
                Text.literal("Collect Items (" + data.storedItems() + ")"),
                button -> sendAction(StationActionPayload.ACTION_COLLECT)
        ).dimensions(centerX - 125, topY + 118, 120, 20).build());

        addDrawableChild(ButtonWidget.builder(
                Text.literal("Close"),
                button -> this.close()
        ).dimensions(centerX + 5, topY + 118, 120, 20).build());
    }

    private void adjustDiamonds(int delta) {
        int maxAllowed = Math.max(1, Math.min(64, data.playerDiamonds() > 0 ? data.playerDiamonds() : 64));
        selectedDiamonds = Math.max(1, Math.min(maxAllowed, selectedDiamonds + delta));
        clearAndInit();
    }

    private void sendAction(int actionId) {
        ClientPlayNetworking.send(new StationActionPayload(
                data.pos(),
                actionId,
                selectedDiamonds,
                selectedTaskId
        ));
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        this.renderBackground(context, mouseX, mouseY, delta);
        super.render(context, mouseX, mouseY, delta);

        int centerX = this.width / 2;
        int topY = Math.max(24, this.height / 2 - 96);

        context.drawCenteredTextWithShadow(this.textRenderer, "Worker Station", centerX, topY, 0xFFFFFF);

        if (data.active()) {
            boolean paused = data.taskId() == 3; // WorkerTask.NONE
            String timeLeft = displayedRemainingSeconds < 0
                    ? "--:--"
                    : String.format("%02d:%02d", displayedRemainingSeconds / 60, displayedRemainingSeconds % 60);
            if (paused) {
                timeLeft += " (Paused)";
            }
            String status = "Status: Active (" + data.ownerName() + ") | Time Left: " + timeLeft;
            context.drawCenteredTextWithShadow(this.textRenderer, status, centerX, topY + 18, paused ? 0xFFFF55 : 0x55FF55);
        } else {
            String status = "Status: Idle | Your Diamonds: " + data.playerDiamonds();
            context.drawCenteredTextWithShadow(this.textRenderer, status, centerX, topY + 18, 0xFFFF55);
        }

        String rateInfo = "Rate: 1 Diamond = 1 Minute | Stored Items: " + data.storedItems();
        context.drawCenteredTextWithShadow(this.textRenderer, rateInfo, centerX, topY + 34, 0xCCCCCC);
        String hint = data.active()
                ? "Order your worker in chat, e.g. collect 20 oak wood"
                : "Hire here, then order in chat what to gather";
        context.drawCenteredTextWithShadow(this.textRenderer, hint, centerX, topY + 48, 0xAAAAAA);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
