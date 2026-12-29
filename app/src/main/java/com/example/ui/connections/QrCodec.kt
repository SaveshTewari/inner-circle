package com.example.ui.connections

import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal object QrCodec {
    fun matrix(token: String) = QRCodeWriter().encode(token, BarcodeFormat.QR_CODE, 768, 768,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))

    fun decode(bytes: ByteArray, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)
        val image = BinaryBitmap(HybridBinarizer(source))
        val reader = QRCodeReader()
        return try {
            reader.decode(image).text
        } catch (_: ReaderException) {
            // The perspective detector can mislocate modules even on a clean, square symbol.
            // Retry direct module sampling. PairMessage still verifies the exact signed token.
            try {
                reader.decode(image, mapOf(DecodeHintType.PURE_BARCODE to true)).text
            } catch (_: ReaderException) {
                null
            }
        }
    }

}
