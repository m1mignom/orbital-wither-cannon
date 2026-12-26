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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.PrimedTnt;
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
    private static class PendingStrike {
        final ServerLevel level;
        final double targetX;
        final double targetZ;
        final double spawnY;
        final int power;
        final boolean multiLayer;
        final int clusterGrid;
        int remainingSkulls;
        int spawnedCount;

        PendingStrike(ServerLevel level, double targetX, double targetZ, double spawnY, int power, boolean multiLayer, int totalSkulls, int clusterGrid) {
            this.level = level;
            this.targetX = targetX;
            this.targetZ = targetZ;
            this.spawnY = spawnY;
            this.power = power;
            this.multiLayer = multiLayer;
            this.clusterGrid = clusterGrid;
            this.remainingSkulls = totalSkulls;
            this.spawnedCount = 0;
        }
    }

    private static final List<PendingStrike> PENDING_STRIKES = new ArrayList<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("withercannon")
                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .then(Commands.argument("staerke", IntegerArgumentType.integer(1, 50))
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
                                        boolean multiLayer = mode.equals("stab") || mode.equals("stack");
                                        giveOrbitalRod(player, power, multiLayer);
                                        return 1;
                                    })
                                    .then(Commands.argument("x", IntegerArgumentType.integer())
                                            .then(Commands.argument("z", IntegerArgumentType.integer())
                                                    .executes(ctx -> {
                                                        ServerLevel level = ctx.getSource().getLevel();
                                                        int power = IntegerArgumentType.getInteger(ctx, "staerke");
                                                        String mode = StringArgumentType.getString(ctx, "modus").toLowerCase(Locale.ROOT);
                                                        boolean multiLayer = mode.equals("stab") || mode.equals("stack");
                                                        int x = IntegerArgumentType.getInteger(ctx, "x");
                                                        int z = IntegerArgumentType.getInteger(ctx, "z");
                                                        double groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                                                        triggerStrike(level, x + 0.5, groundY, z + 0.5, power, multiLayer);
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
                boolean multiLayer = tag.getBooleanOr("WitherCanonStack", false);

                Vec3 eyePos = serverPlayer.getEyePosition(1.0f);
                Vec3 endPos = eyePos.add(serverPlayer.getLookAngle().scale(250.0));
                HitResult hit = serverLevel.clip(new ClipContext(
                        eyePos, endPos, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, serverPlayer
                ));
                Vec3 target = hit.getLocation();

                EquipmentSlot slot = hand == InteractionHand.MAIN_HAND
                        ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
                stack.hurtAndBreak(1, serverPlayer, slot);

                triggerStrike(serverLevel, target.x, target.y, target.z, power, multiLayer);
            }

            return InteractionResult.SUCCESS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Iterator<PendingStrike> it = PENDING_STRIKES.iterator();
            while (it.hasNext()) {
                PendingStrike ps = it.next();
                int batch = Math.min(140, ps.remainingSkulls);
                int layers = ps.multiLayer ? 3 : 1;
                int grid = ps.clusterGrid;
                int totalClusters = grid * grid;
                // 2.0 Blöcke Abstand zwischen den einzelnen Klumpen (wie im Video!)
                double clusterSpacing = 2.0;
                double microSpacing = 0.08;

                for (int i = 0; i < batch; i++) {
                    int idx = ps.spawnedCount++;
                    int clusterIdx = idx % totalClusters;
                    int inClusterIdx = idx / totalClusters;

                    int cx = (clusterIdx % grid) - (grid / 2);
                    int cz = (clusterIdx / grid) - (grid / 2);

                    int layer = inClusterIdx % layers;
                    int cell = inClusterIdx / layers;
                    int mx = (cell % 3) - 1;
                    int mz = ((cell / 3) % 3) - 1;

                    double sx = ps.targetX + (cx * clusterSpacing) + (mx * microSpacing);
                    double sz = ps.targetZ + (cz * clusterSpacing) + (mz * microSpacing);
                    double sy = Math.min(ps.level.getMaxY() - 5, ps.spawnY + (layer * 0.45));

                    WitherSkull skull = new WitherSkull(EntityType.WITHER_SKULL, ps.level);
                    skull.setPos(sx, sy, sz);
                    skull.setXRot(90.0f);
                    skull.setYRot(0.0f);
                    skull.setDeltaMovement(0.0, 0.0, 0.0);
                    skull.setDangerous(true);
                    ps.level.addFreshEntity(skull);
                }

                ps.remainingSkulls -= batch;

                if (ps.remainingSkulls <= 0) {
                    // Über jedem 2-Block-Cluster explodiert ein eigenes TNT und boostet es nach unten
                    double tntY = Math.min(ps.level.getMaxY() - 2, ps.spawnY + (layers * 0.45) + 0.8);
                    for (int cx = -(grid / 2); cx <= (grid / 2); cx++) {
                        for (int cz = -(grid / 2); cz <= (grid / 2); cz++) {
                            double tx = ps.targetX + (cx * clusterSpacing);
                            double tz = ps.targetZ + (cz * clusterSpacing);
                            PrimedTnt tnt = new PrimedTnt(ps.level, tx, tntY, tz, null);
                            tnt.setFuse(2);
                            tnt.setDeltaMovement(0.0, 0.0, 0.0);
                            ps.level.addFreshEntity(tnt);
                        }
                    }
                    it.remove();
                }
            }
        });
    }

    private static void giveOrbitalRod(ServerPlayer player, int power, boolean multiLayer) {
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        rod.set(DataComponents.MAX_DAMAGE, 64);
        rod.set(DataComponents.DAMAGE, 63);
        String modeName = multiLayer ? "stab" : "normal";
        rod.set(DataComponents.CUSTOM_NAME, Component.literal("Fishing Rod " + power + " " + modeName));

        CompoundTag tag = new CompoundTag();
        tag.putInt("WitherCanonPower", power);
        tag.putBoolean("WitherCanonStack", multiLayer);
        rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        player.getInventory().add(rod);
    }

    private static void triggerStrike(ServerLevel level, double targetX, double groundY, double targetZ, int power, boolean multiLayer) {
        int shift = Math.min(power - 1, 6);
        int baseCount = 16 << shift;
        int totalSkulls = Math.min(480, multiLayer ? baseCount * 2 : baseCount);

        // Teilt größere Stufen in 2-Block-Cluster auf (1x1 -> 3x3 -> 5x5 Cluster)
        int clusterGrid = power <= 2 ? 1 : (power <= 8 ? 3 : 5);

        double spawnY = Math.min(level.getMaxY() - 10, groundY + 100.0);
        PENDING_STRIKES.add(new PendingStrike(level, targetX, targetZ, spawnY, power, multiLayer, totalSkulls, clusterGrid));
    }
}
