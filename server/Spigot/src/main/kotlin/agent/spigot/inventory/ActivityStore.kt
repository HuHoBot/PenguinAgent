package agent.spigot.inventory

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
        val installAt:Long
    )

    private val lock=ReentrantLock()
    private var connection:Connection?=null
    private var worker:ExecutorService?=null
    private var installAt:Long=0L
    /** 最近一次启动失败原因（诊断用；生产中启动失败是静默降级）。 */
    internal var lastStartError:String?=null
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
        }
    }

    /** 玩家退出或死亡时刷新经验与称号快照（轻量，直接写）。 */
    fun recordProfile(uuid:String,name:String,expLevel:Int,expProgress:Double,title:String,suffix:String){
        val now=System.currentTimeMillis()
        async{c->
            c.prepareStatement("INSERT INTO player_stats(uuid,name,kills,deaths,exp_level,exp_progress,title,suffix,updated_at) VALUES(?,?,0,0,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,exp_level=excluded.exp_level,exp_progress=excluded.exp_progress,title=excluded.title,suffix=excluded.suffix,updated_at=excluded.updated_at")
                .use{st->st.setString(1,uuid);st.setString(2,name);st.setInt(3,expLevel);st.setDouble(4,expProgress);st.setString(5,title);st.setString(6,suffix);st.setLong(7,now);st.executeUpdate()}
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
            c.prepareStatement("SELECT kills,deaths,exp_level,exp_progress,title,suffix FROM player_stats WHERE uuid=?").use{st->st.setString(1,uuid);st.executeQuery().use{rs->
                if(rs.next()){kills=rs.getInt(1);deaths=rs.getInt(2);expLevel=rs.getInt(3);expProgress=rs.getDouble(4);title=rs.getString(5)?:"";suffix=rs.getString(6)?: ""}
            }}
            val total=days.size
            val monthDays=days.count{YearMonth.from(it)==month}
            val today=LocalDate.now()
            Snapshot(days,total,monthDays,CalendarGrid.streak(days,today),kills,deaths,expLevel,expProgress,title,suffix,installAt)
        }}catch(_:Throwable){null}
    }
}
