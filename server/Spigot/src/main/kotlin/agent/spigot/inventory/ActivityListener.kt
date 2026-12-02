package agent.spigot.inventory

import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent

/** 记录玩家进出（= 每日签到）、经验与称号快照、累计击杀/死亡。全部轻量、绝不抛出。 */
class ActivityListener(private val store: ActivityStore) : Listener {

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
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onDeath(event: EntityDeathEvent) {
        val victim = event.entity as? org.bukkit.entity.Player ?: return
        runCatching { store.recordDeath(victim.uniqueId.toString()) }
        val killer = runCatching { victim.killer }.getOrNull() ?: return
        if (killer != victim) runCatching { store.recordKill(killer.uniqueId.toString()) }
    }
}
