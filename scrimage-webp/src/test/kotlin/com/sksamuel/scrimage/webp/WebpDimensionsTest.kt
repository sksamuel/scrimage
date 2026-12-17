package com.sksamuel.scrimage.webp

import com.sksamuel.scrimage.Dimension
import com.sksamuel.scrimage.ImmutableImage
import com.sksamuel.scrimage.nio.JpegWriter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.awt.Color

class WebpDimensionsTest : FunSpec({

   fun resource(name: String): ByteArray = javaClass.getResourceAsStream(name)!!.readBytes()

   // spacedock.webp is lossless (VP8L), test.webp extended (VP8X), github260.webp and noAlpha.webp lossy (VP8).
   listOf("/spacedock.webp", "/test.webp", "/github260.webp", "/noAlpha.webp").forEach { name ->
      test("the header of $name states the size dwebp decodes") {
         val bytes = resource(name)
         val decoded = ImmutableImage.loader().fromBytes(bytes)
         WebpImageReader().dimensions(bytes) shouldBe Dimension(decoded.width, decoded.height)
         ImmutableImage.loader().dimensionsFromBytes(bytes) shouldBe Dimension(decoded.width, decoded.height)
      }
   }

   test("an animated WebP's header states its canvas size") {
      WebpImageReader().dimensions(resource("/animated.webp")) shouldBe Dimension(648, 648)
   }

   test("bytes that are not a WebP are declined without running dwebp") {
      WebpImageReader().dimensions(ImmutableImage.filled(30, 20, Color.RED).bytes(JpegWriter())) shouldBe null
   }
})
