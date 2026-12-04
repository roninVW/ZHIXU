package com.liquidglass.app.domain.auth

/**
 * Unified authorization & schedule sync status displayed in the Schedule top bar
 * and the Authorization Management page.
 */
enum class AuthStatus(val label: String) {
    Valid("有效"),
    Expired("已过期"),
    Unauthorized("未授权"),
    Checking("检查中"),
    Syncing("同步中"),
    SyncFailed("同步失败")
}

/**
 * Distinct diagnostic categories so network/server outages are NEVER misclassified as expired credentials.
 */
enum class AuthErrorCategory(val title: String) {
    None(""),
    MissingCredentials("尚未配置授权凭据"),
    MissingBearer("缺少 Bearer Token"),
    CredentialsExpired("授权凭据已过期"),
    NetworkUnavailable("网络连接异常"),
    ServerError("门户服务异常"),
    ParseError("课表数据格式解析异常")
}
