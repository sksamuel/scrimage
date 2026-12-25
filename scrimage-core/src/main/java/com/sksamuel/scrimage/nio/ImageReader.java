package com.sksamuel.scrimage.nio;

import com.sksamuel.scrimage.Dimension;
import com.sksamuel.scrimage.ImmutableImage;

import java.awt.Rectangle;
import java.io.IOException;

public interface ImageReader {

   default ImmutableImage read(byte[] bytes) throws IOException {
      return read(bytes, null);
   }

   default ImmutableImage read(byte[] bytes, Rectangle rectangle) throws IOException {
      ImmutableImage image = read(bytes);
      if (image == null)
         return null;
      else
         return image.subimage(rectangle);
   }

   /**
    * Returns the width and height of the image in the given bytes, or null if this reader
    * does not support its format.
    *
    * <p>This default decodes the image to measure it. Readers that can read the size from the
    * format's header override it, so that measuring an image does not allocate its pixels.
    */
   default Dimension dimensions(byte[] bytes) throws IOException {
      ImmutableImage image = read(bytes, null);
      if (image == null)
         return null;
      else
         return new Dimension(image.width, image.height);
   }
}
