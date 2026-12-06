package app.morphe.patches.headuck.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

internal object Constants {
    val COMPATIBILITY_HEADUCK = Compatibility(
        name = "HeaDuck Call Blocker",
        packageName = "com.headuck.headuckblocker.dev",
        apkFileType = ApkFileType.APK,
        appIconColor = 0xFFC107,
        signatures = setOf(
            // 由 HeaDuck Call Blocker 0.2.27（Uptodown dev build）APK
            // 嘅簽名證書抽出嚟嘅 SHA-256 fingerprint（androguard
            // get_certificates()，cert DER 889 bytes，subject O=Headuck）。
            // 作用：只准 patch 真正由 HeaDuck 官方簽名嘅 APK。
            "52f43634b1a568447094597567564aff677292b670b7cc703cb73e2694c37cc7"
        ),
        targets = listOf(
            AppTarget(
                version = "0.2.27",
                versionCode = 36,
                minSdk = 16
            )
        )
    )
}
