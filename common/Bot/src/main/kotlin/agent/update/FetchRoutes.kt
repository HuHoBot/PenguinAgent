package agent.update

/** 固定 GitHub 加速路由；保留 INSTANCE.candidates 形式供 Java 扩展调用。 */
object FetchRoutes {
    fun candidates(address: String): List<String> = FetchRoutesEngine.candidates(address)

    fun releaseAsset(address: String): Boolean = FetchRoutesEngine.releaseAsset(address)
}
