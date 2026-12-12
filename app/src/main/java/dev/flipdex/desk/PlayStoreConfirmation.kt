package dev.flipdex.desk

/** The Play Store's protected sheet cannot be rendered on FlipDeX's virtual display. */
internal fun isPlayConfirmation(pkg: String?, topPkg: String?, activity: String?): Boolean =
    pkg == "com.android.vending" && topPkg == pkg &&
        activity == "com.google.android.finsky.billing.acquire.SheetUiBuilderHostActivity"

internal fun shouldStayOnHdmi(taskId: Int, sheetOnly: Boolean, top: String?): Boolean =
    top?.startsWith("$taskId com.android.vending true ") == true && (!sheetOnly || top.endsWith(" true"))
