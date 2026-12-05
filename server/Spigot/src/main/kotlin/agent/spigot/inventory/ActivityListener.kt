package agent.spigot.inventory

import agent.render.ActivityStore

import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent

/** 记录玩家进出（= 每日签到）、经验与称号快照、累计击杀/死亡。全部轻量、绝不抛出。 */
class ActivityListener(private val store: ActivityStore) : Listener {

    /** 在线时长心跳：每 60 秒结算一次（防崩溃丢时长）。 */
    private val heartbeatTask = runCatching {
        val pl = org.bukkit.Bukkit.getPluginManager().getPlugin("HuHoBotPenguin") ?: return@runCatching null
        org.bukkit.Bukkit.getScheduler().runTaskTimer(
            pl,
            Runnable {
                for (player in org.bukkit.Bukkit.getOnlinePlayers()) {
                    runCatching { store.sessionHeartbeat(player.uniqueId.toString()) }
                }
            }, 20L * 60, 20L * 60)
    }.getOrNull()

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        val player = runCatching { event.player }.getOrNull() ?: return
        runCatching {
            val team = org.bukkit.Bukkit.getScoreboardManager()?.mainScoreboard?.getEntryTeam(player.name)
            store.recordJoin(
                uuid = player.uniqueId.toString(), name = player.name,
                expLevel = player.level, expProgress = player.exp.toDouble(),
                title = team?.prefix?.toString()?.replace('§', '&').orEmpty(),
                suffix = team?.suffix?.toString()?.replace('§', '&').orEmpty()
            )
            store.sessionBegin(player.uniqueId.toString())
            runCatching {
                // 血量上限：兼容 1.20.x(GENERIC_MAX_HEALTH) 与 1.21.2+(MAX_HEALTH) 枚举名
                val maxHealth = runCatching {
                    val key = org.bukkit.NamespacedKey.minecraft("max_health")
                    val attr = org.bukkit.Registry.ATTRIBUTE.get(key)
                    if (attr != null) player.getAttribute(attr)?.value ?: 20.0 else player.health
                }.getOrDefault(player.health)
                // 权限组：使用计分板队伍名（多数服务器将 LuckPerms 组同步到 team）
                val permGroup = org.bukkit.Bukkit.getScoreboardManager()?.mainScoreboard
                    ?.getEntryTeam(player.name)?.name.orEmpty()
                store.recordHealthAndGroup(player.uniqueId.toString(), player.health, maxHealth, permGroup)
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        val player = runCatching { event.player }.getOrNull() ?: return
        runCatching {
            val team = org.bukkit.Bukkit.getScoreboardManager()?.mainScoreboard?.getEntryTeam(player.name)
            store.recordProfile(
                uuid = player.uniqueId.toString(), name = player.name,
                expLevel = player.level, expProgress = player.exp.toDouble(),
                title = team?.prefix?.toString()?.replace('§', '&').orEmpty(),
                suffix = team?.suffix?.toString()?.replace('§', '&').orEmpty()
            )
            store.sessionEnd(player.uniqueId.toString())
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDeath(event: EntityDeathEvent) {
        val victim = event.entity as? org.bukkit.entity.Player ?: return
        val reason = runCatching { (event as? org.bukkit.event.entity.PlayerDeathEvent)?.deathMessage.orEmpty() }.getOrDefault("")
        runCatching { store.recordDeath(victim.uniqueId.toString()) }
        runCatching { store.recordDeathEvent(victim.uniqueId.toString(), reason) }
        val killer = runCatching { victim.killer }.getOrNull() ?: return
        if (killer != victim) {
            runCatching { store.recordKill(killer.uniqueId.toString()) }
            val weapon = runCatching {
                val item = killer.inventory.itemInMainHand
                val meta = item.itemMeta
                val name = if (meta?.hasDisplayName() == true)
                    meta.displayName.toString().replace(Regex("§."), "")
                else item.type.toString().lowercase().replace('_', ' ')
                "· ⚔ " + name.ifBlank { item.type.toString() }
            }.getOrNull().orEmpty()
            runCatching { store.recordKillEvent(killer.uniqueId.toString(), "击杀了 " + victim.name + " " + weapon) }
        }
    }
}
