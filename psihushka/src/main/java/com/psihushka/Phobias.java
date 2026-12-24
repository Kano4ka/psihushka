package com.psihushka;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.command.CommandSource;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.AbstractSkeletonEntity;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.mob.EndermiteEntity;
import net.minecraft.entity.mob.SilverfishEntity;
import net.minecraft.entity.mob.SpiderEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.passive.BeeEntity;
import net.minecraft.entity.passive.MooshroomEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.passive.WolfEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Фобии. Каждые 6 / 10 / 12 минут каждый игрок получает свою случайную фобию
 * обычной / эпичной / мифичной редкости. Фобии СТАКАЮТСЯ: новые добавляются поверх старых,
 * а повторная фобия повышает уровень (до 3). Раз в 15 минут одна фобия переходит
 * от одного игрока к другому (у получателя она стакается).
 */
public final class Phobias {
	public static final int MAX_LEVEL = 3;
	public static boolean enabled = true;

	public static final List<Phobia> ALL = new ArrayList<>();
	public static final Map<String, Phobia> BY_ID = new LinkedHashMap<>();

	private static final Random RND = new Random();
	private static final PRarity[] RARITIES = PRarity.values();
	private static final int[] nextAt = new int[3];
	private static int nextSwap = 0;
	private static final Map<String, Integer> COOLDOWN = new HashMap<>();
	private static final Map<UUID, Set<Long>> VISITED = new HashMap<>();

	private static final Set<Item> SMELLY = Set.of(Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.FERMENTED_SPIDER_EYE,
			Items.COD, Items.SALMON, Items.TROPICAL_FISH, Items.PUFFERFISH, Items.POISONOUS_POTATO);
	private static final Set<Item> SHROOMS = Set.of(Items.RED_MUSHROOM, Items.BROWN_MUSHROOM, Items.MUSHROOM_STEW,
			Items.RED_MUSHROOM_BLOCK, Items.BROWN_MUSHROOM_BLOCK, Items.MUSHROOM_STEM);

	private static final Phobia.Effect NOOP = (p, w, l, t) -> { };

	static {
		// ===================== ОБЫЧНЫЕ (каждые 6 минут) =====================
		add("acro", "Акрофобия", PRarity.COMMON, "боязнь высоты", (p, w, l, t) -> {
			BlockPos b = p.getBlockPos();
			int d = p.isOnGround()
					? Math.max(Math.max(depth(w, b.add(2, 0, 0)), depth(w, b.add(-2, 0, 0))),
							Math.max(depth(w, b.add(0, 0, 2)), depth(w, b.add(0, 0, -2))))
					: depth(w, b);
			if (d >= 8) {
				fx(p, StatusEffects.NAUSEA, 3 + l * 2, 0);
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fear(p, "acro", "Слишком высоко! Ноги ватные...");
			}
		});

		add("agora", "Агорафобия", PRarity.COMMON, "боязнь толпы (игроки и жители рядом)", (p, w, l, t) -> {
			int n = w.getEntitiesByClass(LivingEntity.class, p.getBoundingBox().expand(8),
					e -> e != p && (e instanceof PlayerEntity || e instanceof VillagerEntity)).size();
			if (n >= 4 - l) {
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fx(p, StatusEffects.NAUSEA, 3 + l, 0);
				fear(p, "agora", "Слишком много народу! Хочу домой.");
			}
		});

		add("arachno", "Арахнофобия", PRarity.COMMON, "боязнь пауков", (p, w, l, t) -> {
			if (near(w, p, SpiderEntity.class, 10)) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.MINING_FATIGUE, 3, l - 1);
				fear(p, "arachno", "ПАУК!!!");
			}
		});

		add("avio", "Авиафобия", PRarity.COMMON, "боязнь полётов (элитры, креатив-полёт)", (p, w, l, t) -> {
			if (p.isFallFlying() || (p.getAbilities().flying && !p.isSpectator())) {
				fx(p, StatusEffects.NAUSEA, 5, 0);
				if (l >= 2) fx(p, StatusEffects.BLINDNESS, 2, 0);
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fear(p, "avio", "Я не создан для полётов!");
			}
		});

		add("claustro", "Клаустрофобия", PRarity.COMMON, "боязнь тесных мест", (p, w, l, t) -> {
			BlockPos b = p.getBlockPos();
			int solid = 0;
			for (int y = 0; y <= 1; y++) {
				for (Direction d : Direction.Type.HORIZONTAL) {
					BlockPos q = b.up(y).offset(d);
					if (w.getBlockState(q).isSolidBlock(w, q)) solid++;
				}
			}
			BlockPos top = b.up(2);
			if (w.getBlockState(top).isSolidBlock(w, top) && solid >= 7 - l) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.WEAKNESS, 3, 0);
				fear(p, "claustro", "Стены давят! Мне нечем дышать!");
			}
		});

		add("algo", "Алгофобия", PRarity.COMMON, "боязнь боли (эффекты при получении урона)", NOOP);

		add("glosso", "Глоссофобия", PRarity.COMMON, "боязнь публичных выступлений (эффекты, когда пишешь в чат)", NOOP);

		add("ophidio", "Офидиофобия", PRarity.COMMON, "боязнь змей (чешуйницы и эндермиты считаются)", (p, w, l, t) -> {
			if (near(w, p, SilverfishEntity.class, 8) || near(w, p, EndermiteEntity.class, 8)) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				if (l >= 2) fx(p, StatusEffects.NAUSEA, 3, 0);
				fear(p, "ophidio", "ЗМЕЯ?! Ой... Это просто червяк. Но всё равно страшно.");
			}
		});

		add("hemato", "Гематофобия", PRarity.COMMON, "боязнь крови (мало здоровья)", (p, w, l, t) -> {
			if (p.getHealth() <= 4 + l * 2) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				if (l >= 2) fx(p, StatusEffects.BLINDNESS, 2, 0);
				fear(p, "hemato", "КРОВЬ! Мне плохо...");
			}
		});

		add("cyno", "Канинофобия", PRarity.COMMON, "боязнь собак (даже твоих)", (p, w, l, t) -> {
			if (near(w, p, WolfEntity.class, 10)) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fear(p, "cyno", "СОБАКА! Не подходи!");
			}
		});

		add("pyro", "Пирофобия", PRarity.COMMON, "боязнь огня и лавы", (p, w, l, t) -> {
			boolean fire = p.isOnFire() || count(w, p.getBlockPos(), 3, 2, 3,
					s -> s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE) || s.isOf(Blocks.LAVA)
							|| s.isOf(Blocks.CAMPFIRE) || s.isOf(Blocks.SOUL_CAMPFIRE) || s.isOf(Blocks.MAGMA_BLOCK), 1) > 0;
			if (fire) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fear(p, "pyro", "ОГОНЬ! Тушите!");
			}
		});

		add("necro", "Некрофобия", PRarity.COMMON, "боязнь мертвецов (зомби и скелеты)", (p, w, l, t) -> {
			if (near(w, p, ZombieEntity.class, 8) || near(w, p, AbstractSkeletonEntity.class, 8)) {
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "necro", "Мертвецы! Они идут за мной!");
			}
		});

		// ===================== ЭПИЧНЫЕ (каждые 10 минут) =====================
		add("ablu", "Аблутофобия", PRarity.EPIC, "боязнь воды и купания (вода и дождь)", (p, w, l, t) -> {
			if (p.isTouchingWater() || (w.isRaining() && w.isSkyVisible(p.getBlockPos()))) {
				fx(p, StatusEffects.SLOWNESS, 4, l - 1);
				fx(p, StatusEffects.NAUSEA, 3, 0);
				fear(p, "ablu", "Вода! Я не буду мыться!");
			}
		});

		add("aurora", "Аврорафобия", PRarity.EPIC, "боязнь вспышек в небе (гроза)", (p, w, l, t) -> {
			if (w.isThundering() && w.isSkyVisible(p.getBlockPos())) {
				fx(p, StatusEffects.BLINDNESS, 2, 0);
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fear(p, "aurora", "Что за вспышки в небе?!");
			}
		});

		add("allium", "Аллиумфобия", PRarity.EPIC, "боязнь чеснока (цветок аллиум рядом или в инвентаре)", (p, w, l, t) -> {
			boolean bad = hasItem(p, s -> s.isOf(Items.ALLIUM))
					|| count(w, p.getBlockPos(), 3, 2, 3, s -> s.isOf(Blocks.ALLIUM) || s.isOf(Blocks.POTTED_ALLIUM), 1) > 0;
			if (bad) {
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fx(p, StatusEffects.NAUSEA, 4, 0);
				fear(p, "allium", "Фу, чесночный запах!");
			}
		});

		add("amito", "Амитофобия", PRarity.EPIC, "боязнь пыли (песок и гравий под ногами)", (p, w, l, t) -> {
			BlockState u = w.getBlockState(p.getBlockPos().down());
			if (u.isIn(BlockTags.SAND) || u.isOf(Blocks.GRAVEL) || u.isOf(Blocks.COARSE_DIRT) || u.isOf(Blocks.DIRT_PATH)) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				if (l >= 2) fx(p, StatusEffects.BLINDNESS, 1, 0);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "amito", "Пыль! Апчхи!");
			}
		});

		add("antlo", "Антлофобия", PRarity.EPIC, "боязнь наводнений (под водой воздух кончается быстрее)", (p, w, l, t) -> {
			if (p.isSubmergedInWater()) {
				p.setAir(p.getAir() - 12 * l);
				fx(p, StatusEffects.SLOWNESS, 2, 0);
				fear(p, "antlo", "Тону!!! Вытащите меня!");
			}
		});

		add("apoplexi", "Апоплексифобия", PRarity.EPIC, "боязнь инсульта (случайные приступы)", (p, w, l, t) -> {
			if (RND.nextInt(200) < l * 2) {
				fx(p, StatusEffects.SLOWNESS, 4, 2);
				fx(p, StatusEffects.BLINDNESS, 3, 0);
				fx(p, StatusEffects.NAUSEA, 6, 0);
				fear(p, "apoplexi", "ПРИСТУП! Голова кружится...");
			}
		});

		add("automyso", "Аутомизофобия", PRarity.EPIC, "боязнь испачкаться (грязь, глина, слизь, паутина)", (p, w, l, t) -> {
			BlockPos b = p.getBlockPos();
			if (dirty(w.getBlockState(b)) || dirty(w.getBlockState(b.down()))) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				fx(p, StatusEffects.HUNGER, 5, l - 1);
				fear(p, "automyso", "Фу, я испачкался!");
			}
		});

		add("api", "Апифобия", PRarity.EPIC, "боязнь пчёл и ос", (p, w, l, t) -> {
			if (near(w, p, BeeEntity.class, 10)) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				if (l >= 2) fx(p, StatusEffects.NAUSEA, 3, 0);
				fear(p, "api", "ПЧЁЛЫ!!!");
			}
		});

		add("arithmo", "Аритмофобия", PRarity.EPIC, "боязнь числа 13 (высота, уровень, здоровье, стак)", (p, w, l, t) -> {
			boolean bad = p.getBlockY() == 13 || p.experienceLevel == 13 || (int) p.getHealth() == 13;
			for (int i = 0; i < 9; i++) {
				if (p.getInventory().getStack(i).getCount() == 13) bad = true;
			}
			if (bad) {
				fx(p, StatusEffects.WEAKNESS, 5, l - 1);
				fx(p, StatusEffects.NAUSEA, 5, 0);
				fear(p, "arithmo", "ТРИНАДЦАТЬ! Несчастливое число!");
			}
		});

		add("atychi", "Атихифобия", PRarity.EPIC, "боязнь неудачи (эффекты при падении)", NOOP);

		add("endero", "Эндерофобия", PRarity.EPIC, "боязнь эндерменов", (p, w, l, t) -> {
			if (near(w, p, EndermanEntity.class, 12)) {
				fx(p, StatusEffects.NAUSEA, 4, 0);
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "endero", "Эндермен! Только не смотри на него!");
			}
		});

		add("dendro", "Дендрофобия", PRarity.EPIC, "боязнь густого леса", (p, w, l, t) -> {
			int n = count(w, p.getBlockPos(), 3, 2, 3, s -> s.isIn(BlockTags.LEAVES) || s.isIn(BlockTags.LOGS), 25);
			if (n >= 25) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.NAUSEA, 3, 0);
				fear(p, "dendro", "Слишком много деревьев. Они смотрят.");
			}
		});

		// ===================== МИФИЧЕСКИЕ (каждые 12 минут) =====================
		add("pana", "Панафобия", PRarity.MYTHIC, "боязнь всего (случайные негативные эффекты)", (p, w, l, t) -> {
			if (RND.nextInt(100) < 20 + l * 15) {
				StatusEffect[] bad = {StatusEffects.NAUSEA, StatusEffects.SLOWNESS, StatusEffects.WEAKNESS,
						StatusEffects.HUNGER, StatusEffects.BLINDNESS, StatusEffects.MINING_FATIGUE};
				fx(p, bad[RND.nextInt(bad.length)], 3 + l, l - 1);
				fear(p, "pana", "Я боюсь ВСЕГО!");
			}
		});

		add("neo", "Неофобия", PRarity.MYTHIC, "боязнь нового (каждый новый чанк пугает)", (p, w, l, t) -> {
			Set<Long> seen = VISITED.computeIfAbsent(p.getUuid(), k -> new HashSet<>());
			if (seen.size() > 4000) seen.clear();
			boolean first = seen.isEmpty();
			boolean isNew = seen.add(p.getChunkPos().toLong());
			if (isNew && !first) {
				fx(p, StatusEffects.SLOWNESS, 4, l - 1);
				fx(p, StatusEffects.NAUSEA, 3, 0);
				fear(p, "neo", "Новое место! Страшно! Хочу назад!");
			}
		});

		add("cryo", "Криофобия", PRarity.MYTHIC, "боязнь холода и льда", (p, w, l, t) -> {
			BlockPos b = p.getBlockPos();
			if (icy(w.getBlockState(b)) || icy(w.getBlockState(b.down()))) {
				p.setFrozenTicks(Math.min(160, p.getFrozenTicks() + 30 * l));
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fear(p, "cryo", "Холодно! Лёд! Я замерзаю!");
			}
		});

		add("seleno", "Селенофобия", PRarity.MYTHIC, "боязнь Луны (ночью под открытым небом)", (p, w, l, t) -> {
			if (w.getRegistryKey() != World.OVERWORLD) return;
			long tod = w.getTimeOfDay() % 24000L;
			if (tod >= 13000 && tod < 23000 && w.isSkyVisible(p.getBlockPos())) {
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fx(p, StatusEffects.DARKNESS, 3, 0);
				if (w.getMoonPhase() == 0) fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "seleno", "Луна смотрит на меня...");
			}
		});

		add("helio", "Гелиофобия", PRarity.MYTHIC, "боязнь Солнца (без шлема на уровне 2+ ещё и горишь)", (p, w, l, t) -> {
			if (w.getRegistryKey() != World.OVERWORLD) return;
			long tod = w.getTimeOfDay() % 24000L;
			if (tod < 12000 && !w.isRaining() && w.isSkyVisible(p.getBlockPos())) {
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				if (l >= 2 && p.getEquippedStack(EquipmentSlot.HEAD).isEmpty()) p.setOnFireFor(3);
				fear(p, "helio", "Солнце жжёт! Прячусь!");
			}
		});

		add("myco", "Микофобия", PRarity.MYTHIC, "боязнь грибов", (p, w, l, t) -> {
			boolean bad = hasItem(p, s -> SHROOMS.contains(s.getItem()))
					|| near(w, p, MooshroomEntity.class, 8)
					|| count(w, p.getBlockPos(), 3, 2, 3,
							s -> s.isOf(Blocks.RED_MUSHROOM) || s.isOf(Blocks.BROWN_MUSHROOM)
									|| s.isOf(Blocks.RED_MUSHROOM_BLOCK) || s.isOf(Blocks.BROWN_MUSHROOM_BLOCK)
									|| s.isOf(Blocks.MUSHROOM_STEM), 1) > 0;
			if (bad) {
				fx(p, StatusEffects.NAUSEA, 5, 0);
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "myco", "ГРИБЫ! Уберите их!");
			}
		});

		add("olfacto", "Ольфактофобия", PRarity.MYTHIC, "боязнь запахов (вонючие предметы в инвентаре)", (p, w, l, t) -> {
			if (hasItem(p, s -> SMELLY.contains(s.getItem()))) {
				fx(p, StatusEffects.NAUSEA, 5, 0);
				fx(p, StatusEffects.HUNGER, 5, l - 1);
				fear(p, "olfacto", "Какая вонь! Выбрось это!");
			}
		});

		add("scoto", "Скотофобия", PRarity.MYTHIC, "боязнь темноты", (p, w, l, t) -> {
			if (w.getLightLevel(p.getBlockPos()) <= 3) {
				fx(p, StatusEffects.SLOWNESS, 3, l - 1);
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				if (l >= 2) fx(p, StatusEffects.DARKNESS, 3, 0);
				fear(p, "scoto", "ТЕМНОТА! Дайте факел!");
			}
		});

		add("eremo", "Эремофобия", PRarity.MYTHIC, "боязнь одиночества (никого нет рядом)", (p, w, l, t) -> {
			MinecraftServer s = p.getServer();
			if (s == null || s.getCurrentPlayerCount() < 2) return;
			boolean alone = w.getPlayers().stream()
					.noneMatch(o -> o != p && !o.isSpectator() && o.squaredDistanceTo(p) < 48 * 48);
			if (alone) {
				fx(p, StatusEffects.WEAKNESS, 3, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				fear(p, "eremo", "Одиноко... Где все?");
			}
		});

		add("thanato", "Танатофобия", PRarity.MYTHIC, "боязнь смерти (мало здоровья)", (p, w, l, t) -> {
			if (p.getHealth() <= 8) {
				fx(p, StatusEffects.DARKNESS, 4, 0);
				fx(p, StatusEffects.WEAKNESS, 4, l - 1);
				fx(p, StatusEffects.SLOWNESS, 3, 0);
				if (l >= 2) fx(p, StatusEffects.BLINDNESS, 2, 0);
				fear(p, "thanato", "Я УМРУ! Я УМРУ!");
			}
		});
	}

	// ------------------------------------------------------------------ служебное

	private static void add(String id, String name, PRarity r, String desc, Phobia.Effect e) {
		Phobia ph = new Phobia(id, name, r, desc, e);
		ALL.add(ph);
		BY_ID.put(id, ph);
	}

	public static void reset() {
		for (int i = 0; i < nextAt.length; i++) nextAt[i] = 0;
		nextSwap = 0;
		COOLDOWN.clear();
		VISITED.clear();
	}

	private static void fx(ServerPlayerEntity p, StatusEffect e, int sec, int amp) {
		p.addStatusEffect(new StatusEffectInstance(e, sec * 20, Math.max(0, amp), false, false, true));
	}

	/** Сообщение в экшн-баре, не чаще раза в 10 секунд на фобию. */
	private static void fear(ServerPlayerEntity p, String id, String msg) {
		MinecraftServer s = p.getServer();
		if (s == null) return;
		int now = s.getTicks();
		String key = p.getUuidAsString() + id;
		Integer last = COOLDOWN.get(key);
		if (last != null && now - last < 200) return;
		COOLDOWN.put(key, now);
		p.sendMessage(Text.literal(msg).formatted(Formatting.RED), true);
	}

	private static <T extends Entity> boolean near(ServerWorld w, ServerPlayerEntity p, Class<T> c, double r) {
		return !w.getEntitiesByClass(c, p.getBoundingBox().expand(r), e -> true).isEmpty();
	}

	private static int count(ServerWorld w, BlockPos c, int rx, int ry, int rz, Predicate<BlockState> f, int cap) {
		int n = 0;
		for (BlockPos pos : BlockPos.iterate(c.add(-rx, -ry, -rz), c.add(rx, ry, rz))) {
			if (f.test(w.getBlockState(pos)) && ++n >= cap) return n;
		}
		return n;
	}

	private static int depth(ServerWorld w, BlockPos pos) {
		int d = 0;
		while (d < 12 && w.getBlockState(pos.down(d + 1)).isAir()) d++;
		return d;
	}

	private static boolean hasItem(ServerPlayerEntity p, Predicate<ItemStack> f) {
		PlayerInventory inv = p.getInventory();
		for (int i = 0; i < inv.size(); i++) {
			ItemStack s = inv.getStack(i);
			if (!s.isEmpty() && f.test(s)) return true;
		}
		return false;
	}

	private static boolean dirty(BlockState s) {
		return s.isOf(Blocks.MUD) || s.isOf(Blocks.MUDDY_MANGROVE_ROOTS) || s.isOf(Blocks.CLAY)
				|| s.isOf(Blocks.SLIME_BLOCK) || s.isOf(Blocks.HONEY_BLOCK) || s.isOf(Blocks.SOUL_SAND)
				|| s.isOf(Blocks.COBWEB);
	}

	private static boolean icy(BlockState s) {
		return s.isOf(Blocks.ICE) || s.isOf(Blocks.PACKED_ICE) || s.isOf(Blocks.BLUE_ICE) || s.isOf(Blocks.FROSTED_ICE)
				|| s.isOf(Blocks.SNOW_BLOCK) || s.isOf(Blocks.SNOW) || s.isOf(Blocks.POWDER_SNOW);
	}

	public static int level(ServerPlayerEntity p, String id) {
		return PhobiaState.get(p.getServer()).of(p.getUuid()).getOrDefault(id, 0);
	}

	// ------------------------------------------------------------------ выдача, обмен

	/** Выдаёт фобию. Если уже есть, уровень растёт (стак), максимум 3. */
	public static void give(ServerPlayerEntity p, Phobia ph, int amount) {
		PhobiaState st = PhobiaState.get(p.getServer());
		Map<String, Integer> m = st.of(p.getUuid());
		int lvl = Math.min(MAX_LEVEL, m.getOrDefault(ph.id, 0) + amount);
		m.put(ph.id, lvl);
		st.markDirty();

		String stack = lvl > 1 ? " ×" + lvl : "";
		p.sendMessage(Text.literal("☠ Новая фобия [" + ph.rarity.label + "]: " + ph.name + stack + " — " + ph.desc)
				.formatted(ph.rarity.color), false);
		p.networkHandler.sendPacket(new SubtitleS2CPacket(Text.literal(ph.name + stack).formatted(ph.rarity.color)));
		p.networkHandler.sendPacket(new TitleS2CPacket(Text.literal("НОВАЯ ФОБИЯ").formatted(Formatting.DARK_RED, Formatting.BOLD)));
		p.getServerWorld().playSound(null, p.getBlockPos(),
				ph.rarity == PRarity.MYTHIC ? SoundEvents.ENTITY_ELDER_GUARDIAN_CURSE : SoundEvents.ENTITY_ENDERMAN_STARE,
				SoundCategory.PLAYERS, 0.8f, 1f);
	}

	private static void grantRandom(ServerPlayerEntity p, PRarity r) {
		Map<String, Integer> m = PhobiaState.get(p.getServer()).of(p.getUuid());
		List<Phobia> all = new ArrayList<>();
		List<Phobia> fresh = new ArrayList<>();
		for (Phobia ph : ALL) {
			if (ph.rarity != r) continue;
			all.add(ph);
			if (!m.containsKey(ph.id)) fresh.add(ph);
		}
		List<Phobia> pool = (!fresh.isEmpty() && RND.nextInt(100) < 70) ? fresh : all;
		give(p, pool.get(RND.nextInt(pool.size())), 1);
	}

	/** Одна фобия переходит от одного игрока к другому и стакается у получателя. */
	private static void swap(MinecraftServer s) {
		List<ServerPlayerEntity> ps = new ArrayList<>(s.getPlayerManager().getPlayerList());
		if (ps.size() < 2) return;
		Collections.shuffle(ps, RND);
		PhobiaState st = PhobiaState.get(s);
		for (int i = 0; i < ps.size(); i++) {
			ServerPlayerEntity a = ps.get(i);
			ServerPlayerEntity b = ps.get((i + 1) % ps.size());
			Map<String, Integer> m = st.of(a.getUuid());
			if (m.isEmpty()) continue;
			List<String> ids = new ArrayList<>(m.keySet());
			Phobia ph = BY_ID.get(ids.get(RND.nextInt(ids.size())));
			if (ph == null) continue;
			int l = m.get(ph.id);
			if (l <= 1) m.remove(ph.id); else m.put(ph.id, l - 1);
			st.markDirty();
			give(b, ph, 1);
			s.getPlayerManager().broadcast(Text.literal("Фобия «" + ph.name + "» перешла от "
					+ a.getName().getString() + " к " + b.getName().getString() + "!").formatted(Formatting.DARK_PURPLE), false);
			return;
		}
	}

	// ------------------------------------------------------------------ тики и события

	public static void tick(MinecraftServer s) {
		if (!enabled) return;
		int now = s.getTicks();
		if (nextAt[0] == 0) {
			for (int i = 0; i < RARITIES.length; i++) nextAt[i] = now + RARITIES[i].minutes * 1200;
			nextSwap = now + 15 * 1200;
		}
		for (int i = 0; i < RARITIES.length; i++) {
			if (now >= nextAt[i]) {
				nextAt[i] = now + RARITIES[i].minutes * 1200;
				for (ServerPlayerEntity p : new ArrayList<>(s.getPlayerManager().getPlayerList())) {
					if (!p.isSpectator()) grantRandom(p, RARITIES[i]);
				}
			}
		}
		if (now >= nextSwap) {
			nextSwap = now + 15 * 1200;
			swap(s);
		}
		if (now % 20 == 0) tickSecond(s);
	}

	private static void tickSecond(MinecraftServer s) {
		PhobiaState st = PhobiaState.get(s);
		for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) {
			if (p.isSpectator() || !p.isAlive()) continue;
			Map<String, Integer> m = st.data.get(p.getUuid());
			if (m == null || m.isEmpty()) continue;
			ServerWorld w = p.getServerWorld();
			for (Map.Entry<String, Integer> e : new ArrayList<>(m.entrySet())) {
				Phobia ph = BY_ID.get(e.getKey());
				if (ph != null) ph.effect.run(p, w, e.getValue(), s.getTicks());
			}
		}
	}

	public static void onChat(ServerPlayerEntity p) {
		if (!enabled) return;
		int l = level(p, "glosso");
		if (l <= 0) return;
		fx(p, StatusEffects.NAUSEA, 3 + l * 2, 0);
		fx(p, StatusEffects.SLOWNESS, 4, l - 1);
		fx(p, StatusEffects.WEAKNESS, 5, l - 1);
		fear(p, "glosso", "Голос дрожит... Все на меня смотрят!");
	}

	public static void onDamage(ServerPlayerEntity p, DamageSource src) {
		if (!enabled) return;
		int l = level(p, "algo");
		if (l > 0) {
			fx(p, StatusEffects.SLOWNESS, 4, l - 1);
			fx(p, StatusEffects.WEAKNESS, 5, l - 1);
			if (l >= 2) fx(p, StatusEffects.NAUSEA, 4, 0);
			fear(p, "algo", "АЙ! Больно!");
		}
		l = level(p, "atychi");
		if (l > 0 && src.isOf(DamageTypes.FALL)) {
			fx(p, StatusEffects.WEAKNESS, 8, l - 1);
			fx(p, StatusEffects.SLOWNESS, 5, l - 1);
			fear(p, "atychi", "Позор! Опять провал...");
		}
	}

	// ------------------------------------------------------------------ команды

	private static boolean op(ServerCommandSource s) { return s.hasPermissionLevel(2); }

	public static void registerCommands(CommandDispatcher<ServerCommandSource> d) {
		d.register(CommandManager.literal("fobii")
				.executes(ctx -> { show(ctx.getSource().getPlayerOrThrow()); return 1; })
				.then(CommandManager.literal("give").requires(Phobias::op)
						.then(CommandManager.argument("target", EntityArgumentType.player())
								.then(CommandManager.argument("id", StringArgumentType.word())
										.suggests((c, b) -> CommandSource.suggestMatching(BY_ID.keySet(), b))
										.executes(ctx -> {
											Phobia ph = BY_ID.get(StringArgumentType.getString(ctx, "id"));
											if (ph == null) {
												ctx.getSource().sendError(Text.literal("Нет такой фобии. Подсказка по Tab."));
												return 0;
											}
											give(EntityArgumentType.getPlayer(ctx, "target"), ph, 1);
											return 1;
										}))))
				.then(CommandManager.literal("clear").requires(Phobias::op)
						.then(CommandManager.argument("target", EntityArgumentType.player())
								.executes(ctx -> {
									ServerPlayerEntity t = EntityArgumentType.getPlayer(ctx, "target");
									PhobiaState st = PhobiaState.get(ctx.getSource().getServer());
									st.of(t.getUuid()).clear();
									st.markDirty();
									ctx.getSource().sendFeedback(() -> Text.literal("Фобии игрока " + t.getName().getString() + " вылечены."), true);
									return 1;
								})))
				.then(CommandManager.literal("on").requires(Phobias::op)
						.executes(ctx -> {
							enabled = true;
							ctx.getSource().sendFeedback(() -> Text.literal("Фобии: ВКЛ"), true);
							return 1;
						}))
				.then(CommandManager.literal("off").requires(Phobias::op)
						.executes(ctx -> {
							enabled = false;
							ctx.getSource().sendFeedback(() -> Text.literal("Фобии: выкл"), true);
							return 1;
						})));
	}

	private static void show(ServerPlayerEntity p) {
		Map<String, Integer> m = PhobiaState.get(p.getServer()).of(p.getUuid());
		if (m.isEmpty()) {
			p.sendMessage(Text.literal("У тебя пока нет фобий. Пока.").formatted(Formatting.GREEN), false);
			return;
		}
		p.sendMessage(Text.literal("Твои фобии:").formatted(Formatting.WHITE, Formatting.BOLD), false);
		for (PRarity r : RARITIES) {
			for (Phobia ph : ALL) {
				int l = m.getOrDefault(ph.id, 0);
				if (ph.rarity == r && l > 0) {
					p.sendMessage(Text.literal(" • " + ph.name + (l > 1 ? " ×" + l : "") + " [" + r.label + "] — " + ph.desc)
							.formatted(r.color), false);
				}
			}
		}
	}
}
