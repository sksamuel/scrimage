package com.sksamuel.scrimage.core

import com.sksamuel.scrimage.Dimension
import com.sksamuel.scrimage.ImmutableImage
import com.sksamuel.scrimage.UnsupportedFormatException
import com.sksamuel.scrimage.nio.ImageIOReader
import com.sksamuel.scrimage.nio.ImmutableImageLoader
import com.sksamuel.scrimage.nio.JpegWriter
import com.sksamuel.scrimage.nio.PngReader
import com.sksamuel.scrimage.nio.PngWriter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.awt.Color
import java.awt.Rectangle
import java.io.IOException

class LoaderDimensionsTest : FunSpec({

   fun resource(name: String): ByteArray = javaClass.getResourceAsStream(name)!!.readBytes()

   fun ImmutableImage.dimension() = Dimension(width, height)

   test("the dimensions of every EXIF orientation are those of the image as loaded") {
      for (n in 1..8) {
         val bytes = resource("/com/sksamuel/scrimage/iphone/portrait_$n.jpg")
         ImmutableImage.loader().dimensionsFromBytes(bytes) shouldBe Dimension(450, 600)
         ImmutableImage.loader().dimensionsFromBytes(bytes) shouldBe ImmutableImage.loader().fromBytes(bytes).dimension()
      }
   }

   test("without orientation detection, or without metadata, the dimensions are as stored, as loaded") {
      for (n in 1..8) {
         val bytes = resource("/com/sksamuel/scrimage/iphone/portrait_$n.jpg")
         listOf(
            ImmutableImageLoader.create().detectOrientation(false),
            ImmutableImageLoader.create().detectMetadata(false),
         ).forEach { loader ->
            loader.dimensionsFromBytes(bytes) shouldBe loader.fromBytes(bytes).dimension()
         }
      }
   }

   test("the source region is applied as loading applies it, clipped to the image") {
      val bytes = ImmutableImage.filled(640, 480, Color.RED).bytes(JpegWriter())
      listOf(Rectangle(10, 20, 100, 50), Rectangle(600, 400, 100, 100)).forEach { region ->
         val loader = ImmutableImage.loader().sourceRegion(region)
         loader.dimensionsFromBytes(bytes) shouldBe loader.fromBytes(bytes).dimension()
      }
      ImmutableImage.loader().sourceRegion(Rectangle(10, 20, 100, 50)).dimensionsFromBytes(bytes) shouldBe Dimension(100, 50)
   }

   test("a source region outside the image fails, as loading fails") {
      val bytes = ImmutableImage.filled(64, 48, Color.RED).bytes(JpegWriter())
      val loader = ImmutableImage.loader().sourceRegion(Rectangle(100, 100, 10, 10))
      shouldThrow<IOException> { loader.dimensionsFromBytes(bytes) }
      shouldThrowAny { loader.fromBytes(bytes) }
   }

   test("a PNG's dimensions are read from its header alone") {
      val png = ImmutableImage.filled(300, 200, Color.BLUE).bytes(PngWriter.NoCompression)
      // Signature and IHDR, and a little of what follows: no pixel data to decode.
      val header = png.copyOf(64)

      PngReader().dimensions(header) shouldBe Dimension(300, 200)
      ImageIOReader().dimensions(header) shouldBe Dimension(300, 200)
      // Metadata is read to the end of the file, so a loader given only the header must skip it.
      ImmutableImageLoader.create().detectMetadata(false).dimensionsFromBytes(header) shouldBe Dimension(300, 200)
      shouldThrowAny { ImmutableImageLoader.create().detectMetadata(false).fromBytes(header) }
      ImmutableImage.loader().dimensionsFromBytes(png) shouldBe Dimension(300, 200)
   }

   test("a reader declines the dimensions of a format it does not read") {
      PngReader().dimensions(ImmutableImage.filled(30, 20, Color.BLUE).bytes(JpegWriter())) shouldBe null
   }

   test("a GIF's dimensions are those of the image as loaded") {
      val bytes = resource("/animated.gif")
      ImmutableImage.loader().dimensionsFromBytes(bytes) shouldBe ImmutableImage.loader().fromBytes(bytes).dimension()
   }

   test("bytes no reader knows fail as loading fails") {
      shouldThrow<UnsupportedFormatException> { ImmutableImage.loader().dimensionsFromBytes("not an image".toByteArray()) }
   }

   test("dimensions can be read from a stream and a resource-backed file path") {
      val bytes = resource("/com/sksamuel/scrimage/bird.jpg")
      val loaded = ImmutableImage.loader().fromBytes(bytes).dimension()
      ImmutableImage.loader().dimensionsFromStream(bytes.inputStream()) shouldBe loaded
      val file = kotlin.io.path.createTempFile(suffix = ".jpg").toFile()
      try {
         file.writeBytes(bytes)
         ImmutableImage.loader().dimensionsFromFile(file) shouldBe loaded
         ImmutableImage.loader().dimensionsFromPath(file.toPath()) shouldBe loaded
      } finally {
         file.delete()
      }
   }
})
