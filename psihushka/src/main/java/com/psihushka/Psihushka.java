package com.psihushka;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.network.ServerPlayerEntity;

public class Psihushka implements ModInitializer {
	public static final String MODID = "psihushka";

	@Override
	public void onInitialize() {
		ServerLifecycleEvents.SERVER_STARTING.register(server -> {
			Phobias.reset();
			Korolevstvo.reset();
		});

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) -> {
			Phobias.registerCommands(dispatcher);
			Korolevstvo.registerCommands(dispatcher);
		});

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			Phobias.tick(server);
			Korolevstvo.tick(server);
		});

		ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
			Phobias.onChat(sender);
			Korolevstvo.onChat(sender, message.getSignedContent());
		});

		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
			if (entity instanceof ServerPlayerEntity p) Phobias.onDamage(p, source);
			return true;
		});

		PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, be) -> {
			if (player instanceof ServerPlayerEntity sp) Korolevstvo.onBreak(sp);
		});

		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> Korolevstvo.onJoin(handler.player));
	}
}
