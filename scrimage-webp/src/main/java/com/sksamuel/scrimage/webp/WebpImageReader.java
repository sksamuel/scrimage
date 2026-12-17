package com.sksamuel.scrimage.webp;

import com.sksamuel.scrimage.Dimension;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.nio.ImageIOReader;
import com.sksamuel.scrimage.nio.ImageReader;

import java.io.IOException;

public class WebpImageReader implements ImageReader {

   private final DWebpHandler handler = new DWebpHandler();

   @Override
   public ImmutableImage read(byte[] bytes) throws IOException {
      byte[] png = handler.convert(bytes);
      return new ImageIOReader().read(png);
   }

   /**
    * Reads the width and height from the WebP's first chunk without running dwebp; returns null for bytes
    * that are not a WebP. A first chunk of any other kind is decoded to be measured.
    */
   @Override
   public Dimension dimensions(byte[] bytes) throws IOException {
      if (!WebpHeader.isWebp(bytes))
         return null;
      Dimension dimension = WebpHeader.dimensions(bytes);
      if (dimension == null)
         return ImageReader.super.dimensions(bytes);
      else
         return dimension;
   }
}
