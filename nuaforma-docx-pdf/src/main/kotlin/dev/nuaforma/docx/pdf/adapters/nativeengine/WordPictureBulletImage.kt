package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.pdf.PdfImage
import java.nio.ByteBuffer

/** Word scales the saved VML image relative to its bitmap size and the painted marker height. */
internal fun wordBulletImage(bitmap: WordPictureBulletMetadata.Bitmap, fontSize: Float, reject: (String) -> Nothing): PdfImage {
    val bytes = bitmap.png
    if (bytes.size !in 33..65_536) reject("Picture bullet PNG exceeds the qualified bitmap size")
    val header = ByteBuffer.wrap(bytes)
    val pixels = header.getInt(16)
    if (header.getInt(8) != 13 || header.getInt(12) != 0x49484452 || pixels !in 1..64 || pixels != header.getInt(20))
        reject("Picture bullets require a small square PNG")
    val scale = (fontSize - 2f) / (pixels * .75f)
    val width = bitmap.width * scale
    val height = bitmap.height * scale
    if (width !in 1f..36f || height !in 1f..36f)
        reject("Picture bullet width and height are outside the qualified range")
    return PdfImage(bytes, width, height)
}
