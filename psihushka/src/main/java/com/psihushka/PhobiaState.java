package com.psihushka;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.PersistentState;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Фобии игроков, сохраняются вместе с миром. */
public class PhobiaState extends PersistentState {
	public final Map<UUID, Map<String, Integer>> data = new HashMap<>();

	public static PhobiaState get(MinecraftServer s) {
		return s.getOverworld().getPersistentStateManager()
				.getOrCreate(PhobiaState::fromNbt, PhobiaState::new, "psihushka_phobias");
	}

	public static PhobiaState fromNbt(NbtCompound nbt) {
		PhobiaState st = new PhobiaState();
		NbtCompound players = nbt.getCompound("players");
		for (String key : players.getKeys()) {
			NbtCompound pc = players.getCompound(key);
			Map<String, Integer> m = new LinkedHashMap<>();
			for (String id : pc.getKeys()) m.put(id, pc.getInt(id));
			st.data.put(UUID.fromString(key), m);
		}
		return st;
	}

	@Override
	public NbtCompound writeNbt(NbtCompound nbt) {
		NbtCompound players = new NbtCompound();
		for (Map.Entry<UUID, Map<String, Integer>> e : data.entrySet()) {
			NbtCompound pc = new NbtCompound();
			for (Map.Entry<String, Integer> f : e.getValue().entrySet()) pc.putInt(f.getKey(), f.getValue());
			players.put(e.getKey().toString(), pc);
		}
		nbt.put("players", players);
		return nbt;
	}

	public Map<String, Integer> of(UUID u) {
		return data.computeIfAbsent(u, k -> new LinkedHashMap<>());
	}
}
