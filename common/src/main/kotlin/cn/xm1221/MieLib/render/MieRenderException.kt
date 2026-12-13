package cn.xm1221.MieLib.render

/**
 * 调用 [MieRender] 参数校验或限额检查失败时抛出的异常，供上层模组转换为相应的施法事故（Mishap）。
 */
class MieRenderException(
    val reason: Reason,
    message: String,
) : RuntimeException(message) {
    enum class Reason {
        INVALID_SHAPE,
        EXTENT_EXCEEDED,
        DURATION_INVALID,
        PERMANENT_LIMIT_EXCEEDED,
        VISTA_TOO_LARGE,
        VISTA_LIMIT_EXCEEDED,
        VISTA_NOT_FOUND,
        VISTA_NOT_OWNED,
    }
}
