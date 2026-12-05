package agent.remote

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject

/** Filter before serialisation: an untrusted receiving service must never see denied fields. */
object RemoteSync {
    fun select(raw: JSONObject,permissions: Set<String>): JSONObject = JSONObject().apply {
        fun number(key: String){val n=raw[key] as? Number;if(n!=null&&n.toDouble().isFinite())put(key,n)}
        if("status.sync" in permissions)listOf("online","max","uptime").forEach(::number)
        if("performance.sync" in permissions)listOf("tps","mspt","memoryUsed","memoryMax").forEach(::number)
        if("players.sync" in permissions){
            val players=JSON.toJSON(raw["players"]) as? JSONArray
            put("players",players?.take(200)?.map {it.toString().take(80)}.orEmpty())
        }
        if("chat.sync" in permissions){
            val messages=JSON.toJSON(raw["chat"]) as? JSONArray
            put("chat",messages?.take(50)?.map {entry ->
                (if(entry is JSONObject)entry.getString("name").orEmpty()+": "+entry.getString("message").orEmpty() else entry.toString()).take(500)
            }.orEmpty())
        }
    }
}
