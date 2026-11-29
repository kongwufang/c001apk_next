package com.example.c001apk.logic.model

/** /v6/feed/preRecommend 的 data 是文案，不是动态实体。 */
data class PreRecommendResponse(
    val status: Int? = null,
    val error: Int? = null,
    val message: String? = null,
    // Gson 的 String adapter 同时接受数字和字符串；验证码/风控状态不能用 Int 接。
    val messageStatus: String? = null,
    val data: String? = null,
) {
    /** 未知/挑战状态一律失败；不能仅凭 data 非空把风控响应当作成功。 */
    fun isSuccess(): Boolean =
        (status == null || status == 1) &&
            (error == null || error == 0) &&
            messageStatus?.trim().let { it == null || it == "0" || it == "1" } &&
            (status == 1 || !data.isNullOrBlank())
}
