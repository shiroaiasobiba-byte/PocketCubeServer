package jp.shiroai.pocketcube

/**
 * コンソールの「＋」から選べるコマンドの一覧。
 * {p} はプレイヤー名の入る所。選んだコマンドは入力欄に入るだけで、送るのは本人。
 */
object ConsoleCommands {

    data class Cmd(val label: String, val template: String)
    data class Group(val name: String, val items: List<Cmd>)

    const val PLAYER = "{p}"

    /**
     * ゲームルールの名前。
     * Java 版: 1.21.11 から名前が変わった（keepInventory → keep_inventory など）。
     * 統合版（PowerNukkitX）: 候補は全部小文字（keepinventory など）。昼夜は doDayLightCycle なので dodaylightcycle。
     */
    private fun rule(p: Profile, old: String, new: String): String = when {
        p.type.isBedrock -> old.lowercase()
        Catalog.compare(p.mc, "1.21.11") >= 0 -> "minecraft:$new"
        else -> old
    }

    fun groups(p: Profile): List<Group> = if (p.type.isBedrock) bedrock(p) else java(p)

    /** Java 版（Forge・Fabric・Paper など） */
    private fun java(p: Profile): List<Group> = listOf(
        Group("プレイヤー", listOf(
            Cmd("参加している人を見る", "list"),
            Cmd("OP（管理者）にする", "op {p}"),
            Cmd("OP を外す", "deop {p}"),
            Cmd("キックする", "kick {p}"),
            Cmd("BAN する", "ban {p}"),
            Cmd("BAN を解く", "pardon {p}"),
            Cmd("ホワイトリストに追加", "whitelist add {p}"),
            Cmd("ホワイトリストから外す", "whitelist remove {p}"),
            Cmd("クリエイティブにする", "gamemode creative {p}"),
            Cmd("サバイバルにする", "gamemode survival {p}"),
            Cmd("スペクテイターにする", "gamemode spectator {p}"),
            Cmd("ほかの人の所へ移動させる（後ろに相手の名前）", "tp {p} "),
            Cmd("アイテムを渡す", "give {p} minecraft:diamond 1"),
            Cmd("経験値をあげる", "xp add {p} 10 levels"),
            Cmd("効果を消す", "effect clear {p}"),
        )),
        Group("時間と天気", listOf(
            Cmd("昼にする", "time set day"),
            Cmd("夜にする", "time set night"),
            Cmd("晴れにする", "weather clear"),
            Cmd("雨にする", "weather rain"),
            Cmd("雷雨にする", "weather thunder"),
        )),
        Group("ワールド", listOf(
            Cmd("難易度: ピース", "difficulty peaceful"),
            Cmd("難易度: イージー", "difficulty easy"),
            Cmd("難易度: ノーマル", "difficulty normal"),
            Cmd("難易度: ハード", "difficulty hard"),
            Cmd("落ちているアイテムを全部消す（重いとき）", "kill @e[type=item]"),
            Cmd("シード値を見る", "seed"),
        )),
        Group("ゲームルール", listOf(
            Cmd("死んでも持ち物を残す", "gamerule ${rule(p, "keepInventory", "keep_inventory")} true"),
            Cmd("昼と夜の進みを止める", "gamerule ${rule(p, "doDaylightCycle", "advance_time")} false"),
            Cmd("天気が変わらないようにする", "gamerule ${rule(p, "doWeatherCycle", "advance_weather")} false"),
            Cmd("モブが湧かないようにする", "gamerule ${rule(p, "doMobSpawning", "spawn_mobs")} false"),
            Cmd("モブにブロックを壊させない", "gamerule ${rule(p, "mobGriefing", "mob_griefing")} false"),
            Cmd("1人寝れば朝にする", "gamerule ${rule(p, "playersSleepingPercentage", "players_sleeping_percentage")} 0"),
        )),
        Group("サーバー", listOf(
            Cmd("ワールドを保存する", "save-all"),
            Cmd("全員にメッセージ", "say "),
            Cmd("TPS を測る", ServerManager.tpsCommand(p)),
            Cmd("ホワイトリストをオンにする", "whitelist on"),
            Cmd("ホワイトリストをオフにする", "whitelist off"),
            Cmd("ホワイトリストを読み直す", "whitelist reload"),
        )),
    )

    /**
     * 統合版（PowerNukkitX 3.0.8）。どれも PowerNukkitX の中のコマンドの定義を見て、引数の形を合わせてある。
     * ホワイトリストは統合版では「許可リスト」（allowlist）。whitelist でも同じように動く。
     */
    private fun bedrock(p: Profile): List<Group> = listOf(
        Group("プレイヤー", listOf(
            Cmd("参加している人を見る", "list"),
            Cmd("OP（管理者）にする", "op {p}"),
            Cmd("OP を外す", "deop {p}"),
            Cmd("キックする", "kick {p}"),
            Cmd("BAN する", "ban {p}"),
            Cmd("BAN を解く", "pardon {p}"),
            Cmd("許可リストに追加", "allowlist add {p}"),
            Cmd("許可リストから外す", "allowlist remove {p}"),
            Cmd("クリエイティブにする", "gamemode creative {p}"),
            Cmd("サバイバルにする", "gamemode survival {p}"),
            Cmd("アドベンチャーにする", "gamemode adventure {p}"),
            Cmd("スペクテイターにする", "gamemode spectator {p}"),
            Cmd("ほかの人の所へ移動させる（後ろに相手の名前）", "tp {p} "),
            Cmd("アイテムを渡す", "give {p} minecraft:diamond 1"),
            Cmd("経験値をあげる（10レベル）", "xp 10L {p}"),
            Cmd("効果を消す", "effect {p} clear"),
        )),
        Group("時間と天気", listOf(
            Cmd("昼にする", "time set day"),
            Cmd("夜にする", "time set night"),
            Cmd("晴れにする", "weather clear"),
            Cmd("雨にする", "weather rain"),
            Cmd("雷雨にする", "weather thunder"),
        )),
        Group("ワールド", listOf(
            Cmd("難易度: ピース", "difficulty peaceful"),
            Cmd("難易度: イージー", "difficulty easy"),
            Cmd("難易度: ノーマル", "difficulty normal"),
            Cmd("難易度: ハード", "difficulty hard"),
            Cmd("落ちているアイテムを全部消す（重いとき）", "kill @e[type=item]"),
            Cmd("シード値を見る", "seed"),
        )),
        Group("ゲームルール", listOf(
            Cmd("座標を画面に出す", "gamerule showcoordinates true"),
            Cmd("死んでも持ち物を残す", "gamerule ${rule(p, "keepInventory", "")} true"),
            Cmd("昼と夜の進みを止める", "gamerule ${rule(p, "doDayLightCycle", "")} false"),
            Cmd("天気が変わらないようにする", "gamerule ${rule(p, "doWeatherCycle", "")} false"),
            Cmd("モブが湧かないようにする", "gamerule ${rule(p, "doMobSpawning", "")} false"),
            Cmd("モブにブロックを壊させない", "gamerule ${rule(p, "mobGriefing", "")} false"),
            // PowerNukkitX は「寝ている人の割合 >= 値」で朝にするので、0 だと誰も寝なくても朝になる。1 にする
            Cmd("1人寝れば朝にする", "gamerule ${rule(p, "playersSleepingPercentage", "")} 1"),
        )),
        Group("サーバー", listOf(
            Cmd("ワールドを保存する", "save-all"),
            Cmd("全員にメッセージ", "say "),
            Cmd("TPS や負荷を見る", ServerManager.tpsCommand(p)),
            Cmd("許可リストをオンにする", "allowlist on"),
            Cmd("許可リストをオフにする", "allowlist off"),
            Cmd("許可リストを読み直す", "allowlist reload"),
        )),
    )
}
