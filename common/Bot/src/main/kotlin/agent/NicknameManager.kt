package agent

/** 昵称与 OpenID 的双向缓存；保留原 Kotlin object 和 Pair 返回值 ABI。 */
object NicknameManager {
    fun load() = NicknameManagerEngine.load()

    fun save() = NicknameManagerEngine.save()

    fun put(nickname: String, openId: String): Boolean = NicknameManagerEngine.put(nickname, openId)

    fun getOpenId(nickname: String): String? = NicknameManagerEngine.getOpenId(nickname)

    fun getNickname(openId: String): String? = NicknameManagerEngine.getNickname(openId)

    fun matchByPrefix(prefix: String): List<Pair<String, String>> = NicknameManagerEngine.matchByPrefix(prefix)

    fun all(): List<Pair<String, String>> = NicknameManagerEngine.all()

    fun clear() = NicknameManagerEngine.clear()

    fun size(): Int = NicknameManagerEngine.size()
}
