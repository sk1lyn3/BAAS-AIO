package moe.baas.aio.companion

/** APK-supported game clients, shared by the app and the Shizuku runtime. */
object GamePackages {
    const val CN = "com.RoamingStar.BlueArchive"
    const val BILIBILI = "com.RoamingStar.BlueArchive.bilibili"
    const val JP = "com.YostarJP.BlueArchive"
    const val GLOBAL = "com.nexon.bluearchive"
    const val GLOBAL_TEEN = "com.nexon.bluearchiveteen"
    const val GLOBAL_ONE = "com.nexon.bluearchiveone"

    val cn: Set<String> = setOf(CN, BILIBILI)
    val global: Set<String> = setOf(GLOBAL, GLOBAL_TEEN, GLOBAL_ONE)
    val all: Set<String> = cn + global + JP
}
