package com.psihushka;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

public final class Phobia {
	/** Вызывается раз в секунду, пока фобия есть у игрока. level от 1 до 3 (стаки). */
	public interface Effect { void run(ServerPlayerEntity p, ServerWorld w, int level, int tick); }

	public final String id, name, desc;
	public final PRarity rarity;
	public final Effect effect;

	public Phobia(String id, String name, PRarity rarity, String desc, Effect effect) {
		this.id = id;
		this.name = name;
		this.rarity = rarity;
		this.desc = desc;
		this.effect = effect;
	}
}
