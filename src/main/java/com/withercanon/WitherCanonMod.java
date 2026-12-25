package com.withercanon;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public class WitherCanonMod implements ModInitializer {
    private static class OrbitalStrikeTask {
        final ServerLevel level;
        final double targetX;
        final double targetZ;
        final double groundY;
        final int power;
        final boolean stackMode;
        final int totalWaves;
        int currentWave;
        int tickCounter;

        OrbitalStrikeTask(ServerLevel level, double targetX, double targetZ, double groundY, int power, boolean stackMode) {
            this.level = level;
            this.targetX = targetX;
            this.targetZ = targetZ;
            this.groundY = groundY;
            this.power = power;
            this.stackMode = stackMode;
            this.totalWaves = stackMode ? (3 + power / 2) : Math.max(1, (power + 3) / 4);
            this.currentWave = 0;
            this.tickCounter = 0;
        }
    }

    private static final List<OrbitalStrikeTask> ACTIVE_STRIKES = new ArrayList<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("withercannon")
                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .then(Commands.argument("staerke", IntegerArgumentType.integer(1, 20))
                            .executes(ctx -> {
                                ServerPlayer player = ctx.getSource().getPlayerOrException();
                                int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                giveOrbitalRod(player, power, false);
                                return 1;
                            })
                            .then(Commands.argument("x", IntegerArgumentType.integer())
                                    .then(Commands.argument("z", IntegerArgumentType.integer())
                                            .executes(ctx -> {
                                                ServerLevel level = ctx.getSource().getLevel();
                                                int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                                int x = IntegerArgumentType.getInteger(ctx, "x");
                                                int z = IntegerArgumentType.getInteger(ctx, "z");
                                                double groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                                                triggerStrike(level, x + 0.5, groundY, z + 0.5, power, false);
                                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                        "§4[Orbital Wither Cannon] §cStärke " + power + " (Normal) auf X=" + x + ", Z=" + z + "!"
                                                ), true);
                                                return 1;
                                            })
                                    )
                            )
                            .then(Commands.argument("modus", StringArgumentType.word())
                                    .suggests((ctx, builder) -> {
                                        builder.suggest("normal");
                                        builder.suggest("stab");
                                        return builder.buildFuture();
                                    })
                                    .executes(ctx -> {
                                        ServerPlayer player = ctx.getSource().getPlayerOrException();
                                        int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                        String mode = StringArgumentType.getString(ctx, "modus").toLowerCase(Locale.ROOT);
                                        boolean stackMode = mode.equals("stab") || mode.equals("stack");
                                        giveOrbitalRod(player, power, stackMode);
                                        return 1;
                                    })
                                    .then(Commands.argument("x", IntegerArgumentType.integer())
                                            .then(Commands.argument("z", IntegerArgumentType.integer())
                                                    .executes(ctx -> {
                                                        ServerLevel level = ctx.getSource().getLevel();
                                                        int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                                        String mode = StringArgumentType.getString(ctx, "modus").toLowerCase(Locale.ROOT);
                                                        boolean stackMode = mode.equals("stab") || mode.equals("stack");
                                                        int x = IntegerArgumentType.getInteger(ctx, "x");
                                                        int z = IntegerArgumentType.getInteger(ctx, "z");
                                                        double groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                                                        triggerStrike(level, x + 0.5, groundY, z + 0.5, power, stackMode);
                                                        ctx.getSource().sendSuccess(() -> Component.literal(
                                                                "§4[Orbital Wither Cannon] §cStärke " + power + " (" + (stackMode ? "Stab" : "Normal") + ") auf X=" + x + ", Z=" + z + "!"
                                                        ), true);
                                                        return 1;
                                                    })
                                            )
                                    )
                            )
                    )
            );
        });
        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack stack = player.getItemInHand(hand);
            if (!stack.is(Items.FISHING_ROD)) {
                return InteractionResult.PASS;
            }

            CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
            if (customData == null || !customData.copyTag().contains("WitherCanonPower")) {
                return InteractionResult.PASS;
            }

            if (!world.isClientSide() && player instanceof ServerPlayer serverPlayer && world instanceof ServerLevel serverLevel) {
                CompoundTag tag = customData.copyTag();
                int power = tag.getIntOr("WitherCanonPower", 1);
                boolean stackMode = tag.getBooleanOr("WitherCanonStack", false);

                Vec3 eyePos = serverPlayer.getEyePosition(1.0f);
                Vec3 endPos = eyePos.add(serverPlayer.getLookAngle().scale(250.0));
                HitResult hit = serverLevel.clip(new ClipContext(
                        eyePos, endPos, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, serverPlayer
                ));
                Vec3 target = hit.getLocation();

                EquipmentSlot slot = hand == InteractionHand.MAIN_HAND
                        ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
                stack.hurtAndBreak(1, serverPlayer, slot);

                triggerStrike(serverLevel, target.x, target.y, target.z, power, stackMode);
                serverPlayer.sendSystemMessage(Component.literal(
                        "§4[Orbital Wither Cannon] §cStärke " + power + " (" + (stackMode ? "Stab" : "Normal") + ") bei X=" + (int) target.x + ", Z=" + (int) target.z + "!"
                ));
            }

            return InteractionResult.SUCCESS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Iterator<OrbitalStrikeTask> it = ACTIVE_STRIKES.iterator();
            while (it.hasNext()) {
                OrbitalStrikeTask task = it.next();
                if (task.tickCounter++ % 3 == 0) {
                    spawnNukeGridWave(task);
                    task.currentWave++;
                    if (task.currentWave >= task.totalWaves) {
                        it.remove();
                    }
                }
            }
        });
    }

    private static void giveOrbitalRod(ServerPlayer player, int power, boolean stackMode) {
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        rod.set(DataComponents.MAX_DAMAGE, 64);
        rod.set(DataComponents.DAMAGE, 63);
        String modeLabel = stackMode ? "Stab" : "Normal";
        rod.set(DataComponents.CUSTOM_NAME, Component.literal("§fAngel §7[Stärke " + power + " | " + modeLabel + "]"));

        CompoundTag tag = new CompoundTag();
        tag.putInt("WitherCanonPower", power);
        tag.putBoolean("WitherCanonStack", stackMode);
        rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        player.getInventory().add(rod);
        player.sendSystemMessage(Component.literal(
                "§aOrbital-Angel (Stärke " + power + ", " + modeLabel + ", 1 HP) erhalten!"
        ));
    }

    private static void triggerStrike(ServerLevel level, double x, double groundY, double z, int power, boolean stackMode) {
        level.playSound(null, x, groundY + 35.0, z, SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 4.0f, 0.7f);
        ACTIVE_STRIKES.add(new OrbitalStrikeTask(level, x, z, groundY, power, stackMode));
    }

    private static void spawnNukeGridWave(OrbitalStrikeTask task) {
        ServerLevel level = task.level;
        // 32 bis 50 Blöcke über dem Boden (wie im WMC-Video bei 4:17)
        double baseSpawnY = Math.min(level.getMaxY() - 25, task.groundY + 32.0 + (task.currentWave * 3.5));

        if (task.stackMode) {
            // Stab-Modus: Kompaktes 3x3 Raster in mehreren Lagen übereinander
            int layers = 3;
            double spacing = 2.2;
            for (int layer = 0; layer < layers; layer++) {
                double y = Math.min(level.getMaxY() - 5, baseSpawnY + layer * 4.0);
                for (int gx = -1; gx <= 1; gx++) {
                    for (int gz = -1; gz <= 1; gz++) {
                        double dist = Math.hypot(gx, gz);
                        spawnNormalSkull(level, task.targetX + gx * spacing, y + dist * 2.0, task.targetZ + gz * spacing);
                    }
                }
            }
            return;
        }

        // Normal-Modus: Symmetrisches Nuke-Raster (Stufe 1 = 5x5 = 25 Skulls, bis Stufe 20 = 15x15)
        int halfGrid = 2 + (task.power / 3);
        double spacing = 2.4;

        for (int gx = -halfGrid; gx <= halfGrid; gx++) {
            for (int gz = -halfGrid; gz <= halfGrid; gz++) {
                double dist = Math.hypot(gx, gz);
                // Mitte liegt am tiefsten (~32 Blöcke über dem Boden), äußere Punkte bis ~50 Blöcke hoch
                double y = Math.min(level.getMaxY() - 5, baseSpawnY + (dist * 2.2));
                spawnNormalSkull(level, task.targetX + gx * spacing, y, task.targetZ + gz * spacing);
            }
        }
    }

    private static void spawnNormalSkull(ServerLevel level, double x, double y, double z) {
        WitherSkull skull = new WitherSkull(EntityType.WITHER_SKULL, level);
        skull.setPos(x, y, z);
        skull.setXRot(90.0f);
        skull.setYRot(0.0f);
        // Natürliche Flugbahn ohne Tick-Sperre, mit sauberem Start-Impuls senkrecht nach unten
        skull.setDeltaMovement(0.0, -2.6, 0.0);
        skull.setDangerous(true);
        level.addFreshEntity(skull);
    }
}
