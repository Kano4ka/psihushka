package com.psihushka;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.block.Blocks;
import net.minecraft.block.BlockState;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.inventory.Inventories;
import net.minecraft.item.AxeItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.SwordItem;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.stat.Stats;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * Королевство-диктатура. Каждые пару минут король издаёт новый абсурдный указ:
 * то запрещает прыгать, то требует налог землёй, то ставит всех в очередь за пайком.
 * Нарушил указ: предупреждение, нарушил второй раз: небесная тюрьма на 20 секунд.
 */
public final class Korolevstvo {
	public static boolean enabled = true;
	private static final Random RND = new Random();

	// ------------------------------------------------------------------ состояние

	private static final class PState {
		int strikes, immuneUntil, jailUntil;
		ServerWorld retWorld;
		double rx, ry, rz;
		float ryaw, rpitch;
		Vec3d lastPos;
		int idleSec, sneakCount, jumps;
		boolean wasSneaking, chatted, praised, paid, brokeBlock, done;
		Vec3d queuePos;
		final Map<String, Integer> last = new HashMap<>();

		int delta(String key, int cur) {
			int prev = last.getOrDefault(key, cur);
			last.put(key, cur);
			return cur - prev;
		}

		void resetDecree() {
			strikes = 0;
			idleSec = 0;
			sneakCount = 0;
			jumps = 0;
			chatted = praised = paid = brokeBlock = done = false;
			queuePos = null;
			lastPos = null;
			last.clear();
		}
	}

	private static final class Decree {
		final String text;
		int seconds;
		final boolean obligation;
		final BiPredicate<ServerPlayerEntity, PState> check; // запрет: true = нарушил; обязанность: true = выполнил
		ToIntFunction<MinecraftServer> secondsFn;
		Consumer<MinecraftServer> onStart = s -> { };
		Consumer<MinecraftServer> onSecond = s -> { };

		Decree(String text, int seconds, boolean obligation, BiPredicate<ServerPlayerEntity, PState> check) {
			this.text = text;
			this.seconds = seconds;
			this.obligation = obligation;
			this.check = check;
		}

		Decree dyn(ToIntFunction<MinecraftServer> f) { secondsFn = f; return this; }
		Decree start(Consumer<MinecraftServer> c) { onStart = c; return this; }
		Decree second(Consumer<MinecraftServer> c) { onSecond = c; return this; }
	}

	private static final Map<UUID, PState> STATES = new HashMap<>();
	private static final Deque<UUID> QUEUE = new ArrayDeque<>();
	private static UUID king;
	private static Decree active, lastDecree;
	private static int activeNo, startTick, endTick, nextDecree, nextThreat, nextServe, activeSeconds;
	private static boolean taxActive, queueActive;
	private static Item taxItem = Items.DIRT;
	private static int taxCount = 16;
	private static int lastKingJail = -10000;

	private static final String[] THREATS = {
			"Король видит всё. Король слышит всё. Король записывает.",
			"%s, твоя камера уже готова.",
			"Стража проверяет карманы!",
			"Кто не работает, тот сидит. Кто работает, тот тоже сидит.",
			"Слава королю! (Это не просьба.)",
			"Подозрительно тихо. Стража уже идёт, %s.",
			"Тюрьма скучает по тебе, %s.",
			"Закон суров, но он закон. А завтра он будет другим."};

	private static final List<Decree> DECREES = new ArrayList<>();

	static {
		// ---------- запреты ----------
		DECREES.add(new Decree("Запрещено прыгать!", 75, false,
				(p, s) -> s.delta("jump", stat(p, Stats.JUMP)) > 0));
		DECREES.add(new Decree("Запрещено бегать!", 75, false, (p, s) -> p.isSprinting()));
		DECREES.add(new Decree("Запрещено приседать!", 60, false, (p, s) -> p.isSneaking()));
		DECREES.add(new Decree("Запрещено наступать на траву!", 75, false,
				(p, s) -> p.isOnGround() && p.getWorld().getBlockState(p.getBlockPos().down()).isOf(Blocks.GRASS_BLOCK)));
		DECREES.add(new Decree("Запрещено стоять на месте!", 80, false, (p, s) -> {
			Vec3d pos = p.getPos();
			if (s.lastPos != null && pos.squaredDistanceTo(s.lastPos) < 0.6) {
				s.idleSec++;
			} else {
				s.idleSec = 0;
				s.lastPos = pos;
			}
			if (s.idleSec >= 6) {
				s.idleSec = 0;
				return true;
			}
			return false;
		}));
		DECREES.add(new Decree("Запрещено смотреть в небо!", 60, false, (p, s) -> p.getPitch() < -55));
		DECREES.add(new Decree("Запрещено держать оружие в руках!", 75, false,
				(p, s) -> p.getMainHandStack().getItem() instanceof SwordItem || p.getMainHandStack().getItem() instanceof AxeItem));
		DECREES.add(new Decree("Запрещено касаться воды!", 75, false, (p, s) -> p.isTouchingWater()));
		DECREES.add(new Decree("Запрещено ломать блоки!", 75, false, (p, s) -> {
			boolean b = s.brokeBlock;
			s.brokeBlock = false;
			return b;
		}));
		DECREES.add(new Decree("Запрещено ходить без шлема!", 90, false,
				(p, s) -> p.getEquippedStack(EquipmentSlot.HEAD).isEmpty()));
		DECREES.add(new Decree("Запрещено разговаривать! Молчать!", 60, false, (p, s) -> {
			boolean b = s.chatted;
			s.chatted = false;
			return b;
		}));

		// ---------- обязанности (выполни до конца указа, иначе нарушение) ----------
		DECREES.add(new Decree("Все обязаны написать в чат: «Слава королю!»", 45, true, (p, s) -> s.praised));
		DECREES.add(new Decree("Королевский танец! Присядьте 10 раз!", 40, true, (p, s) -> s.sneakCount >= 10));
		DECREES.add(new Decree("Подпрыгните 5 раз в честь короля!", 40, true, (p, s) -> {
			s.jumps += Math.max(0, s.delta("jump", stat(p, Stats.JUMP)));
			return s.jumps >= 5;
		}));
		DECREES.add(tax("грязь", Items.DIRT, 16));
		DECREES.add(tax("булыжник", Items.COBBLESTONE, 32));
		DECREES.add(tax("палки", Items.STICK, 20));
		DECREES.add(tax("пшеницу", Items.WHEAT, 12));
		DECREES.add(new Decree("Королевский паёк! Встаньте в очередь командой /ochered и не отходите от места!",
				60, true, (p, s) -> s.done)
				.dyn(srv -> 45 + 8 * srv.getCurrentPlayerCount())
				.start(srv -> {
					QUEUE.clear();
					queueActive = true;
					nextServe = srv.getTicks() + 200;
				})
				.second(Korolevstvo::queueSecond));
	}

	private static Decree tax(String what, Item item, int count) {
		return new Decree("Налог на " + what + "! Сдайте " + count + " шт. командой /nalog", 90, true, (p, s) -> s.paid)
				.start(srv -> {
					taxItem = item;
					taxCount = count;
					taxActive = true;
				});
	}

	private static int stat(ServerPlayerEntity p, Identifier id) {
		return p.getStatHandler().getStat(Stats.CUSTOM.getOrCreateStat(id));
	}

	private static PState state(ServerPlayerEntity p) {
		return STATES.computeIfAbsent(p.getUuid(), k -> new PState());
	}

	private static boolean isKing(ServerPlayerEntity p) {
		return king != null && king.equals(p.getUuid());
	}

	private static boolean eligible(ServerPlayerEntity p, PState st, int now) {
		return !p.isSpectator() && !isKing(p) && !(st.jailUntil != 0 && now < st.jailUntil);
	}

	public static void reset() {
		STATES.clear();
		QUEUE.clear();
		active = null;
		lastDecree = null;
		activeNo = 0;
		nextDecree = 0;
		nextThreat = 0;
		taxActive = false;
		queueActive = false;
		lastKingJail = -10000;
	}

	// ------------------------------------------------------------------ главный цикл

	public static void tick(MinecraftServer s) {
		if (!enabled) return;
		int now = s.getTicks();
		List<ServerPlayerEntity> players = s.getPlayerManager().getPlayerList();

		for (ServerPlayerEntity p : players) {
			PState st = state(p);
			boolean sn = p.isSneaking();
			if (sn && !st.wasSneaking) st.sneakCount++;
			st.wasSneaking = sn;
		}
		if (now % 20 != 0) return;

		for (ServerPlayerEntity p : players) {
			PState st = state(p);
			if (st.jailUntil != 0 && now >= st.jailUntil) release(p, st, now);
		}

		if (active == null) {
			if (nextDecree == 0) nextDecree = now + 20 * 25;
			if (now >= nextDecree) startDecree(s, now);
		} else {
			active.onSecond.accept(s);
			for (ServerPlayerEntity p : players) {
				PState st = state(p);
				if (!eligible(p, st, now)) continue;
				if (active.obligation) {
					if (!st.done && active.check.test(p, st)) st.done = true;
				} else if (now >= startTick + 100 && active.check.test(p, st)) {
					violate(p, st, now, "нарушен указ №" + activeNo);
				}
			}
			if (now >= endTick) endDecree(s, now);
		}

		if (nextThreat == 0) nextThreat = now + 20 * 90;
		if (now >= nextThreat && !players.isEmpty()) {
			nextThreat = now + 20 * (70 + RND.nextInt(60));
			String name = players.get(RND.nextInt(players.size())).getName().getString();
			broadcast(s, Text.literal("Стража: " + String.format(THREATS[RND.nextInt(THREATS.length)], name))
					.formatted(Formatting.DARK_RED));
		}
	}

	private static void startDecree(MinecraftServer s, int now) {
		Decree d;
		do {
			d = DECREES.get(RND.nextInt(DECREES.size()));
		} while (d == lastDecree && DECREES.size() > 1);
		lastDecree = d;
		activeNo++;
		for (PState st : STATES.values()) st.resetDecree();
		taxActive = false;
		queueActive = false;
		d.onStart.accept(s);
		active = d;
		activeSeconds = d.secondsFn != null ? d.secondsFn.applyAsInt(s) : d.seconds;
		startTick = now;
		endTick = now + 20 * activeSeconds;

		Text head = Text.literal("★ УКАЗ КОРОЛЯ №" + activeNo + " ★").formatted(Formatting.GOLD, Formatting.BOLD);
		Text body = Text.literal(d.text + " (" + activeSeconds + " сек.)").formatted(Formatting.YELLOW);
		broadcast(s, head);
		broadcast(s, body);
		for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) {
			p.networkHandler.sendPacket(new SubtitleS2CPacket(Text.literal(d.text).formatted(Formatting.YELLOW)));
			p.networkHandler.sendPacket(new TitleS2CPacket(Text.literal("УКАЗ №" + activeNo).formatted(Formatting.GOLD, Formatting.BOLD)));
		}
	}

	private static void endDecree(MinecraftServer s, int now) {
		if (active.obligation) {
			for (ServerPlayerEntity p : s.getPlayerManager().getPlayerList()) {
				PState st = state(p);
				if (eligible(p, st, now) && !st.done) violate(p, st, now, "не выполнен указ №" + activeNo);
			}
		}
		broadcast(s, Text.literal("Указ №" + activeNo + " отменён. Король передумал.").formatted(Formatting.GRAY));
		active = null;
		taxActive = false;
		queueActive = false;
		QUEUE.clear();
		nextDecree = now + 20 * (10 + RND.nextInt(25));
	}

	// ------------------------------------------------------------------ нарушения и тюрьма

	private static void violate(ServerPlayerEntity p, PState st, int now, String reason) {
		if (now < st.immuneUntil) return;
		st.immuneUntil = now + 100;
		st.strikes++;
		if (st.strikes >= 2) {
			jail(p, st, now, 400, reason);
		} else {
			p.sendMessage(Text.literal("СТРАЖА: " + reason + "! Предупреждение 1/2. Ещё раз, и в тюрьму!")
					.formatted(Formatting.RED, Formatting.BOLD), false);
		}
	}

	private static BlockPos prisonCenter(ServerWorld w) {
		BlockPos sp = w.getSpawnPos();
		return new BlockPos(sp.getX(), 300, sp.getZ());
	}

	private static void buildPrison(ServerWorld w) {
		BlockPos c = prisonCenter(w);
		for (int dx = -3; dx <= 3; dx++) {
			for (int dz = -3; dz <= 3; dz++) {
				boolean wall = Math.abs(dx) == 3 || Math.abs(dz) == 3;
				for (int dy = 0; dy <= 4; dy++) {
					BlockState bs;
					if (dy == 0 || dy == 4) bs = Blocks.STONE_BRICKS.getDefaultState();
					else bs = wall ? Blocks.IRON_BARS.getDefaultState() : Blocks.AIR.getDefaultState();
					w.setBlockState(c.add(dx, dy, dz), bs);
				}
			}
		}
		w.setBlockState(c.add(0, 4, 0), Blocks.SEA_LANTERN.getDefaultState());
	}

	private static void jail(ServerPlayerEntity p, PState st, int now, int ticks, String reason) {
		if (st.jailUntil != 0 && now < st.jailUntil) return;
		ServerWorld ow = p.getServer().getOverworld();
		buildPrison(ow);
		st.retWorld = p.getServerWorld();
		st.rx = p.getX();
		st.ry = p.getY();
		st.rz = p.getZ();
		st.ryaw = p.getYaw();
		st.rpitch = p.getPitch();
		BlockPos c = prisonCenter(ow);
		p.teleport(ow, c.getX() + 0.5, c.getY() + 1, c.getZ() + 0.5, p.getYaw(), 0f);
		st.jailUntil = now + ticks;
		st.strikes = 0;
		st.queuePos = null;
		QUEUE.remove(p.getUuid());
		broadcast(p.getServer(), Text.literal("🔒 " + p.getName().getString() + " отправлен в тюрьму: " + reason + ".")
				.formatted(Formatting.RED));
		ow.playSound(null, p.getBlockPos(), SoundEvents.BLOCK_IRON_DOOR_CLOSE, SoundCategory.PLAYERS, 1f, 0.7f);
	}

	private static void release(ServerPlayerEntity p, PState st, int now) {
		st.jailUntil = 0;
		st.immuneUntil = now + 200;
		ServerWorld w = st.retWorld;
		double x = st.rx, y = st.ry, z = st.rz;
		float yaw = st.ryaw, pitch = st.rpitch;
		if (w == null) {
			w = p.getServer().getOverworld();
			BlockPos sp = w.getSpawnPos();
			x = sp.getX() + 0.5;
			z = sp.getZ() + 0.5;
			y = w.getTopY(Heightmap.Type.MOTION_BLOCKING, sp.getX(), sp.getZ());
			yaw = 0f;
			pitch = 0f;
		}
		p.teleport(w, x, y, z, yaw, pitch);
		st.retWorld = null;
		p.sendMessage(Text.literal("Ты свободен. Веди себя хорошо.").formatted(Formatting.GREEN), false);
	}

	/** Если игрок вышел из игры в тюрьме и сервер перезапустили, возвращаем его на спавн. */
	public static void onJoin(ServerPlayerEntity p) {
		if (!enabled) return;
		PState st = state(p);
		if (st.jailUntil != 0) return;
		ServerWorld ow = p.getServer().getOverworld();
		if (p.getServerWorld() != ow) return;
		BlockPos c = prisonCenter(ow);
		if (Math.abs(p.getX() - c.getX()) < 6 && Math.abs(p.getZ() - c.getZ()) < 6 && p.getY() >= c.getY()) {
			BlockPos sp = ow.getSpawnPos();
			int y = ow.getTopY(Heightmap.Type.MOTION_BLOCKING, sp.getX(), sp.getZ());
			p.teleport(ow, sp.getX() + 0.5, y, sp.getZ() + 0.5, 0f, 0f);
		}
	}

	// ------------------------------------------------------------------ очередь

	private static void queueSecond(MinecraftServer s) {
		int now = s.getTicks();
		Iterator<UUID> it = QUEUE.iterator();
		while (it.hasNext()) {
			UUID u = it.next();
			ServerPlayerEntity p = s.getPlayerManager().getPlayer(u);
			PState st = STATES.get(u);
			if (p == null || st == null || st.queuePos == null) {
				it.remove();
				continue;
			}
			if (p.getPos().squaredDistanceTo(st.queuePos) > 16) {
				it.remove();
				st.queuePos = null;
				violate(p, st, now, "вылез из очереди");
			}
		}
		if (now >= nextServe && !QUEUE.isEmpty()) {
			nextServe = now + 160;
			UUID u = QUEUE.poll();
			ServerPlayerEntity p = s.getPlayerManager().getPlayer(u);
			if (p != null) {
				PState st = state(p);
				st.done = true;
				st.queuePos = null;
				p.getInventory().offerOrDrop(new ItemStack(Items.BREAD, 3));
				p.sendMessage(Text.literal("Ты обслужен! Король милостив: 3 хлеба.").formatted(Formatting.GREEN), false);
			}
		}
	}

	// ------------------------------------------------------------------ события

	public static void onChat(ServerPlayerEntity p, String msg) {
		if (!enabled) return;
		PState st = state(p);
		st.chatted = true;
		if (msg.toLowerCase().contains("слава королю")) st.praised = true;
	}

	public static void onBreak(ServerPlayerEntity p) {
		if (!enabled) return;
		state(p).brokeBlock = true;
	}

	private static void broadcast(MinecraftServer s, Text t) {
		s.getPlayerManager().broadcast(t, false);
	}

	// ------------------------------------------------------------------ команды

	private static boolean op(ServerCommandSource s) { return s.hasPermissionLevel(2); }

	private static void say(ServerPlayerEntity p, String msg, Formatting f) {
		p.sendMessage(Text.literal(msg).formatted(f), false);
	}

	public static void registerCommands(CommandDispatcher<ServerCommandSource> d) {
		d.register(CommandManager.literal("korol")
				.executes(ctx -> {
					MinecraftServer srv = ctx.getSource().getServer();
					ServerPlayerEntity k = king == null ? null : srv.getPlayerManager().getPlayer(king);
					ctx.getSource().sendFeedback(() -> Text.literal(k == null
							? "Трон пуст. Правят указы."
							: "Король: " + k.getName().getString()), false);
					return 1;
				})
				.then(CommandManager.literal("clear").requires(Korolevstvo::op)
						.executes(ctx -> {
							king = null;
							ctx.getSource().sendFeedback(() -> Text.literal("Король свергнут."), true);
							return 1;
						}))
				.then(CommandManager.argument("target", EntityArgumentType.player()).requires(Korolevstvo::op)
						.executes(ctx -> {
							ServerPlayerEntity t = EntityArgumentType.getPlayer(ctx, "target");
							king = t.getUuid();
							broadcast(ctx.getSource().getServer(),
									Text.literal("♛ Новый король: " + t.getName().getString() + ". Да здравствует король!")
											.formatted(Formatting.GOLD, Formatting.BOLD));
							return 1;
						})));

		d.register(CommandManager.literal("posadit")
				.then(CommandManager.argument("target", EntityArgumentType.player())
						.executes(ctx -> {
							ServerCommandSource src = ctx.getSource();
							ServerPlayerEntity target = EntityArgumentType.getPlayer(ctx, "target");
							ServerPlayerEntity me = src.getPlayer();
							boolean admin = op(src);
							if (!admin && (me == null || !isKing(me))) {
								src.sendError(Text.literal("Ты не король. Посадить тебя, что ли?"));
								return 0;
							}
							if (isKing(target)) {
								src.sendError(Text.literal("Короля сажать нельзя."));
								return 0;
							}
							int now = src.getServer().getTicks();
							if (!admin && now - lastKingJail < 600) {
								src.sendError(Text.literal("Не так быстро. Тюрьма ещё не остыла."));
								return 0;
							}
							lastKingJail = now;
							jail(target, state(target), now, 600, "по приказу короля");
							return 1;
						})));

		d.register(CommandManager.literal("ukaz")
				.then(CommandManager.argument("text", StringArgumentType.greedyString())
						.executes(ctx -> {
							ServerCommandSource src = ctx.getSource();
							ServerPlayerEntity me = src.getPlayer();
							if (!op(src) && (me == null || !isKing(me))) {
								src.sendError(Text.literal("Указы издаёт только король."));
								return 0;
							}
							broadcast(src.getServer(), Text.literal("★ УКАЗ КОРОЛЯ ★ " + StringArgumentType.getString(ctx, "text"))
									.formatted(Formatting.GOLD, Formatting.BOLD));
							return 1;
						})));

		d.register(CommandManager.literal("nalog").executes(ctx -> {
			ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
			PState st = state(p);
			if (!enabled || active == null || !taxActive) {
				say(p, "Налогов сегодня нет. Не торопись, скоро придумаем.", Formatting.YELLOW);
				return 0;
			}
			if (st.paid) {
				say(p, "Ты уже заплатил. Король доволен.", Formatting.YELLOW);
				return 0;
			}
			int have = Inventories.remove(p.getInventory(), s -> s.isOf(taxItem), taxCount, true);
			if (have < taxCount) {
				say(p, "Не хватает! Нужно " + taxCount + " шт., у тебя " + have + ".", Formatting.RED);
				return 0;
			}
			Inventories.remove(p.getInventory(), s -> s.isOf(taxItem), taxCount, false);
			p.playerScreenHandler.sendContentUpdates();
			st.paid = true;
			say(p, "Налог уплачен. Король благодарит за грязные деньги.", Formatting.GREEN);
			return 1;
		}));

		d.register(CommandManager.literal("ochered").executes(ctx -> {
			ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
			PState st = state(p);
			if (!enabled || !queueActive) {
				say(p, "Очереди нет. Но ты всё равно постой, вдруг дадут.", Formatting.YELLOW);
				return 0;
			}
			if (isKing(p)) {
				say(p, "Король без очереди. Король и так всё получит.", Formatting.GOLD);
				return 0;
			}
			if (st.done) {
				say(p, "Ты уже получил паёк. Жадность наказуема.", Formatting.YELLOW);
				return 0;
			}
			if (QUEUE.contains(p.getUuid())) {
				say(p, "Ты уже стоишь. Не лезь вперёд.", Formatting.YELLOW);
				return 0;
			}
			QUEUE.add(p.getUuid());
			st.queuePos = p.getPos();
			say(p, "Ты в очереди, позиция №" + QUEUE.size() + ". Не отходи дальше 4 блоков!", Formatting.GREEN);
			return 1;
		}));

		d.register(CommandManager.literal("korolevstvo").requires(Korolevstvo::op)
				.then(CommandManager.literal("on").executes(ctx -> {
					enabled = true;
					ctx.getSource().sendFeedback(() -> Text.literal("Королевство: ВКЛ"), true);
					return 1;
				}))
				.then(CommandManager.literal("off").executes(ctx -> {
					enabled = false;
					ctx.getSource().sendFeedback(() -> Text.literal("Королевство: выкл"), true);
					return 1;
				}))
				.then(CommandManager.literal("free")
						.then(CommandManager.argument("target", EntityArgumentType.player()).executes(ctx -> {
							ServerPlayerEntity t = EntityArgumentType.getPlayer(ctx, "target");
							PState st = state(t);
							if (st.jailUntil == 0) {
								ctx.getSource().sendError(Text.literal("Он и так на свободе."));
								return 0;
							}
							release(t, st, ctx.getSource().getServer().getTicks());
							return 1;
						}))));
	}
}
