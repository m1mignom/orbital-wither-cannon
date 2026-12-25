package com.withercanon;

import com.mojang.brigadier.arguments.IntegerArgumentType;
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
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class WitherCanonMod implements ModInitializer {
    private static class OrbitalStrikeTask {
        final ServerLevel level;
        final double targetX;
        final double targetZ;
        final int power;
        int remainingWaves;
        int tickCounter;

        OrbitalStrikeTask(ServerLevel level, double targetX, double targetZ, int power) {
            this.level = level;
            this.targetX = targetX;
            this.targetZ = targetZ;
            this.power = power;
            this.remainingWaves = switch (power) {
                case 1 -> 3;
                case 2 -> 4;
                case 3 -> 6;
                case 4 -> 8;
                case 5 -> 11;
                default -> 15; // Stärke 6
            };
            this.tickCounter = 0;
        }
    }

    private static final List<OrbitalStrikeTask> ACTIVE_STRIKES = new ArrayList<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("withercanon")
                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .then(Commands.argument("staerke", IntegerArgumentType.integer(1, 6))
                            .executes(ctx -> {
                                ServerPlayer player = ctx.getSource().getPlayerOrException();
                                int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                giveOrbitalRod(player, power);
                                return 1;
                            })
                            .then(Commands.argument("x", IntegerArgumentType.integer())
                                    .then(Commands.argument("z", IntegerArgumentType.integer())
                                            .executes(ctx -> {
                                                ServerLevel level = ctx.getSource().getLevel();
                                                int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                                int x = IntegerArgumentType.getInteger(ctx, "x");
                                                int z = IntegerArgumentType.getInteger(ctx, "z");
                                                triggerStrike(level, x + 0.5, z + 0.5, power);
                                                ctx.getSource().sendSuccess(() -> Component.literal(
                                                        "§4[Orbital Wither Cannon] §cStärke " + power + " auf X=" + x + ", Z=" + z + " abgefeuert!"
                                                ), true);
                                                return 1;
                                            })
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
                int power = customData.copyTag().getIntOr("WitherCanonPower", 1);

                Vec3 eyePos = serverPlayer.getEyePosition(1.0f);
                Vec3 endPos = eyePos.add(serverPlayer.getLookAngle().scale(250.0));
                HitResult hit = serverLevel.clip(new ClipContext(
                        eyePos, endPos, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, serverPlayer
                ));
                Vec3 target = hit.getLocation();

                // Zerbricht die 1-HP-Angel sofort beim Auslösen
                EquipmentSlot slot = hand == InteractionHand.MAIN_HAND
                        ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
                stack.hurtAndBreak(1, serverPlayer, slot);

                triggerStrike(serverLevel, target.x, target.z, power);
                serverPlayer.sendSystemMessage(Component.literal(
                        "§4[Orbital Wither Cannon] §cStärke " + power + " ausgelöst bei X=" + (int) target.x + ", Z=" + (int) target.z + "!"
                ));
            }

            return InteractionResult.SUCCESS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Iterator<OrbitalStrikeTask> it = ACTIVE_STRIKES.iterator();
            while (it.hasNext()) {
                OrbitalStrikeTask task = it.next();
                if (task.tickCounter++ % 3 == 0) {
                    spawnSkullWave(task);
                    task.remainingWaves--;
                    if (task.remainingWaves <= 0) {
                        it.remove();
                    }
                }
            }
        });
    }

    private static void giveOrbitalRod(ServerPlayer player, int power) {
        // Normale Angel ohne Verzauberungs-Glanz, mit sichtbaren 1 HP Haltbarkeit (63/64 Schaden)
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        rod.set(DataComponents.MAX_DAMAGE, 64);
        rod.set(DataComponents.DAMAGE, 63);
        rod.set(DataComponents.CUSTOM_NAME, Component.literal("§fAngel §7[Stärke " + power + "]"));

        CompoundTag tag = new CompoundTag();
        tag.putInt("WitherCanonPower", power);
        rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        player.getInventory().add(rod);
        player.sendSystemMessage(Component.literal(
                "§aOrbital-Angel (Stärke " + power + ", 1 HP) erhalten!"
        ));
    }

    private static void triggerStrike(ServerLevel level, double x, double z, int power) {
        level.playSound(null, x, level.getMaxY() - 10, z, SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 4.0f, 0.7f);
        ACTIVE_STRIKES.add(new OrbitalStrikeTask(level, x, z, power));
    }

    private static void spawnSkullWave(OrbitalStrikeTask task) {
        ServerLevel level = task.level;
        RandomSource random = level.getRandom();
        int power = task.power;

        int skullsPerWave = switch (power) {
            case 1 -> 9;
            case 2 -> 14;
            case 3 -> 16;
            case 4 -> 19;
            case 5 -> 21;
            default -> 23; // Stärke 6
        };

        double spreadRadius = switch (power) {
            case 1 -> 3.0;
            case 2 -> 5.0;
            case 3 -> 7.5;
            case 4 -> 10.5;
            case 5 -> 14.5;
            default -> 19.5; // Stärke 6
        };

        // Spawnt über dem Ziel, damit sie schnell und ohne Despawn nach unten einschlagen
        double spawnY = Math.min(level.getMaxY() - 10, 210);
        Vec3 straightDown = new Vec3(0.0, -3.2 - (power * 0.2), 0.0);

        for (int i = 0; i < skullsPerWave; i++) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double dist = Math.sqrt(random.nextDouble()) * spreadRadius;
            double sx = task.targetX + Math.cos(angle) * dist;
            double sz = task.targetZ + Math.sin(angle) * dist;

            WitherSkull skull = new WitherSkull(EntityType.WITHER_SKULL, level);
            skull.setPos(sx, spawnY + random.nextDouble() * 8.0, sz);
            skull.setXRot(90.0f);
            skull.setYRot(0.0f);
            // Exakt 0 auf X und Z verhindert jedes Seitwärts-Abdriften oder Wegfliegen in den Himmel
            skull.setDeltaMovement(straightDown);
            skull.setDangerous(true);
            level.addFreshEntity(skull);
        }
    }
}
