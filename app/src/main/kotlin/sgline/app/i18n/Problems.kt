package sgline.app.i18n

import sgline.ai.network.ChatException

/** Show only known messages. Unknown provider responses, file paths and secrets stay off the screen. */
internal fun UiLanguage.modelError(error: ChatException): String = when (error.statusCode) {
    401, 403 -> unauthorized
    408, 504 -> timeout
    429 -> rateLimited
    else -> when (error.message) {
        "請檢查模型名稱", "請使用不含帳密、查詢參數或片段的 HTTPS 服務網址" -> invalidEndpoint
        "請檢查 API Key" -> unauthorized
        "AI 請求逾時，請稍後重試" -> timeout
        else -> modelFailed
    }
}

internal fun UiLanguage.problem(error: Throwable, fallback: String): String = when (error) {
    is ChatException -> modelError(error)
    else -> when (error.message) {
        pageChanged, "已切換頁面，請重新選擇要匯入的檔案" -> pageChanged
        frontFirst, "背面不能釘住題目" -> frontFirst
        exitReplayError -> exitReplayError
        noSource -> noSource
        emptyReview -> emptyReview
        "更换服务地址时请重新输入密钥" -> replaceKey
        "密钥未保存，请检查 Android 密钥库", "密钥未能移除" -> keyStoreError
        "课程已在其他位置更新，请刷新后重试", "课程已更新，请刷新后重试" -> changedCourse
        "请先添加章节或引用正面原稿" -> chooseFront
        "原稿已移除或在回收站中", "原页已移除", "原笔迹已移除或未保留" -> pageLoadFailure
        "存檔失敗，請釋放空間後重試" -> saveFailed
        else -> fallback
    }
}
