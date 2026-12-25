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
        final int totalRings;
        int currentRing;
        int tickCounter;

        OrbitalStrikeTask(ServerLevel level, double targetX, double targetZ, double groundY, int power, boolean stackMode) {
            this.level = level;
            this.targetX = targetX;
            this.targetZ = targetZ;
            this.groundY = groundY;
            this.power = power;
            this.stackMode = stackMode;
            this.totalRings = 2 + power;
            this.currentRing = 0;
            this.tickCounter = 0;
        }
    }

    private static final List<OrbitalStrikeTask> ACTIVE_STRIKES = new ArrayList<>();
    private static final List<WitherSkull> GUIDED_SKULLS = new ArrayList<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("withercanon")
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
                if (task.tickCounter++ % 2 == 0) {
                    spawnRingWave(task);
                    task.currentRing++;
                    if (task.currentRing >= task.totalRings) {
                        it.remove();
                    }
                }
            }

            Iterator<WitherSkull> skullIt = GUIDED_SKULLS.iterator();
            while (skullIt.hasNext()) {
                WitherSkull skull = skullIt.next();
                if (!skull.isAlive() || skull.isRemoved()) {
                    skullIt.remove();
                    continue;
                }
                skull.setDeltaMovement(0.0, -3.8, 0.0);
                skull.hurtMarked = true;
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
        level.playSound(null, x, groundY + 15.0, z, SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 4.0f, 0.7f);
        ACTIVE_STRIKES.add(new OrbitalStrikeTask(level, x, z, groundY, power, stackMode));
    }

    private static void spawnRingWave(OrbitalStrikeTask task) {
        ServerLevel level = task.level;
        double ringBaseY = Math.min(level.getMaxY() - 10, task.groundY + 14.0 + (task.currentRing * 2.5));
        int layers = task.stackMode ? 4 : 1;

        for (int layer = 0; layer < layers; layer++) {
            double spawnY = Math.min(level.getMaxY() - 5, ringBaseY + (layer * 3.5));

            if (task.currentRing == 0) {
                spawnSingleSkull(level, task.targetX, spawnY, task.targetZ);
                continue;
            }

            double ringRadius = task.currentRing * 2.0;
            int skullsInRing = Math.max(6, (int) Math.round((2.0 * Math.PI * ringRadius) / 1.9));

            for (int i = 0; i < skullsInRing; i++) {
                double angle = (2.0 * Math.PI * i) / skullsInRing;
                double sx = task.targetX + Math.cos(angle) * ringRadius;
                double sz = task.targetZ + Math.sin(angle) * ringRadius;
                spawnSingleSkull(level, sx, spawnY, sz);
            }
        }
    }

    private static void spawnSingleSkull(ServerLevel level, double x, double y, double z) {
        WitherSkull skull = new WitherSkull(EntityType.WITHER_SKULL, level);
        skull.setPos(x, y, z);
        skull.setXRot(90.0f);
        skull.setYRot(0.0f);
        skull.setDeltaMovement(0.0, -3.8, 0.0);
        skull.setDangerous(true);
        level.addFreshEntity(skull);
        GUIDED_SKULLS.add(skull);
    }
}
