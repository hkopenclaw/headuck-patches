package app.morphe.patches.headuck.wangiri

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.methodCall
import app.morphe.patcher.string
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patches.headuck.shared.Constants.COMPATIBILITY_HEADUCK
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

// 每次 server 同步更新一響掛線（Wangiri）名單之後，自動將 CN（中國，+86）
// 加返入本地名單，等 +86 來電平時一律封鎖。
//
// 背景（已核實，HeaDuck Call Blocker 0.2.27）：
// - 14 個地區係寫死喺 APK 嘅預設字串 `TN,MR,LR,TD,UG,KM,NR,PG,TO,VU,CK,WS,SC,881`，
//   存喺 SharedPreferences key `app_duck_wangiri_blacklist`。
// - 用戶唔可以喺 app 入面自己加地區（MultiSelectWangiriActivity 淨係得
//   checkbox，冇加地區入口）；新地區只可以由開發者經 server JSON 推送。
// - Server JSON 有 Ed25519 簽名（UpdateService.v），但簽名驗證係喺下載完、
//   parse 之前做；呢個 patch 係喺 parse 完、寫入本地 SharedPreferences
//   之後先加 CN，完全唔掂個已簽名 payload，所以驗證照樣通過。
// - 最終攔截唔係直接對住 XML 檔比對：BlockService 開嗰陣／設定改嗰陣，
//   `E0/f.A()` 將有效名單 `app_filter_wangiri_blacklist` 載入 in-memory
//   HashSet（`E0/f.Z`），來電嗰陣對住呢個 HashSet 比對。
//
// 做法（hook `UserDbService.r`，即係負責將 server 送嚟嘅每個 key/value
// 寫入本地嗰個 method）：
// 1. 加一個 static helper `morpheAppendCN()`（UserDbService 入面），
//    每次 sync 完都做以下三樣（全部 idempotent，加之前先 check 有冇 CN）：
//    a. `app_duck_wangiri_blacklist`（master list，等 CN 出現喺選擇頁，
//       變 15 個地區）：冇 CN 就加 `,CN`（空字串就直接設做 `CN`）。
//    b. `multi_filter_wangiri_whitelist`（用戶揀咗嘅地區）：如果係 `ALL`
//       就 skip（ALL 已經包晒所有地區）；否則冇 CN 就加 `,CN`。
//    c. `app_filter_wangiri_blacklist`（真正攔截用嘅有效名單）：冇 CN 就加 `,CN`。
//    之後將 `F0/v.w`／`F0/v.x` 設做 null 再 call `F0/v.j()` 重新載入，
//    等選擇頁即刻見到 CN（`F0/v.j()` 淨係喺 `w` 係 null 嗰陣先會重載）。
//    `E0/f.Z` 嗰邊會經 SharedPreferences change listener
//   （`N/d.onChange` → `E0/f.A()`）自動重載。
// 2. 喺 `UserDbService.r` 嘅 index 131（`F0/v.j()` 之後、check 新地區
//    數目之前）加一個 call 去 `morpheAppendCN()`。用 `invoke-static {}`
//   （無參數），唔掂 `r` 任何 register。
//
// 用戶要嘅預設狀態（2026-12-06 18:01）：平時一律封鎖 +86，只有真係有
// 需要接聽 +86 電話嗰陣先手動 untick。所以 patch 每次 sync 都會將 CN
// 加返去 whitelist／有效名單（tick 返）；untick 係臨時手動 override，
// 維持到下一次 server sync，下次 sync 會自動 tick 返 CN，恢復封鎖。
//
// Fingerprint 唯一性已核實（androguard 掃全 app）：
// - `UserDbService.r(String, String)` 係全 app 唯一一個叫 `r` 嘅 method；
// - const-string `wangiri_blacklist` 全 app 淨係喺呢個 method 出現
//   （`dx.get_strings()` xref 證實，1 個 method）；
// - `F0/a.a(String)` 喺 [121]。
// v1.0.0 用 `methodCall("LF0/v;->j()V")` 做第二個 filter，Build Modules #75
// 報 `Failed to match the fingerprint`。`F0/v.j()` 係無參數 method，
// 而同一個 class `F0/v` 入面仲有一個同名 field `j`（int[]），
// 懷疑 Morphe 嘅 methodCall matcher 喺呢個情況下認唔到（無參數／field
// 同名歧義）。v1.0.1 改用 const-string `wangiri_blacklist` 做 filter，
// 避開 `F0/v.j()`，唯一性一樣有保證。
private object UserDbServiceRFingerprint : Fingerprint(
    definingClass = "Lcom/headuck/headuckblocker/service/UserDbService;",
    name = "r",
    returnType = "V",
    parameters = listOf("Ljava/lang/String;", "Ljava/lang/String;"),
    filters = listOf(
        string("wangiri_blacklist"),
        methodCall("LF0/a;->a(Ljava/lang/String;)V"),
    )
)

// 加一個 public static helper method：`morpheAppendCN()V`（無參數）。
// 用 `MutableMethodImplementation(4)`（v0–v2 實際用，v3 後備）。
// （加 method 嘅寫法抄 ViuTV patch 嘅 morpheUpdatePipParams。）
private fun addMorpheAppendCNMethod() {
    mutableClassDefBy("Lcom/headuck/headuckblocker/service/UserDbService;").methods.add(
        ImmutableMethod(
            "Lcom/headuck/headuckblocker/service/UserDbService;",
            "morpheAppendCN",
            listOf(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            MutableMethodImplementation(4),
        ).toMutable().apply {
            addInstructionsWithLabels(
                0,
                """
                    const-string v0, "app_duck_wangiri_blacklist"
                    const-string v1, ""
                    invoke-static {v0, v1}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v0
                    const-string v1, "CN"
                    invoke-virtual {v0, v1}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
                    move-result v1
                    if-nez v1, :m_done
                    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
                    move-result v1
                    if-eqz v1, :m_append
                    const-string v0, "CN"
                    goto :m_save
                    :m_append
                    new-instance v1, Ljava/lang/StringBuilder;
                    invoke-direct {v1, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                    const-string v2, ",CN"
                    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                    move-result-object v0
                    :m_save
                    const-string v1, "app_duck_wangiri_blacklist"
                    invoke-static {v1, v0}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :m_done
                    nop
                    const-string v0, "multi_filter_wangiri_whitelist"
                    const-string v1, ""
                    invoke-static {v0, v1}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v0
                    const-string v1, "ALL"
                    invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                    move-result v1
                    if-nez v1, :w_done
                    const-string v1, "CN"
                    invoke-virtual {v0, v1}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
                    move-result v1
                    if-nez v1, :w_done
                    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
                    move-result v1
                    if-eqz v1, :w_append
                    const-string v0, "CN"
                    goto :w_save
                    :w_append
                    new-instance v1, Ljava/lang/StringBuilder;
                    invoke-direct {v1, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                    const-string v2, ",CN"
                    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                    move-result-object v0
                    :w_save
                    const-string v1, "multi_filter_wangiri_whitelist"
                    invoke-static {v1, v0}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :w_done
                    nop
                    const-string v0, "app_filter_wangiri_blacklist"
                    const-string v1, ""
                    invoke-static {v0, v1}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v0
                    const-string v1, "CN"
                    invoke-virtual {v0, v1}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
                    move-result v1
                    if-nez v1, :e_done
                    invoke-virtual {v0}, Ljava/lang/String;->isEmpty()Z
                    move-result v1
                    if-eqz v1, :e_append
                    const-string v0, "CN"
                    goto :e_save
                    :e_append
                    new-instance v1, Ljava/lang/StringBuilder;
                    invoke-direct {v1, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                    const-string v2, ",CN"
                    invoke-virtual {v1, v2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v1}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                    move-result-object v0
                    :e_save
                    const-string v1, "app_filter_wangiri_blacklist"
                    invoke-static {v1, v0}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :e_done
                    nop
                    const/4 v0, 0x0
                    sput-object v0, LF0/v;->w:Ljava/util/ArrayList;
                    sput-object v0, LF0/v;->x:Ljava/util/HashMap;
                    invoke-static {}, LF0/v;->j()V
                    return-void
                """
            )
        }
    )
}

// v1.0.2 加：開 app 嗰陣都加 CN（唔淨係等 server sync）。
// v1.0.0／v1.0.1 淨係 hook `UserDbService.r`，即係 server 推送
// `wangiri_blacklist` 嗰陣先加 CN。但 server 唔係每次 update check
// 都會送 `wangiri_blacklist`（淨係個 list 有變嗰陣先送），所以裝完
// module、reboot、開 app 之後，XML 入面都可能仲未有 CN——
// 實機測試 v1.0.1 就係咁（2026-12-06 19:50 用戶回報）。
// 呢個 hook 喺 `LaunchActivity.onCreate` 尾（`return-void` 之前）
// call 一次 `morpheAppendCN()`，等開 app 就即刻加 CN，唔使等 sync。
// `morpheAppendCN()` 本身係 idempotent，開幾多次 app 都唔會重複加。
// `LaunchActivity` 係開 app 嗰陣行嘅 launcher activity，
// `onCreate` 入面已經做完 preference 初始化（`F0/p.a()`），
// 所以呢個時候加 CN 唔會俾初始化洗走。
// Fingerprint：const-string `Initialize preferences` 全 app 淨係喺
// 呢個 method 出現（androguard `dx.get_strings()` xref 證實，1 個 method）。
private object LaunchActivityOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/headuck/headuckblocker/view/LaunchActivity;",
    name = "onCreate",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
    filters = listOf(
        string("Initialize preferences"),
    )
)

val appendCNToWangiriListPatch = bytecodePatch(
    name = "Auto-append CN to Wangiri blacklist",
    description = "Appends CN (China, +86) to the Wangiri region blacklist " +
        "after every server update, so +86 calls stay blocked by default.",
) {
    compatibleWith(COMPATIBILITY_HEADUCK)

    execute {
        // 先加 helper method，再喺 UserDbService.r 加 call 去佢。
        addMorpheAppendCNMethod()

        UserDbServiceRFingerprint.method.apply {
            // 插入點：index 131，`F0/v.j()`（[130]，重載 master list 快取）
            // 之後、check 新地區數目（[131] `ArrayList.size()`）之前。
            // [131] 淨係由 [130] fall-through 入嚟，唔係任何 branch 嘅
            // target，所以插入喺呢度一定會行到。Hook 係一個無參數嘅
            // invoke-static，唔掂 r 任何 register（r 用 15 個 register，
            // v12 = this、v13 = key、v14 = value，全部唔郁）。
            addInstructions(
                131,
                """
                    invoke-static {}, Lcom/headuck/headuckblocker/service/UserDbService;->morpheAppendCN()V
                """,
            )
        }

        // v1.0.2：開 app 嗰陣都加一次 CN，唔淨係等 server sync。
        // 插入點：`LaunchActivity.onCreate` 嘅 `return-void` 之前
        // （index 191，全 method 唯一一個 return）。無參數 invoke-static，
        // 唔掂 onCreate 任何 register（onCreate 用 10 個 register，
        // v8 = this、v9 = Bundle，全部唔郁；插入之後即刻 return）。
        LaunchActivityOnCreateFingerprint.method.apply {
            addInstructions(
                191,
                """
                    invoke-static {}, Lcom/headuck/headuckblocker/service/UserDbService;->morpheAppendCN()V
                """,
            )
        }
    }
}
