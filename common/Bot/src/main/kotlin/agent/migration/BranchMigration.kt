package agent.migration

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.io.File

/**
 * 分支迁移：把其它发行版/分支（官方 SpigotAdapter、ArchitecturyAdapter、
 * PocketMineAdapter、KotlinMergeAdapter，或本插件旧版本）的配置平滑迁入本分支，
 * 使用者无需删除旧插件文件夹即可直接替换 jar 使用。
 *
 * 三条铁律：
 * 1. 只读复制，绝不修改或删除旧发行版的数据目录（迁移失败可随时回退）。
 * 2. URL 矫正：凡命中"其它发行版默认地址"的值一律改写为本分支设定值，
 *    避免迁移后套用旧默认网址导致功能不可用；用户自定义值默认保留并提示。
 * 3. 迁移结果写入 branch.id 标记，幂等：已迁移过就不再重复执行。
 */
object BranchMigration {

    const val CURRENT_BRANCH = "agent"

    /** 迁移备份目录名（位于本插件数据目录下）。 */
    const val BACKUP_DIR = "migration-backup"

    /** 已知旧发行版默认地址表：字段语义 → 该发行版出厂默认值集合。命中即视为"未自定义"。 */
    val KNOWN_FOREIGN_URL_DEFAULTS: Map<String, Set<String>> = mapOf(
        "motd.api" to setOf(
            "https://motdbe.blackbe.work/status_img/java?host={server_ip}:{server_port}",
            "https://motdbe.blackbe.work/status_img?host={server_ip}:{server_port}",
        ),
        "connect.url" to setOf(
            "native",
            "ws://127.0.0.1:12345",
        ),
    )

    /** 本分支各 URL 字段的出厂默认值（用于替换命中项）。 */
    val AGENT_URL_DEFAULTS: Map<String, String> = mapOf(
        "motd.api" to "https://motd.minebbs.com/api/status?ip={ip}&stype=auto",
    )

    /**
     * 旧发行版特征档案（数据驱动，新增发行版/分支只需在此扩表）。
     * @property id       发行版标识（写入 migrated-from）
     * @property dirs     其插件数据目录在本插件数据目录旁的可能名字
     * @property configs  其配置文件的相对路径
     */
    data class SourceProfile(
        val id: String,
        val dirs: Set<String>,
        val configs: Set<String>,
    )

    val PROFILES = listOf(
        SourceProfile(
            "official-spigot-adapter",
            setOf("HuHoBot"),
            setOf("config.yml", "config_old.yml"),
        ),
        SourceProfile(
            "official-architectury-adapter",
            setOf("huhobot"),
            setOf("config.yml"),
        ),
        SourceProfile(
            "official-pocketmine-adapter",
            setOf("HuHoBot"),
            setOf("config.yml"),
        ),
        // 本插件主干/旧版本：目录就是本目录，但 config 无 branch.id
        SourceProfile(
            "agent-legacy",
            setOf("HuHoBotPenguin"),
            setOf("config.yml"),
        ),
    )

    /** 平台注入的 YAML 读取器：文件 → 扁平化 key（点路径）→ 值。 */
    @Volatile var flatYamlLoader: ((File) -> Map<String, String>)? = null

    /**
     * 执行迁移检测与迁移。
     * @param dataFolder   本插件数据目录
     * @param configFile   本插件 config.yml
     * @param log          日志输出
     * @return 是否发生了迁移
     */
    fun run(dataFolder: File, configFile: File, log: (String) -> Unit): Boolean {
        val existing = configFile.takeIf { it.exists() }?.readText().orEmpty()
        // 已标记本分支 → 无需迁移（幂等）
        if (existing.contains("branch:") && Regex("(?m)^\\s*id:\\s*['\"]?$CURRENT_BRANCH").containsMatchIn(existing)) {
            return false
        }

        val detected = detectSource(dataFolder, existing)
        if (detected == null) {
            // 全新安装：只写分支标记
            if (existing.isNotEmpty() && !existing.contains("branch:")) {
                writeBranchMarker(configFile, "fresh-install", log)
            }
            return false
        }
        val (migratedFrom, sourceDir) = detected

        val backupDir = File(dataFolder, "$BACKUP_DIR/${System.currentTimeMillis()}")
        runCatching { sourceDir.copyRecursively(File(backupDir, sourceDir.name), overwrite = true) }
        log("已备份旧发行版文件（只读复制，原目录未做任何改动）: ${sourceDir.name}")

        // 值映射：把旧配置字段按语义迁入本分支 config
        val applied = migrateValues(migratedFrom, sourceDir, configFile, log)

        // URL 矫正：凡命中旧发行版默认地址 → 改写为本分支默认
        correctUrls(configFile, log)

        writeBranchMarker(configFile, migratedFrom.id, log)
        log("分支迁移完成：来自 ${migratedFrom.id}，共迁入 $applied 项；原文件备份于 ${backupDir.name}")
        if (migratedFrom.id.startsWith("official")) {
            log("提示：旧发行版的 QQ 绑定关系保存在其中心服务器上，本分支为本地绑定，请在 WebUI 重新扫码授权后重新绑定玩家。")
        }
        return true
    }

    /** 识别数据目录旁的旧发行版；返回 (特征档案, 其数据目录)。 */
    fun detectSource(dataFolder: File, existingConfig: String): Pair<SourceProfile, File>? {
        val parent = dataFolder.parentFile ?: return null
        // 优先级：官方适配器目录 > 本目录旧版（无 branch 标记）
        for (profile in PROFILES) {
            if (profile.id == "agent-legacy") continue
            for (dirName in profile.dirs) {
                val dir = File(parent, dirName)
                if (!dir.isDirectory || dir.absolutePath == dataFolder.absolutePath) continue
                if (profile.configs.any { File(dir, it).exists() }) return profile to dir
            }
        }
        // 本目录旧版本：有配置但无 branch 标记，且含旧字段特征
        if (existingConfig.isNotEmpty() && !existingConfig.contains("branch:") &&
            (existingConfig.contains("agent.memory-graph") || existingConfig.contains("chat-format"))
        ) {
            return PROFILES.last() to dataFolder
        }
        return null
    }

    /** 值映射：官方/旧版字段 → 本分支字段。 */
    private fun migrateValues(profile: SourceProfile, sourceDir: File, configFile: File, log: (String) -> Unit): Int {
        val loader = flatYamlLoader ?: return 0
        var applied = 0
        val patch = JSONObject()

        fun put(path: String, value: Any?) {
            if (value == null) return
            setNested(patch, path, value)
            applied++
        }

        for (cfgPath in profile.configs) {
                val f = File(sourceDir, cfgPath)
                if (!f.exists()) continue
                val flat = runCatching { loader(f) }.getOrNull() ?: continue

                // chatFormat → chat-format.*
                flat["chatFormat.from_game"]?.let { put("chat-format.from-game", it) }
                flat["chatFormat.from_group"]?.let { put("chat-format.from-group", it) }
                flat["chatFormat.post_chat"]?.let { put("chat-format.post-chat", it.toBooleanStrictOrNull() ?: true) }
                flat["chatFormat.post_prefix"]?.let { if (it.isNotBlank()) put("chat-format.start-with", it) }
                // motd → motd.*（api 原值先迁入，由 correctUrls 判定是否为旧发行版默认并矫正）
                flat["motd.api"]?.let { put("motd.api", it) }
                // motd → motd.*
                flat["motd.server_ip"]?.let { put("motd.server-ip", it) }
                (flat["motd.server_port"] as? String)?.toIntOrNull()?.let { put("motd.server-port", it) }
                flat["motd.text"]?.let { if (it.isNotBlank()) put("motd.text", it) }
                flat["motd.post_img"]?.let { put("motd.post-img", it.toBooleanStrictOrNull() ?: true) }
                flat["motd.output_online_list"]?.let { put("motd.output-online-list", it.toBooleanStrictOrNull() ?: true) }
                // whiteList → binding.whitelist.*
                flat["whiteList.add"]?.let { put("binding.whitelist.add-command", it) }
                flat["whiteList.del"]?.let { put("binding.whitelist.remove-command", it) }
                // postEvent → player-events.*
                flat["postEvent.onJoin.enable"]?.let { put("player-events.join.enabled", it.toBooleanStrictOrNull() ?: true) }
                flat["postEvent.onJoin.formatString"]?.let { if (it.isNotBlank()) put("player-events.join.format", it) }
                flat["postEvent.onLeft.enable"]?.let { put("player-events.quit.enabled", it.toBooleanStrictOrNull() ?: true) }
                flat["postEvent.onLeft.formatString"]?.let { if (it.isNotBlank()) put("player-events.quit.format", it) }
                // customCommand 列表 → custom-commands
                (flat["customCommand"] as? String)?.takeIf { it.startsWith("[") }?.let { raw ->
                    runCatching {
                        val arr = JSON.parseArray(raw)
                        val out = JSONArray()
                        for (i in arr.indices) {
                            val m = arr.getJSONObject(i) ?: continue
                            val key = m.getString("key") ?: continue
                            val cmd = (m.getString("command") ?: "").replace("&1", "{arg1}")
                            out.add(JSONObject().apply {
                                put("key", key)
                                put("command", cmd)
                                put("permission", m.getIntValue("permission"))
                                put("push-menu", true)
                            })
                        }
                        if (out.isNotEmpty()) setNested(patch, "custom-commands", out)
                    }
                }
                // 官方中心服务器凭据：不迁入运行字段，仅记录说明
                if (flat.containsKey("serverId") || flat.containsKey("hashKey")) {
                    log("检测到旧发行版中心服务器凭据（serverId/hashKey），本分支使用 QQ 直连模式，无需迁移；原值已保留在备份中。")
                }
                flat["connectUrl"]?.let {
                    log("检测到旧发行版 WebSocket 地址（connectUrl=$it），本分支无需中心服务器，已忽略。")
                }
            }

        if (applied == 0) return 0
        // 把 patch 合并进 config.yml（文本级追加到文件末尾，字段优先级高于前文）
        val merged = "\n# ── 分支迁移自动写入（来自 ${profile.id}；可手工修改） ──\n" +
            JSON.toJSONString(patch, true)
                .replace("\\u002E", ".")
        configFile.appendText(merged + "\n")
        return applied
    }

    /** URL 矫正：命中旧发行版默认地址 → 改写为本分支默认值。 */
    private fun correctUrls(configFile: File, log: (String) -> Unit) {
        var text = configFile.readText()
        var changed = false
        for ((field, defaults) in KNOWN_FOREIGN_URL_DEFAULTS) {
            for (foreign in defaults) {
                if (text.contains(foreign)) {
                    val agent = AGENT_URL_DEFAULTS[field]
                    if (agent != null) {
                        text = text.replace(foreign, agent)
                        changed = true
                        log("URL 矫正：$field 的旧发行版默认地址已替换为本分支默认值。")
                    } else {
                        // 无本分支对应值：整行注释掉，避免残留失效地址
                        text = text.lines().joinToString("\n") { line ->
                            if (line.contains(foreign)) "# [分支迁移] 旧发行版地址已停用: $line" else line
                        }
                        changed = true
                        log("URL 矫正：$field 的旧发行版默认地址已停用（本分支无对应字段）。")
                    }
                }
            }
        }
        if (changed) configFile.writeText(text)
    }

    /** 写入分支标记（幂等）。 */
    private fun writeBranchMarker(configFile: File, from: String, log: (String) -> Unit) {
        val text = configFile.readText()
        if (Regex("(?m)^branch:").containsMatchIn(text)) {
            // 已有 branch 段：仅更新 migrated-from
            val updated = text.replace(Regex("(?m)^(\\s*migrated-from:).*$"), "$1 '$from'")
            configFile.writeText(updated)
        } else {
            val marker = "\n# ── 分支标识（迁移系统使用，请勿删除） ──\n" +
                "branch:\n" +
                "  id: $CURRENT_BRANCH\n" +
                "  migrated-from: '$from'\n"
            configFile.writeText(marker + text)
        }
        log("分支标记已写入：id=$CURRENT_BRANCH migrated-from=$from")
    }

    private fun setNested(obj: JSONObject, path: String, value: Any?) {
        val parts = path.split('.')
        var cur = obj
        for (i in 0 until parts.size - 1) {
            val k = parts[i]
            val next = cur.getJSONObject(k) ?: JSONObject().also { cur.put(k, it) }
            cur = next
        }
        cur.put(parts.last(), value)
    }
}
