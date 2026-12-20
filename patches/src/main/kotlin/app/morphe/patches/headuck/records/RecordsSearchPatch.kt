package app.morphe.patches.headuck.records

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableField.Companion.toMutable
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.morphe.patches.headuck.shared.Constants.COMPATIBILITY_HEADUCK
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableField
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

// 紀錄頁加電話搜尋框，連同修好搜尋框跨 tab 唔一致嘅問題，
// 等廣告／機構／紀錄三頁搜尋行為一致。
//
// 背景（已核實，HeaDuck Call Blocker 0.2.27，2026-12-20）：
// - 廣告名單（LH0/h）同機構名單（LH0/r）有搜尋框，紀錄頁（LH0/f）無。
//   三頁共用 base LH0/p（extends LH0/X），搜尋 UI 由 LH0/X.x() 按
//   LH0/S 設定起：S.a=true 同 Q.b=hint 先會 inflate SearchView。
// - 搜尋文字係全域 static 一份（LH0/X.f0）。打字寫入 f0，400ms debounce
//   之後經 k0() restart 打字嗰頁自己嘅 Loader，u0()/w0() 將
//   FilterText=f0 放入 Bundle，query 層用 prefix seek 過濾。
// - 跨 tab bug：轉 tab 淨係重建 menu，LH0/X.x() 將 f0 還原入搜尋框
//   （setText 喺 setOnQueryTextListener 之前，還原唔觸發搜尋），
//   新嗰頁嘅 Loader 無 restart。結果框有字、清單無 filter，
//   或者鏡像：框空、清單仲係舊 filter。用戶決定順手修埋，
//   三頁行為一致（2026-12-20）。
// - 紀錄表 history.db：primary field 係 ts，副索引 histidx.db 喺 pn
//   上面，DUPSORT（同一個號碼可以有多條紀錄）。Index key 係 pn 字串
//   嘅 UTF-8 bytes（x0/e.e(pn)），無正規化；index value 係 primary
//   key bytes（ts 字串）。無 pn 嘅匿名紀錄無 index entry。
// - pn 格式真機確認（2026-12-20 用戶截圖）：本地紀錄係裸 8 位號碼
//   （例如 27534701），偽冒 +852 來電存 +852 形式（例如
//   +85253000123，標籤「+號來電」），海外係 +86 開頭。
//   所以單一 prefix 就得，唔做 prefix 展開：打 2/3/9 搵本地、
//   打 +852 搵偽冒、打 +86 搵海外，同卡面顯示格式一致。
//
// 做法（8 項改動，規格見 headuck-records-search-verify.md）：
// 1. LH0/f.i0() 開搜尋框 UI（S.a=true、Q.b=「搜尋電話」hint）。
// 2. LH0/f.u0()/w0() 將 FilterText=f0 放入 Loader Bundle。
//    唔抄廣告頁「舊 Bundle FilterText 還原入 f0」嗰段——跨 tab
//    修復會保證切頁時按現行 f0 重新查詢，舊還原反而可能將過時
//    文字寫返入全域 f0，同修復打架。
// 3. LH0/f 加 k0() override（原本無，打字 debounce 調嘅係
//    LH0/X 空實作，咩都唔做）。本體同 LH0/h.k0() 一字不差。
//    唔改基類 LH0/X.k0()，避免影響總覽等唔應該有搜尋嘅頁。
// 4. LH0/h0（紀錄 query）加三個 field 存 filter 狀態同複合
//    bookmark 嘅 value 部分。
// 5. LH0/h0 constructor 讀 FilterText，非空就編碼存起。
//    只限 DbNum=5（history 表）：LH0/h0 同時俾廣告例外清單等
//    無 index 嘅表用，嗰啲 Bundle 一樣帶 FilterText；唔加呢個閘，
//    喺主清單打咗字再轉 spinner 去例外清單，helper 會喺無 index
//    嘅表開 index cursor 而 throw。呢個閘係寫 patch 時核實
//    LA0/d 表定義先發現要加，規格原文無寫。
//    Comparator 唔郁，繼續用 LH0/g0（ts 降序）經 SortedList
//    插入，視覺次序同無搜尋時一致（最新喺最上）。
//    唔用 LH0/L comparator——佢 cast 做 LH0/M/LH0/a0，
//    用喺 LH0/h0 會 ClassCastException。
// 6. LH0/h0.a()/hasNext()/next() 開頭分流：filtered 時調新增
//    helper，unfiltered 本體一字不變。
// 7. 三個 helper：開 index cursor RANGE seek、prefix 檢查、
//    直接 return document（index 路徑已解析 document 並注入 ts，
//    唔可以再將 cursor key 當 ts 注入——key 係 pn）。
//    分頁 bookmark 必須係複合鍵 (pn, ts)：histidx key 唔唯一，
//    淨存 key 照抄廣告邏輯會重複出紀錄。下一頁 re-seek 後逐格
//    跳過所有小於或等於 bookmark 嘅 entry。
// 8. 跨 tab 修復：LH0/p 加 morpheLastFilter field（每頁一份，
//    記低該頁 Loader 上次實際用咗嘅 FilterText），喺 x0()
//    （三條 restart 路徑匯合點）同 t() 待辦 restart 路徑更新；
//    LH0/X.x() 尾段（只喺 menu 可見嗰頁行）比較 f0 同
//    morpheLastFilter，唔同先 restart。文字無變切頁唔 restart，
//    分頁位置保留；spinner invalidateOptionsMenu 唔會
//    double-restart（x0() 已更新 last，menu 重建時比較相等）。
//    null 同空字串視為等價（都係無 filter），避免首次切頁
//    無謂 restart 重置分頁。插入點避開 branch target：
//    t() 插 [30] 前，x() 插 [165] 前而唔係 [168] return 前——
//    [32] 同 [168] 本身係 branch target，插喺佢哋之前會俾
//    跳過去嗰啲路跳過插入 code。
// 9. （v1.1.1，真機試 tag 30 後修）廢除廣告／機構頁 u0() 將舊
//    Bundle FilterText 還原入 f0 嗰句 sput，兼且 t() init 路徑
//    唔再記 morpheLastFilter。兩個真機 bug：清除搜尋字後轉頁
//    舊字翻生（u0 還原）；廣告頁間歇框有字清單無 filter
//    （initLoader 派舊結果，但 lastFilter 謊報已同步，menu
//    hook 唔 restart）。
// 10.（v1.1.1）搜尋框對齊：紀錄頁有三點 overflow 掣推左搜尋框，
//    廣告主要清單／機構名單無 overflow 項目、框靠右。俾嗰兩頁
//    menu 加 overflow「設定」項目（沿用總覽 main menu 嘅 id 同
//    title，MainActivity 已有 handler），三點出現，三頁搜尋框
//    位置一致。紀錄頁唔郁。
//
// Fingerprint 原則跟 v1.0.0 教訓：唔用 methodCall filter
// （無參數方法加同 class 有同名 field 會認唔到），淨用
// class+name+descriptor 同已核實唯一嘅 const-string：
// - "Unable to open db - invalid DbNum {}" 淨係 LH0/h0 constructor 有；
// - "UserDbLoader" 淨係 LH0/h0.a() 有；
// - "Restart loader" 淨係 LH0/p.x0() 有；
// - "On create options menu" 淨係 LH0/X.x() 有。
// "CurrentTime"（9 個方法）同 "DbNum"（15 個方法）唔唯一，唔用。

private object RecordsSettingsFingerprint : Fingerprint(
    definingClass = "LH0/f;",
    name = "i0",
    returnType = "LH0/S;",
    parameters = listOf(),
)

private object RecordsInitBundleFingerprint : Fingerprint(
    definingClass = "LH0/f;",
    name = "u0",
    returnType = "Landroid/os/Bundle;",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object RecordsRestartBundleFingerprint : Fingerprint(
    definingClass = "LH0/f;",
    name = "w0",
    returnType = "Landroid/os/Bundle;",
    parameters = listOf(),
)

private object HistoryQueryInitFingerprint : Fingerprint(
    definingClass = "LH0/h0;",
    name = "<init>",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
    filters = listOf(
        string("Unable to open db - invalid DbNum {}"),
    )
)

private object HistoryQueryOpenFingerprint : Fingerprint(
    definingClass = "LH0/h0;",
    name = "a",
    returnType = "V",
    parameters = listOf(),
    filters = listOf(
        string("UserDbLoader"),
    )
)

private object HistoryQueryHasNextFingerprint : Fingerprint(
    definingClass = "LH0/h0;",
    name = "hasNext",
    returnType = "Z",
    parameters = listOf(),
)

private object HistoryQueryNextFingerprint : Fingerprint(
    definingClass = "LH0/h0;",
    name = "next",
    returnType = "Ljava/lang/Object;",
    parameters = listOf(),
)

private object ListRestartLoaderFingerprint : Fingerprint(
    definingClass = "LH0/p;",
    name = "x0",
    returnType = "V",
    parameters = listOf(),
    filters = listOf(
        string("Restart loader"),
    )
)

private object ListInitLoaderFingerprint : Fingerprint(
    definingClass = "LH0/p;",
    name = "t",
    returnType = "V",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object OptionsMenuFingerprint : Fingerprint(
    definingClass = "LH0/X;",
    name = "x",
    returnType = "V",
    parameters = listOf("Landroid/view/Menu;", "Landroid/view/MenuInflater;"),
    filters = listOf(
        string("On create options menu"),
    )
)

// v1.1.1：廣告／機構頁 u0() 舊 Bundle 還原。兩者 descriptor 一樣，
// 靠 definingClass 分開，class 內各得一個 u0，唔使 filter。
private object AdsInitBundleFingerprint : Fingerprint(
    definingClass = "LH0/h;",
    name = "u0",
    returnType = "Landroid/os/Bundle;",
    parameters = listOf("Landroid/os/Bundle;"),
)

private object OrgInitBundleFingerprint : Fingerprint(
    definingClass = "LH0/r;",
    name = "u0",
    returnType = "Landroid/os/Bundle;",
    parameters = listOf("Landroid/os/Bundle;"),
)


// 改動 3：LH0/f 加 k0() override，本體同 LH0/h.k0() 一字不差。
// 打字 debounce 經 LB0/g 調 k0()；無呢個 override 嗰陣調嘅係
// LH0/X 空實作，打字唔會觸發任何重新查詢。
private fun addRecordsK0Method() {
    mutableClassDefBy("LH0/f;").methods.add(
        ImmutableMethod(
            "LH0/f;",
            "k0",
            listOf(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            null,
            null,
            MutableMethodImplementation(1),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                    invoke-virtual {p0}, LH0/p;->x0()V
                    return-void
                """,
            )
        }
    )
}

// 改動 4：LH0/h0 加三個 filter 狀態 field。
// 唔借用現有 field：i 係 x0/e.e("ts")，comparator 同 next() 都用；
// j 係方向旗；k 係 bookmark key。
private fun addHistoryFilterFields() {
    val historyQueryClass = mutableClassDefBy("LH0/h0;")
    historyQueryClass.fields.add(
        ImmutableField(
            "LH0/h0;",
            "morpheFilter",
            "[B",
            AccessFlags.PUBLIC.value,
            null,
            null,
            null,
        ).toMutable()
    )
    historyQueryClass.fields.add(
        ImmutableField(
            "LH0/h0;",
            "morpheFiltered",
            "Z",
            AccessFlags.PUBLIC.value,
            null,
            null,
            null,
        ).toMutable()
    )
    historyQueryClass.fields.add(
        ImmutableField(
            "LH0/h0;",
            "morpheBookmarkValue",
            "[B",
            AccessFlags.PUBLIC.value,
            null,
            null,
            null,
        ).toMutable()
    )
}

// 改動 7：LH0/h0 加三個 filtered helper 方法。
// 全部用現有 field g（表定義）/ l（storage）/ m（cursor）/ k（bookmark key）
// 加改動 4 嘅新 field。Cursor 語義（已核實）：
// Lo0/f.g(true) 開 index cursor，g(false) 開 primary cursor；
// Lo0/d.b 係 peek entry，Lo0/d.d 係 current entry，
// LH/m.b 係 key（Object，要 check-cast 做 [B），LH/m.c 係 value。
private fun addHistoryFilterHelpers() {
    val historyQueryClass = mutableClassDefBy("LH0/h0;")

    // 開 index cursor 並 seek。第一頁（k == null）seek 去 filter prefix；
    // 下一頁 seek 去 bookmark key，再逐格跳過所有 (key, value)
    // 小於或等於複合 bookmark (k, morpheBookmarkValue) 嘅 entry。
    // Register：v0 = cursor、v1 = 臨時／peek entry、v2 = peek key/value、
    // v3 = bookmark key/value、v4 = 比較結果；p0 = this。
    historyQueryClass.methods.add(
        ImmutableMethod(
            "LH0/h0;",
            "morpheOpenFiltered",
            listOf(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            null,
            null,
            MutableMethodImplementation(6),
        ).toMutable().apply {
            addInstructionsWithLabels(
                0,
                """
                    iget-object v0, p0, LH0/h0;->g:Ln0/b;
                    const-string v1, "UserDbLoader"
                    const/4 v2, 0x1
                    const/4 v3, 0x0
                    invoke-virtual {v0, v1, v2, v3}, Ln0/b;->a(Ljava/lang/String;ZZ)Lo0/f;
                    move-result-object v0
                    iput-object v0, p0, LH0/h0;->l:Lo0/f;
                    const/4 v1, 0x1
                    invoke-virtual {v0, v1}, Lo0/f;->g(Z)Lo0/d;
                    move-result-object v0
                    iput-object v0, p0, LH0/h0;->m:Lo0/d;
                    iget-object v1, p0, LH0/h0;->k:[B
                    if-nez v1, :morphe_bookmark
                    iget-object v1, p0, LH0/h0;->morpheFilter:[B
                    invoke-virtual {v0, v1}, Lo0/d;->o([B)Lo0/d;
                    move-result-object v0
                    iput-object v0, p0, LH0/h0;->m:Lo0/d;
                    goto :morphe_open_done
                    :morphe_bookmark
                    nop
                    invoke-virtual {v0, v1}, Lo0/d;->o([B)Lo0/d;
                    move-result-object v0
                    iput-object v0, p0, LH0/h0;->m:Lo0/d;
                    :morphe_skip_loop
                    nop
                    invoke-virtual {v0}, Lo0/d;->h()Z
                    move-result v1
                    if-eqz v1, :morphe_open_done
                    iget-object v1, v0, Lo0/d;->b:LH/m;
                    if-eqz v1, :morphe_open_done
                    iget-object v2, v1, LH/m;->b:Ljava/lang/Object;
                    check-cast v2, [B
                    iget-object v3, p0, LH0/h0;->k:[B
                    invoke-static {v2, v3}, Lx0/e;->a([B[B)I
                    move-result v4
                    if-ltz v4, :morphe_skip_one
                    if-gtz v4, :morphe_open_done
                    iget-object v2, v1, LH/m;->c:Ljava/lang/Object;
                    check-cast v2, [B
                    iget-object v3, p0, LH0/h0;->morpheBookmarkValue:[B
                    invoke-static {v2, v3}, Lx0/e;->a([B[B)I
                    move-result v4
                    if-gtz v4, :morphe_open_done
                    :morphe_skip_one
                    nop
                    invoke-virtual {v0}, Lo0/d;->p()V
                    goto :morphe_skip_loop
                    :morphe_open_done
                    nop
                    const/4 v1, 0x1
                    iput-boolean v1, p0, LH0/Z;->c:Z
                    return-void
                """,
            )
        }
    )

    // 向前檢查：cursor 開咗、有下一條、peek key 以 filter prefix 開頭，
    // 三樣齊先回 true。回 true 之前用 current entry 更新複合 bookmark，
    // 同原 hasNext() 一樣（LH0/z.run() 靠 hasNext/next 交替加頁尾
    // 再 hasNext 一次，記低最後出過嗰條做下一頁 bookmark）。
    // Register：v0 = cursor、v1 = peek key／current entry、
    // v2 = peek key 長度／bookmark key、v3 = filter、
    // v4 = index、v5/v6 = byte 比較；p0 = this。
    historyQueryClass.methods.add(
        ImmutableMethod(
            "LH0/h0;",
            "morpheHasNextFiltered",
            listOf(),
            "Z",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            null,
            null,
            MutableMethodImplementation(8),
        ).toMutable().apply {
            addInstructionsWithLabels(
                0,
                """
                    iget-boolean v0, p0, LH0/Z;->c:Z
                    if-eqz v0, :morphe_false
                    iget-object v0, p0, LH0/h0;->m:Lo0/d;
                    invoke-virtual {v0}, Lo0/d;->h()Z
                    move-result v1
                    if-eqz v1, :morphe_false
                    invoke-virtual {v0}, Lo0/d;->k()[B
                    move-result-object v1
                    array-length v2, v1
                    iget-object v3, p0, LH0/h0;->morpheFilter:[B
                    array-length v4, v3
                    if-lt v2, v4, :morphe_false
                    add-int/lit8 v4, v4, -0x1
                    :morphe_prefix_loop
                    nop
                    if-ltz v4, :morphe_prefix_ok
                    aget-byte v5, v1, v4
                    aget-byte v6, v3, v4
                    if-eq v5, v6, :morphe_prefix_next
                    goto :morphe_false
                    :morphe_prefix_next
                    nop
                    add-int/lit8 v4, v4, -0x1
                    goto :morphe_prefix_loop
                    :morphe_prefix_ok
                    nop
                    iget-object v1, v0, Lo0/d;->d:LH/m;
                    if-nez v1, :morphe_have_current
                    const/4 v1, 0x0
                    iput-object v1, p0, LH0/h0;->k:[B
                    iput-object v1, p0, LH0/h0;->morpheBookmarkValue:[B
                    goto :morphe_true
                    :morphe_have_current
                    nop
                    invoke-virtual {v0}, Lo0/d;->g()[B
                    move-result-object v2
                    iput-object v2, p0, LH0/h0;->k:[B
                    iget-object v1, v1, LH/m;->c:Ljava/lang/Object;
                    check-cast v1, [B
                    iput-object v1, p0, LH0/h0;->morpheBookmarkValue:[B
                    :morphe_true
                    nop
                    const/4 v0, 0x1
                    return v0
                    :morphe_false
                    nop
                    const/4 v0, 0x0
                    return v0
                """,
            )
        }
    )

    // 直接 return cursor next 嘅 document。Index 路徑已經用 index value
    // 解析返 document 並注入 ts，唔可以再注入任何欄位
    // （同 LH0/M.next() filtered 分支一致）。
    historyQueryClass.methods.add(
        ImmutableMethod(
            "LH0/h0;",
            "morpheNextFiltered",
            listOf(),
            "Ljava/lang/Object;",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            null,
            null,
            MutableMethodImplementation(3),
        ).toMutable().apply {
            addInstructions(
                0,
                """
                    iget-object v0, p0, LH0/h0;->m:Lo0/d;
                    invoke-virtual {v0}, Lo0/d;->j()Ln0/f;
                    move-result-object v0
                    return-object v0
                """,
            )
        }
    )
}

// 改動 8（部分）：LH0/p 加 morpheLastFilter field 同
// morpheSyncFilter() 方法。
// morpheLastFilter 係 instance field（每頁一份，唔係 static），
// 語意係呢頁 Loader 上次實際用咗嘅 FilterText。
// morpheSyncFilter 比較現行 f0 同 morpheLastFilter，null 同空字串
// 視為等價（都係無 filter）；唔同先更新 last 並 restart Loader，
// 一樣就咩都唔做，保留分頁位置。
// Register：v0 = 現行 f0、v1 = morpheLastFilter、
// v2 = 現行係咪空、v3 = last 係咪空、v4 = 臨時；p0 = this。
private fun addListSyncFilter() {
    val listClass = mutableClassDefBy("LH0/p;")
    listClass.fields.add(
        ImmutableField(
            "LH0/p;",
            "morpheLastFilter",
            "Ljava/lang/String;",
            AccessFlags.PUBLIC.value,
            null,
            null,
            null,
        ).toMutable()
    )
    listClass.methods.add(
        ImmutableMethod(
            "LH0/p;",
            "morpheSyncFilter",
            listOf(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.FINAL.value,
            null,
            null,
            MutableMethodImplementation(6),
        ).toMutable().apply {
            addInstructionsWithLabels(
                0,
                """
                    sget-object v0, LH0/X;->f0:Ljava/lang/String;
                    iget-object v1, p0, LH0/p;->morpheLastFilter:Ljava/lang/String;
                    const/4 v2, 0x0
                    if-eqz v0, :morphe_cur_empty
                    invoke-virtual {v0}, Ljava/lang/String;->length()I
                    move-result v4
                    if-nez v4, :morphe_cur_done
                    :morphe_cur_empty
                    nop
                    const/4 v2, 0x1
                    :morphe_cur_done
                    nop
                    const/4 v3, 0x0
                    if-eqz v1, :morphe_last_empty
                    invoke-virtual {v1}, Ljava/lang/String;->length()I
                    move-result v4
                    if-nez v4, :morphe_last_done
                    :morphe_last_empty
                    nop
                    const/4 v3, 0x1
                    :morphe_last_done
                    nop
                    if-nez v2, :morphe_cur_is_empty
                    if-nez v3, :morphe_different
                    invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                    move-result v4
                    if-nez v4, :morphe_same
                    goto :morphe_different
                    :morphe_cur_is_empty
                    nop
                    if-nez v3, :morphe_same
                    :morphe_different
                    nop
                    iput-object v0, p0, LH0/p;->morpheLastFilter:Ljava/lang/String;
                    invoke-virtual {p0}, LH0/p;->x0()V
                    :morphe_same
                    nop
                    return-void
                """,
            )
        }
    )
}

val recordsSearchPatch = bytecodePatch(
    name = "Records search and consistent search tabs",
    description = "Adds a phone-number search box to the Records tab (prefix search on the " +
        "history phone-number index, same behaviour as the ads and organisation lists) and " +
        "fixes the cross-tab search inconsistency: the search text is shared across tabs, " +
        "but switching tabs did not re-run the new tab's query, so the box showed text " +
        "the list was not filtered by. After this patch, switching tabs re-queries when " +
        "the text differs from what that tab last used, and leaves the list untouched " +
        "(scroll position preserved) when it is the same.",
) {
    compatibleWith(COMPATIBILITY_HEADUCK)

    execute {
        // 先加新 field／method，再做各個 hook 插入。
        addRecordsK0Method()
        addHistoryFilterFields()
        addHistoryFilterHelpers()
        addListSyncFilter()

        // 改動 1：紀錄頁開搜尋框 UI。
        // 插入點：LH0/f.i0() [31] return-object 之前（無 branch，
        // fall-through）。v0 = LH0/S、v1 = LH0/Q，唔好郁；
        // v2（Q 陣列）已存入 S.d，係 dead register。
        // 2131689641 = 「搜尋電話」hint，同廣告／機構頁 Q.b 一致。
        // S.b（spinner）保持 false，唔郁。
        RecordsSettingsFingerprint.method.apply {
            addInstructions(
                31,
                """
                    const/4 v2, 0x1
                    iput-boolean v2, v0, LH0/S;->a:Z
                    const v2, 2131689641
                    iput v2, v1, LH0/Q;->b:I
                """,
            )
        }

        // 改動 2：Loader Bundle 加 FilterText。
        // u0：Bundle 喺 v4，[9] return 之前插入，v0/v1 dead，唔好郁 v4。
        RecordsInitBundleFingerprint.method.apply {
            addInstructions(
                9,
                """
                    const-string v0, "FilterText"
                    sget-object v1, LH0/X;->f0:Ljava/lang/String;
                    invoke-virtual {v4, v0, v1}, Landroid/os/Bundle;->putString(Ljava/lang/String;Ljava/lang/String;)V
                """,
            )
        }
        // w0：Bundle 喺 v0，[9] return 之前插入，v1/v2 dead，
        // 唔好郁 v0（Bundle）同 v4（this）。
        RecordsRestartBundleFingerprint.method.apply {
            addInstructions(
                9,
                """
                    const-string v1, "FilterText"
                    sget-object v2, LH0/X;->f0:Ljava/lang/String;
                    invoke-virtual {v0, v1, v2}, Landroid/os/Bundle;->putString(Ljava/lang/String;Ljava/lang/String;)V
                """,
            )
        }

        // 改動 5：LH0/h0 constructor 讀 FilterText。
        // 插入點：[7] 之前（[6] iput-object k 之後）。
        // v4 = this、v5 = Bundle 參數仲完整；v0 之後仲要用嚟寫 null，
        // 唔好郁；淨用 v1/v2（v3 未用，留返）。
        // 先閘 DbNum=5 先讀 FilterText：LH0/h0 同時俾廣告例外清單等
        // 無 index 嘅表用，嗰啲 Bundle 一樣帶 FilterText，唔閘嘅話
        // helper 會喺無 index 嘅表開 index cursor 而 throw。
        // Comparator 建立完全唔郁，繼續用 LH0/g0。
        HistoryQueryInitFingerprint.method.apply {
            addInstructionsWithLabels(
                7,
                """
                    const-string v1, "DbNum"
                    invoke-virtual {v5, v1}, Landroid/os/Bundle;->getInt(Ljava/lang/String;)I
                    move-result v1
                    const/4 v2, 0x5
                    if-ne v1, v2, :morphe_no_filter
                    const-string v1, "FilterText"
                    invoke-virtual {v5, v1}, Landroid/os/Bundle;->getString(Ljava/lang/String;)Ljava/lang/String;
                    move-result-object v1
                    if-eqz v1, :morphe_no_filter
                    invoke-virtual {v1}, Ljava/lang/String;->length()I
                    move-result v2
                    if-lez v2, :morphe_no_filter
                    invoke-static {v1}, Lx0/e;->e(Ljava/lang/String;)[B
                    move-result-object v1
                    iput-object v1, v4, LH0/h0;->morpheFilter:[B
                    const/4 v2, 0x1
                    iput-boolean v2, v4, LH0/h0;->morpheFiltered:Z
                    :morphe_no_filter
                    nop
                """,
            )
        }

        // 改動 6：LH0/h0.a()/hasNext()/next() 開頭 filtered 分流。
        // Unfiltered 本體一字不變；filtered 時調 helper 然後 return。
        // a()：regs=6，this = v5，原 [0] 會重新 iget-object v0，
        // 覆寫 v0 無害。
        HistoryQueryOpenFingerprint.method.apply {
            addInstructionsWithLabels(
                0,
                """
                    iget-boolean v0, v5, LH0/h0;->morpheFiltered:Z
                    if-eqz v0, :morphe_orig_open
                    invoke-virtual {v5}, LH0/h0;->morpheOpenFiltered()V
                    return-void
                    :morphe_orig_open
                    nop
                """,
            )
        }
        // hasNext()：regs=4，this = v3，v0 之後會被原碼覆寫。
        HistoryQueryHasNextFingerprint.method.apply {
            addInstructionsWithLabels(
                0,
                """
                    iget-boolean v0, v3, LH0/h0;->morpheFiltered:Z
                    if-eqz v0, :morphe_orig_has_next
                    invoke-virtual {v3}, LH0/h0;->morpheHasNextFiltered()Z
                    move-result v0
                    return v0
                    :morphe_orig_has_next
                    nop
                """,
            )
        }
        // next()：regs=5，this = v4，v0 之後會被原碼覆寫。
        HistoryQueryNextFingerprint.method.apply {
            addInstructionsWithLabels(
                0,
                """
                    iget-boolean v0, v4, LH0/h0;->morpheFiltered:Z
                    if-eqz v0, :morphe_orig_next
                    invoke-virtual {v4}, LH0/h0;->morpheNextFiltered()Ljava/lang/Object;
                    move-result-object v0
                    return-object v0
                    :morphe_orig_next
                    nop
                """,
            )
        }

        // 改動 8：跨 tab 修復三個 hook。
        // x0() 開頭記低現行 f0（三條 restart 路徑匯合點）。
        // regs=4，this = v3，v0 之後被原碼覆寫。
        ListRestartLoaderFingerprint.method.apply {
            addInstructions(
                0,
                """
                    sget-object v0, LH0/X;->f0:Ljava/lang/String;
                    iput-object v0, v3, LH0/p;->morpheLastFilter:Ljava/lang/String;
                """,
            )
        }
        // t() 淨喺待辦 restart 路徑記低現行 f0（v1.1.1 修訂）。
        // v1.1.0 init 路徑 [22] goto 之前都插咗，係錯嘅：initLoader
        // 遇到已存在嘅 Loader 會直接派返舊結果，唔會用新 Bundle
        // 重新查詢；嗰陣將 morpheLastFilter 記做現行 f0，等於謊報
        // 「呢頁已經用緊現行文字查過」，之後 menu hook 比較相等、
        // 唔 restart，清單就停留喺舊 filter（真機間歇出現：
        // 廣告頁框有 3166、清單無 filter）。init 路徑唔記，留返
        // 舊值俾 menu hook 比較，唔同就 restart 修正。
        // regs=4，this = v2。restart 路徑插 [30] 之前，v0 已 dead；
        // [32] return 本身係 branch target，唔插嗰度。
        ListInitLoaderFingerprint.method.apply {
            addInstructions(
                30,
                """
                    sget-object v0, LH0/X;->f0:Ljava/lang/String;
                    iput-object v0, v2, LH0/p;->morpheLastFilter:Ljava/lang/String;
                """,
            )
        }
        // LH0/X.x() 尾段同步 filter。x() 只喺 menu 可見嗰頁重建 menu
        // 時行，正係切頁後嗰一刻；v10 = this，其他 register 唔再用。
        // LH0/X 子類包括總覽 LG0/z（無 Loader），所以 instance-of
        // 檢查係 LH0/p 先調 morpheSyncFilter()。
        // instance-of 直接寫 target register，無 move-result。
        // 插入點係 [165] 之前，唔係 [168] return 之前：[168] 本身係
        // branch target（[166] if-eqz e0 直接跳去 return），插喺
        // [168] 前會俾嗰條路跳過；所有尾段路徑都經 [164] g0()
        // fall-through 去 [165]，插呢度先至條條路都行到。
        OptionsMenuFingerprint.method.apply {
            addInstructionsWithLabels(
                165,
                """
                    instance-of v0, v10, LH0/p;
                    if-eqz v0, :morphe_skip_sync
                    move-object v0, v10
                    check-cast v0, LH0/p;
                    invoke-virtual {v0}, LH0/p;->morpheSyncFilter()V
                    :morphe_skip_sync
                    nop
                """,
            )
        }
        // 改動 10（v1.1.1）：搜尋框對齊。紀錄頁 menu 有刪除項目
        // （showAsAction=never），頂欄最右有三點 overflow 掣，搜尋框
        // 俾佢推左；廣告主要清單同機構名單 menu 無 overflow 項目，
        // 無三點，搜尋框靠右啲，三頁唔對齊（真機截圖確認）。
        // 用戶決定另外兩頁跟返紀錄頁：俾廣告／機構頁 menu 加一個
        // overflow「設定」項目（id 2131296309、title 2131689532，
        // 即總覽 main menu 嗰個設定項目，MainActivity
        // onOptionsItemSelected 已有 handler 開 EditPreferencesHC），
        // showAsAction=never，三點出現，搜尋框位置同紀錄頁一致。
        // 插入 X.x() [0] 之前：regs=13，v10=this、v11=Menu、
        // v12=MenuInflater，v0–v4 之後俾原碼覆寫。先 findItem
        // 防重複（相鄰頁 menu 合併嗰陣可能已有同一 id）。
        // 廣告例外清單本身已有 overflow menu，加埋設定無害，
        // 對齊不變。紀錄頁唔郁。
        OptionsMenuFingerprint.method.apply {
            addInstructionsWithLabels(
                0,
                """
                    instance-of v0, v10, LH0/h;
                    if-nez v0, :morphe_add_settings
                    instance-of v0, v10, LH0/r;
                    if-eqz v0, :morphe_no_settings
                    :morphe_add_settings
                    nop
                    const v0, 2131296309
                    invoke-interface {v11, v0}, Landroid/view/Menu;->findItem(I)Landroid/view/MenuItem;
                    move-result-object v1
                    if-nez v1, :morphe_no_settings
                    const/4 v1, 0x0
                    const/16 v2, 0x64
                    const v3, 2131689532
                    invoke-interface {v11, v1, v0, v2, v3}, Landroid/view/Menu;->add(IIII)Landroid/view/MenuItem;
                    move-result-object v1
                    const/4 v2, 0x0
                    invoke-interface {v1, v2}, Landroid/view/MenuItem;->setShowAsAction(I)V
                    :morphe_no_settings
                    nop
                """,
            )
        }
        // 改動 9（v1.1.1）：廢除廣告／機構頁 u0() 嘅舊 Bundle 還原。
        // 原碼：f0 係空字串、舊 Bundle FilterText 非空嗰陣，將舊
        // 文字寫返入全域 f0（LH0/h.u0 [34]、LH0/r.u0 [35] 嘅
        // sput-object，兩者都係該方法唯一一處 sput f0，已核實）。
        // 真機後果：紀錄頁按 X 清除搜尋字（f0 變空），轉去機構頁，
        // u0() 將舊字還原，搜尋框同清單一齊翻生舊 filter。
        // 將 sput 換做 nop，舊 Bundle 永遠唔再改寫 f0；現行 f0
        // 係唯一真相，menu hook 按佢同步。程序被殺重建嗰陣唔再
        // 還原搜尋字，框同清單一齊空，一致。
        AdsInitBundleFingerprint.method.apply {
            replaceInstruction(34, "nop")
        }
        OrgInitBundleFingerprint.method.apply {
            replaceInstruction(35, "nop")
        }
    }
}
