package thirdparty.colorthief;

/*
 * Java Color Thief
 * by Sven Woltmann, Fonpit AG
 *
 * https://www.androidpit.com
 * https://www.androidpit.de
 *
 * License
 * -------
 * Creative Commons Attribution 2.5 License:
 * http://creativecommons.org/licenses/by/2.5/
 *
 * Thanks
 * ------
 * Lokesh Dhakar - for the original Color Thief JavaScript version
 * available at http://lokeshdhakar.com/projects/color-thief/
 */
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.util.Arrays;

public class ColorThief {

   private static final int DEFAULT_QUALITY = 10;
   private static final boolean DEFAULT_IGNORE_WHITE = true;

   /**
    * Use the median cut algorithm to cluster similar colors and return the base color from the
    * largest cluster.
    *
    * @param sourceImage
    *            the source image
    *
    * @return the dominant color as RGB array
    */
   public static int[] getColor(BufferedImage sourceImage) {
      int[][] palette = getPalette(sourceImage, 5);
      if (palette == null) {
         return null;
      }
      return palette[0];
   }

   /**
    * Use the median cut algorithm to cluster similar colors and return the base color from the
    * largest cluster.
    *
    * @param sourceImage
    *            the source image
    * @param quality
    *            1 is the highest quality settings. 10 is the default. There is a trade-off between
    *            quality and speed. The bigger the number, the faster a color will be returned but
    *            the greater the likelihood that it will not be the visually most dominant color.
    * @param ignoreWhite
    *            if <code>true</code>, white pixels are ignored
    *
    * @return the dominant color as RGB array
    * @throws IllegalArgumentException
    *             if quality is &lt; 1
    */
   public static int[] getColor(BufferedImage sourceImage, int quality, boolean ignoreWhite) {
      int[][] palette = getPalette(sourceImage, 5, quality, ignoreWhite);
      if (palette == null) {
         return null;
      }
      return palette[0];
   }

   /**
    * Use the median cut algorithm to cluster similar colors.
    *
    * @param sourceImage
    *            the source image
    * @param colorCount
    *            the size of the palette; the maximum number of colors returned (fewer if the
    *            image has fewer distinct colors)
    *
    * @return the palette as array of RGB arrays
    */
   public static int[][] getPalette(BufferedImage sourceImage, int colorCount) {
      MMCQ.CMap cmap = getColorMap(sourceImage, colorCount);
      if (cmap == null) {
         return null;
      }
      return cmap.palette();
   }

   /**
    * Use the median cut algorithm to cluster similar colors.
    *
    * @param sourceImage
    *            the source image
    * @param colorCount
    *            the size of the palette; the maximum number of colors returned (fewer if the
    *            image has fewer distinct colors)
    * @param quality
    *            1 is the highest quality settings. 10 is the default. There is a trade-off between
    *            quality and speed. The bigger the number, the faster the palette generation but
    *            the greater the likelihood that colors will be missed.
    * @param ignoreWhite
    *            if <code>true</code>, white pixels are ignored
    *
    * @return the palette as array of RGB arrays
    * @throws IllegalArgumentException
    *             if quality is &lt; 1
    */
   public static int[][] getPalette(
      BufferedImage sourceImage,
      int colorCount,
      int quality,
      boolean ignoreWhite) {
      MMCQ.CMap cmap = getColorMap(sourceImage, colorCount, quality, ignoreWhite);
      if (cmap == null) {
         return null;
      }
      return cmap.palette();
   }

   /**
    * Use the median cut algorithm to cluster similar colors.
    *
    * @param sourceImage
    *            the source image
    * @param colorCount
    *            the size of the palette; the maximum number of colors returned (minimum 2,
    *            maximum 256; fewer are returned if the image has fewer distinct colors)
    *
    * @return the color map
    */
   public static MMCQ.CMap getColorMap(BufferedImage sourceImage, int colorCount) {
      return getColorMap(sourceImage, colorCount, DEFAULT_QUALITY, DEFAULT_IGNORE_WHITE);
   }

   /**
    * Use the median cut algorithm to cluster similar colors.
    *
    * @param sourceImage
    *            the source image
    * @param colorCount
    *            the size of the palette; the maximum number of colors returned (minimum 2,
    *            maximum 256; fewer are returned if the image has fewer distinct colors)
    * @param quality
    *            1 is the highest quality settings. 10 is the default. There is a trade-off between
    *            quality and speed. The bigger the number, the faster the palette generation but
    *            the greater the likelihood that colors will be missed.
    * @param ignoreWhite
    *            if <code>true</code>, white pixels are ignored
    *
    * @return the color map
    * @throws IllegalArgumentException
    *             if quality is &lt; 1
    */
   public static MMCQ.CMap getColorMap(
      BufferedImage sourceImage,
      int colorCount,
      int quality,
      boolean ignoreWhite) {
      if (colorCount < 2 || colorCount > 256) {
         throw new IllegalArgumentException("Specified colorCount must be between 2 and 256.");
      }
      if (quality < 1) {
         throw new IllegalArgumentException("Specified quality should be greater then 0.");
      }

      int[][] pixelArray;

      switch (sourceImage.getType()) {
         case BufferedImage.TYPE_3BYTE_BGR:
         case BufferedImage.TYPE_4BYTE_ABGR:
            // The byte fast path needs a tightly packed buffer; a sub-image view
            // (BufferedImage.getSubimage) shares its parent's larger buffer, in
            // which case it returns null and we fall back to the slow path.
            int[][] fastBytes = getPixelsFast(sourceImage, quality, ignoreWhite);
            pixelArray = (fastBytes != null) ? fastBytes : getPixelsSlow(sourceImage, quality, ignoreWhite);
            break;

         case BufferedImage.TYPE_INT_ARGB:
         case BufferedImage.TYPE_INT_RGB:
            // Scrimage's canonical image type is TYPE_INT_ARGB, which previously
            // fell through to the per-pixel getRGB slow path. Read the backing
            // int[] directly when the raster layout is simple.
            int[][] fast = getPixelsFastInt(sourceImage, quality, ignoreWhite);
            pixelArray = (fast != null) ? fast : getPixelsSlow(sourceImage, quality, ignoreWhite);
            break;

         default:
            pixelArray = getPixelsSlow(sourceImage, quality, ignoreWhite);
      }

      // Send array to quantize function which clusters values using median cut algorithm
      return MMCQ.quantize(pixelArray, colorCount);
   }

   /**
    * Gets the image's pixels via BufferedImage.getRaster().getDataBuffer(). Fast, but doesn't work
    * for all color models.
    * <p>
    * Returns {@code null} (caller falls back to {@link #getPixelsSlow}) if the backing byte
    * buffer is not exactly width * height * depth bytes long, e.g. for a sub-raster view
    * created with BufferedImage.getSubimage that shares its parent's larger buffer.
    *
    * @param sourceImage
    *            the source image
    * @param quality
    *            1 is the highest quality settings. 10 is the default. There is a trade-off between
    *            quality and speed. The bigger the number, the faster the palette generation but
    *            the greater the likelihood that colors will be missed.
    * @param ignoreWhite
    *            if <code>true</code>, white pixels are ignored
    *
    * @return an array of pixels (each an RGB int array), or {@code null} if the raster layout
    *         is not supported by this fast path
    */
   private static int[][] getPixelsFast(
      BufferedImage sourceImage,
      int quality,
      boolean ignoreWhite) {
      DataBufferByte imageData = (DataBufferByte) sourceImage.getRaster().getDataBuffer();
      byte[] pixels = imageData.getData();
      int pixelCount = sourceImage.getWidth() * sourceImage.getHeight();

      int colorDepth;
      int type = sourceImage.getType();
      switch (type) {
         case BufferedImage.TYPE_3BYTE_BGR:
            colorDepth = 3;
            break;

         case BufferedImage.TYPE_4BYTE_ABGR:
            colorDepth = 4;
            break;

         default:
            throw new IllegalArgumentException("Unhandled type: " + type);
      }

      int expectedDataLength = pixelCount * colorDepth;
      if (expectedDataLength != pixels.length) {
         // Sub-raster view (or otherwise padded buffer): the flat index arithmetic
         // below would read the wrong pixels, so let the caller use the slow path.
         return null;
      }

      // Store the RGB values in an array format suitable for quantize function

      // numRegardedPixels must be rounded up to avoid an ArrayIndexOutOfBoundsException if all
      // pixels are good.
      int numRegardedPixels = (pixelCount + quality - 1) / quality;

      int numUsedPixels = 0;
      int[][] pixelArray = new int[numRegardedPixels][];
      int offset, r, g, b, a;

      // Do the switch outside of the loop, that's much faster
      switch (type) {
         case BufferedImage.TYPE_3BYTE_BGR:
            for (int i = 0; i < pixelCount; i += quality) {
               offset = i * 3;
               b = pixels[offset] & 0xFF;
               g = pixels[offset + 1] & 0xFF;
               r = pixels[offset + 2] & 0xFF;

               // If pixel is not white
               if (!(ignoreWhite && r > 250 && g > 250 && b > 250)) {
                  pixelArray[numUsedPixels] = new int[] {r, g, b};
                  numUsedPixels++;
               }
            }
            break;

         case BufferedImage.TYPE_4BYTE_ABGR:
            for (int i = 0; i < pixelCount; i += quality) {
               offset = i * 4;
               a = pixels[offset] & 0xFF;
               b = pixels[offset + 1] & 0xFF;
               g = pixels[offset + 2] & 0xFF;
               r = pixels[offset + 3] & 0xFF;

               // If pixel is mostly opaque and not white
               if (a >= 125 && !(ignoreWhite && r > 250 && g > 250 && b > 250)) {
                  pixelArray[numUsedPixels] = new int[] {r, g, b};
                  numUsedPixels++;
               }
            }
            break;

         default:
            throw new IllegalArgumentException("Unhandled type: " + type);
      }

      // Remove unused pixels from the array
      return Arrays.copyOfRange(pixelArray, 0, numUsedPixels);
   }

   /**
    * Fast path for TYPE_INT_ARGB / TYPE_INT_RGB images: samples the backing int[]
    * directly instead of calling BufferedImage.getRGB per pixel.
    * <p>
    * For these types the stored int has the same ARGB bit layout that getRGB
    * returns, so the red/green/blue extraction (and white filtering) is identical
    * to {@link #getPixelsSlow}. When the colour model has an alpha channel, pixels
    * that are mostly transparent (alpha &lt; 125) are skipped, matching the
    * TYPE_4BYTE_ABGR branch of {@link #getPixelsFast}.
    * Returns {@code null} (caller falls back to the slow path) if the raster is
    * not a single-bank, contiguous, zero-offset SinglePixelPackedSampleModel —
    * e.g. a sub-raster with a scanline stride wider than the image.
    */
   private static int[][] getPixelsFastInt(
      BufferedImage sourceImage,
      int quality,
      boolean ignoreWhite) {

      if (!(sourceImage.getRaster().getDataBuffer() instanceof DataBufferInt))
         return null;
      DataBufferInt buffer = (DataBufferInt) sourceImage.getRaster().getDataBuffer();
      if (buffer.getNumBanks() != 1 || buffer.getOffset() != 0)
         return null;
      if (!(sourceImage.getSampleModel() instanceof SinglePixelPackedSampleModel))
         return null;
      SinglePixelPackedSampleModel sm = (SinglePixelPackedSampleModel) sourceImage.getSampleModel();
      int width = sourceImage.getWidth();
      if (sm.getScanlineStride() != width
         || sourceImage.getRaster().getSampleModelTranslateX() != 0
         || sourceImage.getRaster().getSampleModelTranslateY() != 0)
         return null;

      int[] data = buffer.getData();
      int pixelCount = width * sourceImage.getHeight();
      if (data.length != pixelCount)
         return null;

      int numRegardedPixels = (pixelCount + quality - 1) / quality;
      int numUsedPixels = 0;
      int[][] res = new int[numRegardedPixels][];
      boolean hasAlpha = sourceImage.getColorModel().hasAlpha();

      for (int i = 0; i < pixelCount; i += quality) {
         int rgb = data[i];
         int r = (rgb >> 16) & 0xFF;
         int g = (rgb >> 8) & 0xFF;
         int b = rgb & 0xFF;
         // If pixel is mostly opaque (when the image has alpha) and not white
         if ((!hasAlpha || ((rgb >>> 24) & 0xFF) >= 125)
            && !(ignoreWhite && r > 250 && g > 250 && b > 250)) {
            res[numUsedPixels] = new int[]{r, g, b};
            numUsedPixels++;
         }
      }

      return Arrays.copyOfRange(res, 0, numUsedPixels);
   }

   /**
    * Gets the image's pixels via BufferedImage.getRGB(..). Slow, but the fast method doesn't work
    * for all color models. When the colour model has an alpha channel, pixels that are mostly
    * transparent (alpha &lt; 125) are skipped, matching the TYPE_4BYTE_ABGR branch of
    * {@link #getPixelsFast}.
    *
    * @param sourceImage
    *            the source image
    * @param quality
    *            1 is the highest quality settings. 10 is the default. There is a trade-off between
    *            quality and speed. The bigger the number, the faster the palette generation but
    *            the greater the likelihood that colors will be missed.
    * @param ignoreWhite
    *            if <code>true</code>, white pixels are ignored
    *
    * @return an array of pixels (each an RGB int array)
    */
   private static int[][] getPixelsSlow(
      BufferedImage sourceImage,
      int quality,
      boolean ignoreWhite) {
      int width = sourceImage.getWidth();
      int height = sourceImage.getHeight();

      int pixelCount = width * height;

      // numRegardedPixels must be rounded up to avoid an ArrayIndexOutOfBoundsException if all
      // pixels are good.
      int numRegardedPixels = (pixelCount + quality - 1) / quality;

      int numUsedPixels = 0;

      int[][] res = new int[numRegardedPixels][];
      int r, g, b;

      // Read the whole raster once instead of a slow scalar getRGB(col, row)
      // per sampled pixel. The flat index i maps directly to the row-major
      // buffer (i = row * width + col), so rgbAll[i] equals getRGB(i % width,
      // i / width).
      int[] rgbAll = sourceImage.getRGB(0, 0, width, height, null, 0, width);
      boolean hasAlpha = sourceImage.getColorModel().hasAlpha();

      for (int i = 0; i < pixelCount; i += quality) {
         int rgb = rgbAll[i];

         r = (rgb >> 16) & 0xFF;
         g = (rgb >> 8) & 0xFF;
         b = (rgb) & 0xFF;
         // If pixel is mostly opaque (when the image has alpha) and not white
         if ((!hasAlpha || ((rgb >>> 24) & 0xFF) >= 125)
            && !(ignoreWhite && r > 250 && g > 250 && b > 250)) {
            res[numUsedPixels] = new int[] {r, g, b};
            numUsedPixels++;
         }
      }

      return Arrays.copyOfRange(res, 0, numUsedPixels);
   }

}
