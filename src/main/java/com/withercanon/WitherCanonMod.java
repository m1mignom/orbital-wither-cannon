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
    private record TrackedSkull(WitherSkull skull, double vx, double vy, double vz) {}

    private static final List<TrackedSkull> TRACKED_SKULLS = new ArrayList<>();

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
            Iterator<TrackedSkull> it = TRACKED_SKULLS.iterator();
            while (it.hasNext()) {
                TrackedSkull ts = it.next();
                WitherSkull skull = ts.skull();
                if (!skull.isAlive() || skull.isRemoved()) {
                    it.remove();
                    continue;
                }
                skull.setDeltaMovement(ts.vx(), ts.vy(), ts.vz());
                skull.hurtMarked = true;
            }
        });
    }

    private static void giveOrbitalRod(ServerPlayer player, int power, boolean multiLayer) {
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        rod.set(DataComponents.MAX_DAMAGE, 64);
        rod.set(DataComponents.DAMAGE, 63);
        rod.set(DataComponents.CUSTOM_NAME, Component.literal("§fFishing Rod"));

        CompoundTag tag = new CompoundTag();
        tag.putInt("WitherCanonPower", power);
        tag.putBoolean("WitherCanonStack", multiLayer);
        rod.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        player.getInventory().add(rod);
    }

    private static void triggerStrike(ServerLevel level, double targetX, double groundY, double targetZ, int power, boolean multiLayer) {
        int layers = multiLayer ? 3 : 1;
        // Quadrat-Größe: Stufe 1 = 5x5 Quadrat (25 Skulls), steigt bis Level 50 auf 21x21 Quadrat
        int halfGrid = 2 + (power / 6);
        double spawnY = Math.min(level.getMaxY() - 25, groundY + 38.0);

        // TNT-Zündladung direkt über dem Quadrat-Paket
        PrimedTnt tnt = new PrimedTnt(level, targetX, spawnY + 3.0, targetZ, null);
        tnt.setFuse(0);
        level.addFreshEntity(tnt);

        // Startet als enges Quadrat (0.45 Blöcke Abstand) und fächert gleichmäßig zu einem großen Quadrat auf
        double startSpacing = 0.45;
        double spreadSpeed = 0.14 + (power * 0.012);

        for (int layer = 0; layer < layers; layer++) {
            double layerY = Math.min(level.getMaxY() - 5, spawnY + (layer * 3.5));

            for (int gx = -halfGrid; gx <= halfGrid; gx++) {
                for (int gz = -halfGrid; gz <= halfGrid; gz++) {
                    double sx = targetX + (gx * startSpacing);
                    double sz = targetZ + (gz * startSpacing);
                    double dist = Math.max(Math.abs(gx), Math.abs(gz));
                    // Mitte am tiefsten, äußerer Quadratrand leicht höher
                    double sy = layerY + (dist * 0.45);

                    double vx = gx * spreadSpeed;
                    double vz = gz * spreadSpeed;
                    double vy = -4.5;

                    WitherSkull skull = new WitherSkull(EntityType.WITHER_SKULL, level);
                    skull.setPos(sx, sy, sz);
                    skull.setXRot(90.0f);
                    skull.setYRot(0.0f);
                    skull.setDeltaMovement(vx, vy, vz);
                    skull.setDangerous(true);
                    level.addFreshEntity(skull);
                    TRACKED_SKULLS.add(new TrackedSkull(skull, vx, vy, vz));
                }
            }
        }
    }
}
