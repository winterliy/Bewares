package winterliy.bewares

import java.util.UUID
import org.bukkit.*
import org.bukkit.block.Block
import org.bukkit.block.BlockState
import org.bukkit.block.data.type.Bed
import org.bukkit.command.*
import org.bukkit.entity.*
import org.bukkit.event.*
import org.bukkit.event.block.*
import org.bukkit.event.entity.*
import org.bukkit.event.player.*
import org.bukkit.event.inventory.*
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.BoundingBox
import net.kyori.adventure.text.Component

class Bewares : JavaPlugin(), Listener {
    private val colors = listOf("RED", "BLUE", "GREEN", "YELLOW", "PINK", "WHITE", "CYAN", "GRAY")
    private val origins = mutableMapOf<UUID, Location>()
    private val roster = linkedMapOf<UUID, String>()
    private val beds = mutableMapOf<Location, String>()
    private val edits = linkedMapOf<Location, BlockState>()
    private val placed = mutableSetOf<Location>()
    private val out = mutableSetOf<UUID>()
    private val waiting = mutableMapOf<UUID, Int>()
    private val drops = mutableSetOf<Item>()
    private var phase = Phase.WAITING
    private var time = 0
    private val playing get() = phase == Phase.PLAYING
    private val goods = listOf(
        Triple(Material.WHITE_WOOL, 16, Material.IRON_INGOT to 4),
        Triple(Material.END_STONE, 12, Material.IRON_INGOT to 24),
        Triple(Material.STONE_SWORD, 1, Material.IRON_INGOT to 10),
        Triple(Material.IRON_SWORD, 1, Material.GOLD_INGOT to 7),
        Triple(Material.WOODEN_PICKAXE, 1, Material.IRON_INGOT to 10),
        Triple(Material.SHEARS, 1, Material.IRON_INGOT to 20),
        Triple(Material.GOLDEN_APPLE, 1, Material.GOLD_INGOT to 3),
        Triple(Material.DIAMOND_SWORD, 1, Material.EMERALD to 4),
        Triple(Material.DIAMOND_PICKAXE, 1, Material.DIAMOND to 3)
    )
    private val shop by lazy {
        server.createInventory(null, 9, Component.text("BedWars 상점")).apply {
            goods.forEachIndexed { i, (type, count, cost) ->
                setItem(i, ItemStack(type, count).apply {
                    editMeta { it.lore(listOf(Component.text("${cost.second} × ${cost.first}"))) }
                })
            }
        }
    }
    private fun loc(key: String) = config.getLocation(key)
    private fun inside(l: Location): Boolean {
        val a = loc("pos1") ?: return false
        val b = loc("pos2") ?: return false
        return l.world == a.world && a.world == b.world && BoundingBox.of(a.block, b.block).contains(l.toVector())
    }
    private fun teams() = colors.filter { loc("$it.spawn") != null }
    private fun active() = roster.filterKeys { it !in out }
    private fun say(msg: String) = roster.keys.forEach { server.getPlayer(it)?.sendMessage(msg) }
    override fun onEnable() {
        server.pluginManager.registerEvents(this, this)
        server.scheduler.runTaskTimer(this, Runnable { second() }, 20L, 20L)
    }
    override fun onDisable() = finish()

    override fun onCommand(sender: CommandSender, cmd: Command, label: String, args: Array<out String>): Boolean {
        val p = sender as? Player ?: return true
        val id = p.uniqueId
        val op = args.firstOrNull()
        when (op) {
            "join" -> {
                if (playing || id in roster || loc("lobby") == null || p.inventory.contents.any { it != null } ||
                    p.gameMode != GameMode.SURVIVAL || p.itemOnCursor.type != Material.AIR)
                    return p.tell("대기 중인 경기와 빈 인벤토리, 생존 모드가 필요합니다.")
                p.closeInventory()
                if (p.inventory.contents.any { it != null }) return p.tell("인벤토리를 비우세요.")
                origins[id] = p.location
                roster[id] = ""
                p.teleport(loc("lobby")!!)
                p.gameMode = GameMode.ADVENTURE
                say("${p.name} 참가 (${roster.size})")
                if (roster.size == 2) { phase = Phase.COUNTDOWN; time = 15 }
            }
            "leave" -> leave(p)
            "shop" -> if (playing && id in active() && id !in waiting &&
                loc("${roster[id]}.shop")?.let { it.world == p.world && it.distanceSquared(p.location) <= 16 } == true)
                p.openInventory(shop) else p.sendMessage("팀 상점 4블록 이내에서 사용하세요.")
            "status" -> p.sendMessage("$phase · ${roster.size}명 · ${active().values.distinct()} · 침대 ${beds.values.distinct()}")
            else -> {
                if (!p.hasPermission("bewares.admin")) return p.tell("/bw join | leave | shop | status")
                if (op == "stop") { finish(); return true }
                if (op == "start" && !playing) return p.tell(start())
                if (roster.isNotEmpty()) return p.tell("먼저 /bw stop")
                val team = args.getOrNull(1)?.uppercase()
                val key = when (op) {
                    "lobby", "pos1", "pos2", "diamond", "emerald" -> op
                    "spawn", "bed", "shoploc" -> {
                        if (team !in colors) return p.tell(colors.joinToString())
                        "$team.${if (op == "shoploc") "shop" else op}"
                    }
                    else -> return p.tell("/bw lobby | pos1 | pos2 | spawn/bed/shoploc <색> | diamond | emerald | start | stop")
                }
                val point = if (op == "bed") p.getTargetBlockExact(6)?.takeIf { it.blockData is Bed }?.location
                    ?: return p.tell("침대를 조준하세요.") else p.location
                config.set(key, point)
                saveConfig()
                p.sendMessage("$key 저장")
            }
        }
        return true
    }
    private fun Player.tell(s: String): Boolean { sendMessage(s); return true }

    private fun start(): String {
        val teams = teams().take(roster.size)
        if (teams.size < 2) return "두 팀과 두 명 이상이 필요합니다."
        val targets = mutableMapOf<Location, String>()
        for (t in teams) {
            for (key in listOf("spawn", "shop", "bed"))
                if (loc("$t.$key")?.let(::inside) != true) return "$t.$key 위치를 확인하세요."
            val b = loc("$t.bed")!!.block
            val data = b.blockData as? Bed ?: return "$t 침대 없음"
            val other = b.getRelative(if (data.part == Bed.Part.FOOT) data.facing else data.facing.oppositeFace)
            if (other.blockData !is Bed || !inside(other.location) || b.location in targets) return "$t 침대 오류"
            targets[b.location] = t
            targets[other.location] = t
        }
        beds.putAll(targets)
        phase = Phase.PLAYING
        time = 0
        roster.keys.shuffled().forEachIndexed { i, id ->
            roster[id] = teams[i % teams.size]
            server.getPlayer(id)?.let(::spawn)
        }
        say("시작! 침대를 지키세요. 상점에서 /bw shop")
        return "경기 시작"
    }

    private fun spawn(p: Player) {
        val team = roster[p.uniqueId] ?: return
        p.closeInventory()
        p.inventory.clear()
        p.gameMode = GameMode.SURVIVAL
        p.teleport(loc("$team.spawn")!!)
        p.fallDistance = 0f
        p.health = p.getMaxHealth()
        p.foodLevel = 20
        p.inventory.setHelmet(ItemStack(Material.LEATHER_HELMET).apply {
            editMeta(org.bukkit.inventory.meta.LeatherArmorMeta::class.java) {
                it.setColor(DyeColor.valueOf(team).color)
            }
        }
        )
        p.inventory.addItem(ItemStack(Material.WOODEN_SWORD))
        p.sendMessage("팀 $team")
    }

    private fun second() {
        if (phase == Phase.COUNTDOWN) {
            if (--time <= 0) { phase = Phase.WAITING; say(start()) } else say("$time 초 후 시작")
            return
        }
        if (!playing) return
        time++
        waiting.keys.toList().forEach { id ->
            if (waiting.getValue(id) <= time) {
                waiting.remove(id)
                server.getPlayer(id)?.let(::spawn)
            }
        }
        drops.removeIf { !it.isValid }
        fun generate(key: String, type: Material) {
            val l = loc(key) ?: return
            if (inside(l) && drops.size < 256) drops.add(l.world.dropItem(l, ItemStack(type)))
        }
        active().values.distinct().forEach {
            generate("$it.spawn", Material.IRON_INGOT)
            if (time % 5 == 0) generate("$it.spawn", Material.GOLD_INGOT)
        }
        if (time % 20 == 0) generate("diamond", Material.DIAMOND)
        if (time % 40 == 0) generate("emerald", Material.EMERALD)
        active().forEach { (id, team) ->
            if (id !in waiting) server.getPlayer(id)?.sendActionBar(Component.text("$team · 침대 ${if (team in beds.values) "✓" else "✗"} · 남은 팀 ${active().values.distinct().size}"))
        }
    }

    private fun leave(p: Player) {
        if (roster.remove(p.uniqueId) == null) return
        waiting.remove(p.uniqueId)
        out.remove(p.uniqueId)
        p.closeInventory()
        p.inventory.clear()
        p.gameMode = GameMode.SURVIVAL
        p.teleport(origins.remove(p.uniqueId) ?: loc("lobby")!!)
        if (!playing && roster.size < 2) phase = Phase.WAITING
        checkWin()
    }

    private fun checkWin() {
        if (playing && active().values.distinct().size <= 1) {
            say("승리 팀: ${active().values.firstOrNull() ?: "없음"}")
            finish()
        }
    }

    private fun finish() {
        phase = Phase.WAITING
        roster.keys.toList().forEach { server.getPlayer(it)?.let(::leave) }
        roster.clear()
        drops.forEach { it.remove() }
        drops.clear()
        edits.values.forEach { it.update(true, false) }
        edits.clear()
        beds.clear()
        placed.clear()
        waiting.clear()
        out.clear()
    }

    @EventHandler fun commands(e: PlayerCommandPreprocessEvent) {
        val cmd = e.message.substringBefore(' ').lowercase()
        if (e.player.uniqueId in roster && cmd !in setOf("/bw", "/bewares:bw")) {
            e.isCancelled = true
            e.player.sendMessage("먼저 /bw leave 로 퇴장하세요.")
        }
    }

    @EventHandler fun explode(e: EntityExplodeEvent) {
        if (playing) e.blockList().removeIf { inside(it.location) }
    }

    @EventHandler fun explode(e: BlockExplodeEvent) {
        if (playing) e.blockList().removeIf { inside(it.location) }
    }

    @EventHandler fun quit(e: PlayerQuitEvent) = leave(e.player)

    @EventHandler(ignoreCancelled = true)
    fun damage(e: EntityDamageEvent) {
        val p = e.entity as? Player ?: return
        val attacker = (e as? EntityDamageByEntityEvent)?.damager as? Player
        val id = p.uniqueId
        if (id !in roster && attacker?.uniqueId !in roster) return
        if (!playing || id !in active() || id in waiting ||
            attacker != null && (attacker.uniqueId !in active() || roster[attacker.uniqueId] == roster[id])) {
            e.isCancelled = true
            return
        }
        if (e.finalDamage >= p.health || e.cause == EntityDamageEvent.DamageCause.VOID) {
            e.isCancelled = true
            lose(p)
        }
    }

    private fun lose(p: Player) {
        val id = p.uniqueId
        if (id in waiting || id in out) return
        p.closeInventory()
        p.inventory.clear()
        p.gameMode = GameMode.SPECTATOR
        p.teleport(loc("${roster[id]}.spawn")!!)
        if (roster[id] in beds.values) {
            waiting[id] = time + 5
            p.sendMessage("5초 후 부활")
        } else {
            out.add(id)
            say("${p.name} 최종 탈락")
            checkWin()
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun move(e: PlayerMoveEvent) {
        if (playing && e.player.uniqueId in active() && !inside(e.to)) lose(e.player)
    }

    @EventHandler(ignoreCancelled = true)
    fun place(e: BlockPlaceEvent) {
        val b = e.block
        if (!playing || !inside(b.location) && e.player.uniqueId !in roster) return
        if (!inside(b.location) || e.player.uniqueId !in active() || !e.blockReplacedState.type.isAir ||
            !(b.type.name.endsWith("_WOOL") || b.type == Material.END_STONE)) {
            e.isCancelled = true
            return
        }
        edits.putIfAbsent(b.location, e.blockReplacedState)
        placed.add(b.location)
    }

    @EventHandler(ignoreCancelled = true)
    fun breakBlock(e: BlockBreakEvent) {
        val l = e.block.location
        if (!playing || !inside(l) && e.player.uniqueId !in roster) return
        e.isCancelled = true
        val team = active()[e.player.uniqueId] ?: return
        if (placed.remove(l)) { e.block.setType(Material.AIR, false); return }
        val victim = beds[l] ?: return
        if (victim == team) return
        val parts = beds.filterValues { it == victim }.keys
        parts.forEach { edits.putIfAbsent(it, it.block.state) }
        parts.forEach { it.block.setType(Material.AIR, false); beds.remove(it) }
        say("$victim 침대 파괴! (${e.player.name})")
    }

    @EventHandler fun interact(e: PlayerInteractEvent) {
        if (e.player.uniqueId in roster && e.action == Action.RIGHT_CLICK_BLOCK &&
            e.clickedBlock?.type?.isInteractable == true) e.isCancelled = true
    }
    @EventHandler fun drop(e: PlayerDropItemEvent) { if (e.player.uniqueId in roster) e.isCancelled = true }
    @EventHandler fun pickup(e: EntityPickupItemEvent) {
        if (e.entity.uniqueId in roster || e.item in drops)
            e.isCancelled = !playing || e.entity.uniqueId !in active() || e.item !in drops
    }
    @EventHandler fun drag(e: InventoryDragEvent) { if (e.whoClicked.uniqueId in roster) e.isCancelled = true }
    @EventHandler fun click(e: InventoryClickEvent) {
        val p = e.whoClicked as? Player ?: return
        if (p.uniqueId !in roster) return
        if (e.view.topInventory != shop) {
            if (e.view.type != InventoryType.CRAFTING || e.rawSlot in 0..5 || e.isShiftClick ||
                e.action.name.contains("DROP")) e.isCancelled = true
            return
        }
        e.isCancelled = true
        if (loc("${roster[p.uniqueId]}.shop")?.let { it.world == p.world && it.distanceSquared(p.location) <= 16 } != true) return
        if (!playing || e.rawSlot !in goods.indices || p.uniqueId !in active()) return
        val (type, amount, cost) = goods[e.rawSlot]
        val item = if (type == Material.WHITE_WOOL) Material.valueOf("${roster[p.uniqueId]}_WOOL") else type
        if (!p.inventory.containsAtLeast(ItemStack(cost.first), cost.second) || p.inventory.firstEmpty() < 0) {
            p.sendMessage("자원 또는 빈 칸이 부족합니다.")
            return
        }
        p.inventory.removeItem(ItemStack(cost.first, cost.second))
        p.inventory.addItem(ItemStack(item, amount))
    }
}
