package agent.render

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 玩家活跃数据存储（在线日历 / 打卡 / 累计击杀死亡）。
 *
 * 设计：
 * - 独立单连接 SQLite（WAL），全部写入走单线程执行器，绝不阻塞主线程；
 * - 所有异常都在内部消化：存储损坏只影响统计展示，不影响游戏与机器人运行；
 * - 「签到」= 玩家当天进入过服务器（每天一次，重复进出只记一次）；
 * - installAt 记录插件首次启用统计的时间，用于“自安装以来”口径。
 */
class ActivityStore(private val file: File) {
    data class RecentEvent(val ts:Long, val kind:String, val detail:String)

    data class Snapshot(
        val signedDays:Set<LocalDate>,
        val totalDays:Int,
        val monthDays:Int,
        val streakDays:Int,
        val kills:Int,
        val deaths:Int,
        val expLevel:Int,
        val expProgress:Double,
        val title:String,
        val suffix:String,
        val installAt:Long,
        val health:Double = 20.0,
        val maxHealth:Double = 20.0,
        val permGroup:String = "",
        val firstSeen:Long = 0,
        val topWeapon:String? = null,
        val playtimeTotalSec:Long = 0,
        val playtimeTodaySec:Long = 0,
        val playtimeWeekSec:Long = 0,
        val recentEvents:List<RecentEvent> = emptyList()
    )

    private val lock=ReentrantLock()
    private var connection:Connection?=null
    private var worker:ExecutorService?=null
    private var installAt:Long=0L
    /** 最近一次启动失败原因（诊断用；生产中启动失败是静默降级）。 */
    var lastStartError:String?=null
        private set

    @Synchronized fun start(){
        if(connection!=null)return
        try{
            file.parentFile?.mkdirs()
            try{Class.forName("org.sqlite.JDBC")}catch(_:Throwable){}
            val conn=DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
            conn.autoCommit=true
            conn.createStatement().use{st->
                st.execute("PRAGMA journal_mode=WAL");st.execute("PRAGMA synchronous=NORMAL");st.execute("PRAGMA busy_timeout=5000")
                st.execute("CREATE TABLE IF NOT EXISTS player_days(uuid TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(uuid,day))")
                st.execute("CREATE TABLE IF NOT EXISTS player_stats(uuid TEXT PRIMARY KEY, name TEXT DEFAULT '', kills INTEGER NOT NULL DEFAULT 0, deaths INTEGER NOT NULL DEFAULT 0, exp_level INTEGER NOT NULL DEFAULT 0, exp_progress REAL NOT NULL DEFAULT 0, title TEXT DEFAULT '', suffix TEXT DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0)")
                st.execute("CREATE TABLE IF NOT EXISTS activity_meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
                st.execute("CREATE TABLE IF NOT EXISTS player_playtime(uuid TEXT NOT NULL, day TEXT NOT NULL, seconds INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(uuid,day))")
                for(col in listOf("ALTER TABLE player_stats ADD COLUMN health REAL NOT NULL DEFAULT 20",
                    "ALTER TABLE player_stats ADD COLUMN max_health REAL NOT NULL DEFAULT 20",
                    "ALTER TABLE player_stats ADD COLUMN perm_group TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE player_stats ADD COLUMN first_seen INTEGER NOT NULL DEFAULT 0")){runCatching{st.execute(col)}}
                st.execute("CREATE TABLE IF NOT EXISTS kill_events(id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL, ts INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '')")
                st.execute("CREATE INDEX IF NOT EXISTS idx_kill_events_uuid ON kill_events(uuid, id DESC)")
                st.execute("INSERT OR IGNORE INTO activity_meta(k,v) VALUES('install_at', '"+System.currentTimeMillis()+"')")
            }
            installAt=conn.createStatement().use{st->
                st.executeQuery("SELECT v FROM activity_meta WHERE k='install_at'").use{rs->if(rs.next())rs.getString(1)?.toLongOrNull()?:0L else 0L}
            }
            connection=conn
            worker=Executors.newSingleThreadExecutor{r->Thread(r,"Agent-Activity").apply{isDaemon=true}}
        }catch(e:Throwable){lastStartError=e.stackTraceToString().take(1600);runCatching{connection?.close()};connection=null}
    }

    @Synchronized fun stop(){
        worker?.let{w->w.shutdown();runCatching{w.awaitTermination(3,java.util.concurrent.TimeUnit.SECONDS)}}
        worker=null
        runCatching{connection?.close()}
        connection=null
    }

    private fun conn():Connection?=connection
    private fun async(task:(Connection)->Unit){val w=worker?:return;val c=conn()?:return;w.execute{runCatching{lock.withLock{task(c)}}}}

    /** 玩家进入服务器：当天首次进入记为一次签到，并刷新名字与经验快照。 */
    fun recordJoin(uuid:String,name:String,expLevel:Int,expProgress:Double,title:String,suffix:String){
        val today=LocalDate.now().toString()
        val now=System.currentTimeMillis()
        async{c->
            c.prepareStatement("INSERT OR IGNORE INTO player_days(uuid,day) VALUES(?,?)").use{st->st.setString(1,uuid);st.setString(2,today);st.executeUpdate()}
            // 9 列 = uuid,name,0,0 + 7 个参数位；ON CONFLICT 只更新资料列，保留累计击杀/死亡。
            c.prepareStatement("INSERT INTO player_stats(uuid,name,kills,deaths,exp_level,exp_progress,title,suffix,updated_at) VALUES(?,?,0,0,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,exp_level=excluded.exp_level,exp_progress=excluded.exp_progress,title=excluded.title,suffix=excluded.suffix,updated_at=excluded.updated_at")
                .use{st->st.setString(1,uuid);st.setString(2,name);st.setInt(3,expLevel);st.setDouble(4,expProgress);st.setString(5,title);st.setString(6,suffix);st.setLong(7,now);st.executeUpdate()}
            // 首次进服时间：仅当为空时固化（首次加入时刻）
            c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0").use{st->
                st.setLong(1,now);st.setString(2,uuid);st.executeUpdate()}
        }
    }

    /** 玩家退出或死亡时刷新经验与称号快照（轻量，直接写）。 */
    fun recordProfile(uuid:String,name:String,expLevel:Int,expProgress:Double,title:String,suffix:String){
        val now=System.currentTimeMillis()
        async{c->
            c.prepareStatement("INSERT INTO player_stats(uuid,name,kills,deaths,exp_level,exp_progress,title,suffix,updated_at) VALUES(?,?,0,0,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,exp_level=excluded.exp_level,exp_progress=excluded.exp_progress,title=excluded.title,suffix=excluded.suffix,updated_at=excluded.updated_at")
                .use{st->st.setString(1,uuid);st.setString(2,name);st.setInt(3,expLevel);st.setDouble(4,expProgress);st.setString(5,title);st.setString(6,suffix);st.setLong(7,now);st.executeUpdate()}
            // 首次进服时间：仅当为空时固化（首次加入时刻）
            c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0").use{st->
                st.setLong(1,now);st.setString(2,uuid);st.executeUpdate()}
        }
    }

    fun recordKill(killerUuid:String){async{c->c.prepareStatement("INSERT INTO player_stats(uuid,name,kills,deaths,updated_at) VALUES(?,?,1,0,?) ON CONFLICT(uuid) DO UPDATE SET kills=kills+1,updated_at=excluded.updated_at").use{st->st.setString(1,killerUuid);st.setString(2,"");st.setLong(3,System.currentTimeMillis());st.executeUpdate()}}}
    fun recordDeath(victimUuid:String){async{c->c.prepareStatement("INSERT INTO player_stats(uuid,name,kills,deaths,updated_at) VALUES(?,?,0,1,?) ON CONFLICT(uuid) DO UPDATE SET deaths=deaths+1,updated_at=excluded.updated_at").use{st->st.setString(1,victimUuid);st.setString(2,"");st.setLong(3,System.currentTimeMillis());st.executeUpdate()}}}

    /** 读取某玩家快照：本月打卡日、累计天数、连击等；存储不可用时返回 null（卡片降级显示）。 */
    fun snapshot(uuid:String):Snapshot?{
        val c=conn()?:return null
        return try{lock.withLock{
            val month=YearMonth.now()
            val monthStart=month.atDay(1).toString()
            val monthEnd=month.atEndOfMonth().toString()
            val days=LinkedHashSet<LocalDate>()
            c.prepareStatement("SELECT day FROM player_days WHERE uuid=?").use{st->st.setString(1,uuid);st.executeQuery().use{rs->while(rs.next()){val d=runCatching{LocalDate.parse(rs.getString(1))}.getOrNull();if(d!=null)days.add(d)}}}
            var kills=0;var deaths=0;var expLevel=0;var expProgress=0.0;var title="";var suffix=""
            var health=20.0;var maxHealth=20.0;var permGroup="";var firstSeen=0L
            c.prepareStatement("SELECT kills,deaths,exp_level,exp_progress,title,suffix FROM player_stats WHERE uuid=?").use{st->st.setString(1,uuid);st.executeQuery().use{rs->
                if(rs.next()){kills=rs.getInt(1);deaths=rs.getInt(2);expLevel=rs.getInt(3);expProgress=rs.getDouble(4);title=rs.getString(5)?:"";suffix=rs.getString(6)?: ""}
            }}
            val total=days.size
            val monthDays=days.count{YearMonth.from(it)==month}
            val today=LocalDate.now()
            val pt=playtimeSnapshot(uuid)
            val events=recentEvents(uuid,6)
            val topWeapon=topWeapon(uuid)
            Snapshot(days,total,monthDays,CalendarGrid.streak(days,today),kills,deaths,expLevel,expProgress,title,suffix,installAt,health,maxHealth,permGroup,firstSeen,topWeapon,pt.first,pt.second,pt.third,events)
        }}catch(_:Throwable){null}
    }
    /* ── 玩家信息卡片扩展：在线时长 / 击杀事件历史 / 名称反查 ── */

    /** 在线会话开始时间（内存，崩溃丢失上限=心跳间隔）。 */
    private val sessionStarts = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun sessionBegin(uuid: String) { sessionStarts[uuid] = System.currentTimeMillis() }

    /** 会话结束：结算本次在线秒数到当日累计。 */
    fun sessionEnd(uuid: String) {
        val start = sessionStarts.remove(uuid) ?: return
        flushPlaytime(uuid, (System.currentTimeMillis() - start) / 1000)
    }

    /** 在线心跳：周期结算（防崩溃丢时长）。 */
    fun sessionHeartbeat(uuid: String) {
        val start = sessionStarts[uuid] ?: return
        val now = System.currentTimeMillis()
        val elapsed = (now - start) / 1000
        if (elapsed >= 60) {
            sessionStarts[uuid] = now
            flushPlaytime(uuid, elapsed)
        }
    }

    fun flushPlaytime(uuid: String, seconds: Long) {
        if (seconds <= 0) return
        val day = java.time.LocalDate.now().toString()
        async { c ->
            c.prepareStatement("INSERT INTO player_playtime(uuid,day,seconds) VALUES(?,?,?) ON CONFLICT(uuid,day) DO UPDATE SET seconds=seconds+?").use { st ->
                st.setString(1, uuid); st.setString(2, day); st.setLong(3, seconds); st.setLong(4, seconds)
                st.executeUpdate()
            }
        }
    }

    /** 记录一次击杀事件（含被击杀者描述）。 */
    fun recordKillEvent(killerUuid: String, detail: String) {
        recordEvent(killerUuid, "kill", detail)
    }

    /** 记录一次死亡事件（含死亡原因）。 */
    fun recordDeathEvent(victimUuid: String, detail: String) {
        recordEvent(victimUuid, "death", detail)
    }

    private fun recordEvent(uuid: String, kind: String, detail: String) {
        async { c ->
            c.prepareStatement("INSERT INTO kill_events(uuid,ts,kind,detail) VALUES(?,?,?,?)").use { st ->
                st.setString(1, uuid); st.setLong(2, System.currentTimeMillis())
                st.setString(3, kind); st.setString(4, detail.take(160))
                st.executeUpdate()
            }
            // 每人只保留最近 50 条
            c.prepareStatement("DELETE FROM kill_events WHERE uuid=? AND id NOT IN (SELECT id FROM kill_events WHERE uuid=? ORDER BY id DESC LIMIT 50)").use { st ->
                st.setString(1, uuid); st.setString(2, uuid); st.executeUpdate()
            }
        }
    }

    /** 按玩家名反查 uuid（player_stats 中的最近名称）。 */
    fun findUuidByName(name: String): String? {
        val c = conn() ?: return null
        return try { lock.withLock {
            c.prepareStatement("SELECT uuid FROM player_stats WHERE name=? ORDER BY updated_at DESC LIMIT 1").use { st ->
                st.setString(1, name); st.executeQuery().use { rs ->
                    if (rs.next()) rs.getString(1) else null
                }
            }
        }} catch(_:Throwable){ null }
    }

    /** 在线时长聚合：累计 / 今日 / 本周（周一起算），单位秒。 */
    fun playtimeSnapshot(uuid: String): Triple<Long, Long, Long> {
        val c = conn() ?: return Triple(0, 0, 0)
        return try { lock.withLock {
            val today = java.time.LocalDate.now()
            val weekStart = today.with(java.time.DayOfWeek.MONDAY).toString()
            var total = 0L; var todaySec = 0L; var week = 0L
            c.prepareStatement("SELECT day,seconds FROM player_playtime WHERE uuid=?").use { st ->
                st.setString(1, uuid); st.executeQuery().use { rs ->
                    while (rs.next()) {
                        val d = runCatching { java.time.LocalDate.parse(rs.getString(1)) }.getOrNull() ?: continue
                        val sec = rs.getLong(2)
                        total += sec
                        if (d == today) todaySec += sec
                        if (!d.isBefore(java.time.LocalDate.parse(weekStart))) week += sec
                    }
                }
            }
            Triple(total, todaySec, week)
        }} catch(_:Throwable){ Triple(0, 0, 0) }
    }

    /** 最近击杀/死亡事件（时间正序返回最近 limit 条）。 */
    fun recentEvents(uuid: String, limit: Int = 6): List<RecentEvent> {
        val c = conn() ?: return emptyList()
        return try { lock.withLock {
            val out = mutableListOf<RecentEvent>()
            c.prepareStatement("SELECT ts,kind,detail FROM kill_events WHERE uuid=? ORDER BY id DESC LIMIT ?").use { st ->
                st.setString(1, uuid); st.setInt(2, limit); st.executeQuery().use { rs ->
                    while (rs.next()) out.add(RecentEvent(rs.getLong(1), rs.getString(2) ?: "", rs.getString(3) ?: ""))
                }
            }
            out
        }} catch(_:Throwable){ emptyList() }
    }

    /** 记录血量快照与权限组（玩家信息卡片数据源；首次进服时间在首次写入时固化）。 */
    fun recordHealthAndGroup(uuid:String, health:Double, maxHealth:Double, permGroup:String){
        async{c->
            // first_seen：仅当字段为空（0）时写入
            c.prepareStatement("UPDATE player_stats SET health=?,max_health=?,perm_group=? WHERE uuid=?").use{st->
                st.setDouble(1,health);st.setDouble(2,maxHealth);st.setString(3,permGroup);st.setString(4,uuid);st.executeUpdate()}
            c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0").use{st->
                st.setLong(1,System.currentTimeMillis());st.setString(2,uuid);st.executeUpdate()}
        }
    }

    /** 常用武器统计：从击杀事件解析出现频率最高的武器名。 */
    fun topWeapon(uuid:String):String?{
        val c=conn()?:return null
        return try{lock.withLock{
            c.prepareStatement("SELECT detail FROM kill_events WHERE uuid=? AND kind='kill' ORDER BY id DESC LIMIT 30").use{st->
                st.setString(1,uuid);st.executeQuery().use{rs->
                    val counts=linkedMapOf<String,Int>()
                    while(rs.next()){
                        val detail=rs.getString(1)?:""
                        // detail 形如 "击杀了 X · ⚔ 武器名"
                        val weapon=detail.substringAfter("⚔").trim()
                        if(weapon.isNotEmpty())counts[weapon]=(counts[weapon]?:0)+1
                    }
                    counts.maxByOrNull{it.value}?.key
                }
            }
        }}catch(_:Throwable){null}
    }

}
