package dev.nuaforma.pdf

/** Physical drawing layers surrounding ordinary flowing content. */
enum class PdfDrawingLayer { BACKGROUND, FOREGROUND }

/** Lower values paint first within a layer. A group shares its stack and tie keys across ordered members. */
data class PdfDrawingOrder @JvmOverloads constructor(
    val layer: PdfDrawingLayer, val stackingOrder: Long = 0, val tieBreak: Long = 0,
    val groupMemberOrder: Int? = null,
) {
    init {
        require(groupMemberOrder == null || groupMemberOrder in 0..31) { "Invalid drawing group member order" }
        require(stackingOrder in 0L..4_294_967_295L && tieBreak in 0L..4_294_967_295L) { "Invalid drawing order" }
    }
}
