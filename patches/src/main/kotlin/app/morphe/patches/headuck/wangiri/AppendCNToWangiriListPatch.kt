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
// 1. 加一個 static helper `morpheAppendRegions()`（UserDbService 入面），
//    每次 sync 完都做以下兩樣（全部 idempotent，加之前先 check 有冇）：
//    a. `app_duck_wangiri_blacklist`（master list，等地區出現喺選擇頁）：
//       每個地區冇就加 `,XX`（空字串就直接設做 `XX`）。
//    b. `app_filter_wangiri_blacklist`（真正攔截用嘅有效名單）：
//       每個地區冇就加 `,XX`。
//    地區清單嚟自 SharedPreferences key `morphe_wangiri_region`
//    （逗號分隔，預設 `CN`；用戶改 XML 入面呢個 key 就加到地區，唔使 rebuild）。
//    之後將 `F0/v.w`／`F0/v.x` 設做 null 再 call `F0/v.j()` 重新載入，
//    等選擇頁即刻見到新地區（`F0/v.j()` 淨係喺 `w` 係 null 嗰陣先會重載）。
//    `E0/f.Z` 嗰邊會經 SharedPreferences change listener
//   （`N/d.onChange` → `E0/f.A()`）自動重載。
// 2. 喺 `UserDbService.r` 嘅 index 131（`F0/v.j()` 之後、check 新地區
//    數目之前）加一個 call 去 `morpheAppendRegions()`。用 `invoke-static {}`
//   （無參數），唔掂 `r` 任何 register。
//
// 用戶要嘅預設狀態（2026-12-06 18:01）：平時一律封鎖 +86，只有真係有
// 需要接聽 +86 電話嗰陣先手動 untick。所以 patch 每次 sync／開 app 都會
// 將 CN 加返去 master list 同有效名單（tick 返）；untick 係臨時手動
// override，維持到下一次 server sync／開 app，下次會自動加返 CN，恢復封鎖。
//
// v1.0.3（2026-12-06）：兩樣一齊改——
// (a) 唔再寫 `multi_filter_wangiri_whitelist`。
// v1.0.0–v1.0.2 嗰版 helper 會將 CN 寫埋入 whitelist，以為咁樣係 tick 返 CN；
// 但實機核實咗 whitelist 入面裝嘅係「唔剔／豁免」咗嘅地區（證據：用戶 untick
// 咗 VU（+678），whitelist 就加咗 VU）。即係話寫 CN 入 whitelist 係將 CN
// 標記做豁免，效果同封鎖完全相反，仲會搞到個選擇頁顯示 CN 係 unticked，
// 入一次嗰頁、app 用 UI 嘅 tick 狀態寫返 whitelist 嗰陣仲會蓋走佢。
// whitelist 本來就唔係 patch 要掂嘅嘢（用戶從來無要求過），留返俾用戶自己管理。
// v1.0.3 淨係寫 master list 同有效名單——封鎖係靠呢兩個，唔靠 whitelist。
// (b) 地區唔再 hardcode，改為讀 SharedPreferences key `morphe_wangiri_region`
// （逗號分隔，預設 `CN`）。用戶想加地區嗰陣，改 XML 入面呢個 key 就得，
// 唔使 rebuild module。暫時淨係 CN，呢個做法係為咗不時之需。
//
// v1.0.4（2026-12-06）：讀 key 嗰陣改為用 null 做預設，讀到 null
// 就先將 `morphe_wangiri_region` = `CN` 寫返落 XML 再用。
// v1.0.3 用 `getString(key, "CN")`，key 唔存在嗰陣淨係攞預設值嚟用，
// 唔會寫返落 XML——即係話直接由 1.0.2 升級上 1.0.3，XML 入面永遠
// 唔會出現呢個 key，用戶要加地區嗰陣要自己手動加成個 key，唔方便。
// v1.0.4 第一次開 app／sync 之後，XML 就有呢個 key，之後直接改個值就得。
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

// 加一個 public static helper method：`morpheAppendRegions()V`（無參數）。
// 用 `MutableMethodImplementation(8)`（v0 = 地區 array、v1 = 長度、v2 = index、
// v3 = 當前地區碼、v4–v6 = 臨時用）。
// （加 method 嘅寫法抄 ViuTV patch 嘅 morpheUpdatePipParams。）
private fun addMorpheAppendRegionsMethod() {
    mutableClassDefBy("Lcom/headuck/headuckblocker/service/UserDbService;").methods.add(
        ImmutableMethod(
            "Lcom/headuck/headuckblocker/service/UserDbService;",
            "morpheAppendRegions",
            listOf(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            MutableMethodImplementation(8),
        ).toMutable().apply {
            addInstructionsWithLabels(
                0,
                """
                    const-string v4, "morphe_wangiri_region"
                    const/4 v5, 0x0
                    invoke-static {v4, v5}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v0
                    if-nez v0, :have_regions
                    const-string v0, "CN"
                    invoke-static {v4, v0}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :have_regions
                    nop
                    const-string v4, ","
                    invoke-virtual {v0, v4}, Ljava/lang/String;->split(Ljava/lang/String;)[Ljava/lang/String;
                    move-result-object v0
                    array-length v1, v0
                    const/4 v2, 0x0
                    :loop_start
                    if-ge v2, v1, :loop_end
                    aget-object v3, v0, v2
                    invoke-virtual {v3}, Ljava/lang/String;->trim()Ljava/lang/String;
                    move-result-object v3
                    invoke-virtual {v3}, Ljava/lang/String;->isEmpty()Z
                    move-result v4
                    if-nez v4, :next_iter
                    const-string v4, "app_duck_wangiri_blacklist"
                    const-string v5, ""
                    invoke-static {v4, v5}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v4
                    invoke-virtual {v4, v3}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
                    move-result v5
                    if-nez v5, :m_done
                    invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z
                    move-result v5
                    if-eqz v5, :m_append
                    move-object v4, v3
                    goto :m_save
                    :m_append
                    new-instance v5, Ljava/lang/StringBuilder;
                    invoke-direct {v5, v4}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                    const-string v6, ","
                    invoke-virtual {v5, v6}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v5, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v5}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                    move-result-object v4
                    :m_save
                    const-string v5, "app_duck_wangiri_blacklist"
                    invoke-static {v5, v4}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :m_done
                    nop
                    const-string v4, "app_filter_wangiri_blacklist"
                    const-string v5, ""
                    invoke-static {v4, v5}, LF0/o;->e(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v4
                    invoke-virtual {v4, v3}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
                    move-result v5
                    if-nez v5, :e_done
                    invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z
                    move-result v5
                    if-eqz v5, :e_append
                    move-object v4, v3
                    goto :e_save
                    :e_append
                    new-instance v5, Ljava/lang/StringBuilder;
                    invoke-direct {v5, v4}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
                    const-string v6, ","
                    invoke-virtual {v5, v6}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v5, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
                    invoke-virtual {v5}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
                    move-result-object v4
                    :e_save
                    const-string v5, "app_filter_wangiri_blacklist"
                    invoke-static {v5, v4}, LF0/o;->l(Ljava/lang/String;Ljava/lang/String;)V
                    :e_done
                    nop
                    :next_iter
                    add-int/lit8 v2, v2, 0x1
                    goto :loop_start
                    :loop_end
                    nop
                    const/4 v4, 0x0
                    sput-object v4, LF0/v;->w:Ljava/util/ArrayList;
                    sput-object v4, LF0/v;->x:Ljava/util/HashMap;
                    invoke-static {}, LF0/v;->j()V
                    return-void
                """
            )
        }
    )
}

// v1.0.2 加：開 app 嗰陣都加地區（唔淨係等 server sync）。
// v1.0.0／v1.0.1 淨係 hook `UserDbService.r`，即係 server 推送
// `wangiri_blacklist` 嗰陣先加地區。但 server 唔係每次 update check
// 都會送 `wangiri_blacklist`（淨係個 list 有變嗰陣先送），所以裝完
// module、reboot、開 app 之後，XML 入面都可能仲未有新地區——
// 實機測試 v1.0.1 就係咁（2026-12-06 19:50 用戶回報）。
// 呢個 hook 喺 `LaunchActivity.onCreate` 尾（`return-void` 之前）
// call 一次 `morpheAppendRegions()`，等開 app 就即刻加地區，唔使等 sync。
// `morpheAppendRegions()` 本身係 idempotent，開幾多次 app 都唔會重複加。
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
    name = "Auto-append regions to Wangiri blacklist",
    description = "Appends custom regions (default CN, China, +86) to the Wangiri region blacklist " +
        "after every server update and on app launch, so those calls stay blocked by default. " +
        "Regions are read from SharedPreferences key morphe_wangiri_region (comma-separated); " +
        "the key is created with default CN on first run if absent.",
) {
    compatibleWith(COMPATIBILITY_HEADUCK)

    execute {
        // 先加 helper method，再喺 UserDbService.r 加 call 去佢。
        addMorpheAppendRegionsMethod()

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
                    invoke-static {}, Lcom/headuck/headuckblocker/service/UserDbService;->morpheAppendRegions()V
                """,
            )
        }

        // v1.0.2：開 app 嗰陣都加一次地區，唔淨係等 server sync。
        // 插入點：`LaunchActivity.onCreate` 嘅 `return-void` 之前
        // （index 191，全 method 唯一一個 return）。無參數 invoke-static，
        // 唔掂 onCreate 任何 register（onCreate 用 10 個 register，
        // v8 = this、v9 = Bundle，全部唔郁；插入之後即刻 return）。
        LaunchActivityOnCreateFingerprint.method.apply {
            addInstructions(
                191,
                """
                    invoke-static {}, Lcom/headuck/headuckblocker/service/UserDbService;->morpheAppendRegions()V
                """,
            )
        }
    }
}
