package com.sksamuel.scrimage.nio;

import com.sksamuel.scrimage.Dimension;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.format.Format;
import com.sksamuel.scrimage.format.FormatDetector;
import com.sksamuel.scrimage.metadata.ImageMetadata;
import com.sksamuel.scrimage.metadata.OrientationTools;
import com.sksamuel.scrimage.pixels.FastRgb;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;

@SuppressWarnings("unused")
public class ImmutableImageLoader {

   private boolean reorientate = true;
   private Rectangle rectangle = null;
   private int type = 0;
   private boolean metadata = true;
   private ClassLoader classloader = null;
   private List<ImageReader> readers = Collections.emptyList();

   public static ImmutableImageLoader create() {
      return new ImmutableImageLoader();
   }

   /**
    * Set to true to reorientate the image if applicable. Requires metadata to be enabled.
    * Default true.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader detectOrientation(boolean reorientate) {
      this.reorientate = reorientate;
      return this;
   }

   /**
    * Set to true to load metadata from the file.
    * Set to false to skip metadata load.
    * Default true.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader detectMetadata(boolean metadata) {
      this.metadata = metadata;
      return this;
   }

   /**
    * Specifies a region of the image to be loaded. Specifying a region here, rather than resizing
    * the canvas after load can result in a performance gain under certain loaders.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader sourceRegion(Rectangle rectangle) {
      this.rectangle = rectangle;
      return this;
   }

   /**
    * Set the BufferedImage type for the backing image. If the specified type is different
    * from the type detected on load, this can result in an image copy operation.
    * Default is to use the type in the underlying format.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader type(int type) {
      this.type = type;
      return this;
   }

   /**
    * Specifies the ImageReader's to use when trying to decode an image.
    * If not specified, then Scrimage will default to detecting the image readers on the classpath,
    * through the Java Service Loader API.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader withImageReaders(List<ImageReader> readers) {
      this.readers = readers;
      return this;
   }

   /**
    * Specifies to use [javax.image.ImageReader] implementations only.
    * The javax.image.ImageReader to use will be detected by the JDK based on the stream contents.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader withJavaxImageReaders() {
      this.readers = Collections.singletonList(new ImageIOReader());
      return this;
   }

   /**
    * Specifies to use the given [javax.image.ImageReader] implementations only.
    *
    * @return this loader for method chaining
    */
   public ImmutableImageLoader withJavaxImageReaders(List<javax.imageio.ImageReader> readers) {
      this.readers = Collections.singletonList(new ImageIOReader(readers));
      return this;
   }

   public ImmutableImageLoader withClassLoader(ClassLoader classloader) {
      this.classloader = classloader;
      return this;
   }

   public ImmutableImage fromBytes(byte[] bytes) throws IOException {
      return load(new ByteArrayImageSource(bytes));
   }

   public ImmutableImage fromFile(File file) throws IOException {
      if (!file.exists()) throw new FileNotFoundException(file.toString());
      return load(new FileImageSource(file));
   }

   public ImmutableImage fromFile(String file) throws IOException {
      return fromFile(new File(file));
   }

   public ImmutableImage fromPath(Path path) throws IOException {
      return fromFile(path.toFile());
   }

   /**
    * Rewrites the given file in place, stripping any embedded metadata (such as EXIF) from it.
    *
    * <p>The image is decoded and then re-encoded using the default writer for its detected format.
    * Scrimage's writers emit only pixel data, so the rewritten file contains no EXIF, IPTC, or XMP
    * metadata. If the source carries an EXIF orientation tag, the orientation is baked into the
    * pixels before the metadata is discarded (subject to {@link #detectOrientation(boolean)}), so
    * the visible image is unchanged.
    *
    * <p>The new bytes are first written to a temporary file in the same directory and then moved
    * over the original, so a failure mid-write does not corrupt the source file.
    *
    * <p>Supported formats are PNG, JPEG, and GIF. WEBP is not supported by scrimage-core.
    *
    * @param file the image file to rewrite without metadata
    * @return the same file, now stripped of metadata
    * @throws IOException if the file is missing, its format cannot be detected, or the format is
    *                     not supported for stripping
    */
   public File stripMetadata(File file) throws IOException {
      if (!file.exists()) throw new FileNotFoundException(file.toString());

      Format format;
      try (InputStream in = Files.newInputStream(file.toPath())) {
         format = FormatDetector.detect(in)
            .orElseThrow(() -> new IOException("Could not detect image format of " + file));
      }

      ImageWriter writer;
      switch (format) {
         case PNG:
            writer = new PngWriter();
            break;
         case JPEG:
            writer = JpegWriter.Default;
            break;
         case GIF:
            writer = GifWriter.Default;
            break;
         default:
            throw new IOException("Stripping metadata is not supported for format " + format);
      }

      // Decode first (applying orientation per this loader's config) before touching the original.
      ImmutableImage image = fromFile(file);

      File dir = file.getAbsoluteFile().getParentFile();
      File tmp = File.createTempFile("scrimage-strip", ".tmp", dir);
      try {
         try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
            writer.write(image, ImageMetadata.empty, out);
         }
         Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
      } finally {
         Files.deleteIfExists(tmp.toPath());
      }
      return file;
   }

   public ImmutableImage fromResource(String resource) throws IOException {
      try (InputStream in = getClass().getResourceAsStream(resource)) {
         if (in == null)
            throw new IOException("Could not locate resource: " + resource);
         return fromStream(in);
      }
   }

   public ImmutableImage fromUrl(URL url) throws IOException {
      URLConnection connection = url.openConnection();
      connection.setConnectTimeout(5000);
      connection.setReadTimeout(5000);
      try (InputStream input = connection.getInputStream()) {
         return fromStream(input);
      }
   }

   /**
    * Configures this loader to read from the provided input stream.
    * The stream should be closed by the caller after this method has returned.
    *
    * @return the loaded ImmutableImage read from the input stream
    */
   public ImmutableImage fromStream(InputStream in) throws IOException {
      if (in == null)
         throw new IOException("Input stream is null");
      return load(new InputStreamImageSource(in));
   }

   /**
    * Creates an {@link ImmutableImage} from a PyTorch-style tensor stored as a flat int array.
    *
    * <p>The tensor must be in CHW (channel, height, width) order with pixel values in the range
    * 0–255. Supported channel counts are 1 (grayscale), 3 (RGB), and 4 (RGBA).
    *
    * <p>The resulting image type is {@link BufferedImage#TYPE_INT_ARGB} for 4-channel tensors,
    * {@link BufferedImage#TYPE_INT_RGB} for 1- or 3-channel tensors, unless overridden via
    * {@link #type(int)}.
    *
    * @param data   flat tensor data in CHW order, values 0–255
    * @param width  image width (W dimension)
    * @param height image height (H dimension)
    * @return a new {@link ImmutableImage}
    * @throws IllegalArgumentException if the channel count is not 1, 3, or 4, or if the data
    *                                  length does not match width × height × channels
    */
   public ImmutableImage fromTorchTensor(int[] data, int width, int height) {
      int numPixels = width * height;
      if (numPixels == 0)
         throw new IllegalArgumentException("width and height must both be greater than zero");
      if (data.length % numPixels != 0)
         throw new IllegalArgumentException(
            "Data length " + data.length + " is not divisible by width × height (" + numPixels + ")");
      int channels = data.length / numPixels;
      if (channels != 1 && channels != 3 && channels != 4)
         throw new IllegalArgumentException(
            "Tensor must have 1, 3, or 4 channels but has " + channels);

      int defaultType = channels == 4 ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
      int imageType = type > 0 ? type : defaultType;
      BufferedImage buffered = new BufferedImage(width, height, imageType);

      int[] argb = new int[numPixels];
      if (channels == 1) {
         for (int i = 0; i < numPixels; i++) {
            int v = clamp(data[i]);
            argb[i] = (255 << 24) | (v << 16) | (v << 8) | v;
         }
      } else if (channels == 3) {
         int gOffset = numPixels;
         int bOffset = 2 * numPixels;
         for (int i = 0; i < numPixels; i++) {
            int r = clamp(data[i]);
            int g = clamp(data[gOffset + i]);
            int b = clamp(data[bOffset + i]);
            argb[i] = (255 << 24) | (r << 16) | (g << 8) | b;
         }
      } else {
         int gOffset = numPixels;
         int bOffset = 2 * numPixels;
         int aOffset = 3 * numPixels;
         for (int i = 0; i < numPixels; i++) {
            int r = clamp(data[i]);
            int g = clamp(data[gOffset + i]);
            int b = clamp(data[bOffset + i]);
            int a = clamp(data[aOffset + i]);
            argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
         }
      }
      FastRgb.setRGB(buffered, 0, 0, width, height, argb);

      return ImmutableImage.wrapAwt(buffered);
   }

   /**
    * Creates an {@link ImmutableImage} from a PyTorch-style tensor stored as a flat float array.
    *
    * <p>The tensor must be in CHW (channel, height, width) order with pixel values in the range
    * 0.0–1.0. Values outside this range are clamped. Supported channel counts are 1 (grayscale),
    * 3 (RGB), and 4 (RGBA).
    *
    * <p>The resulting image type is {@link BufferedImage#TYPE_INT_ARGB} for 4-channel tensors,
    * {@link BufferedImage#TYPE_INT_RGB} for 1- or 3-channel tensors, unless overridden via
    * {@link #type(int)}.
    *
    * @param data   flat tensor data in CHW order, values 0.0–1.0
    * @param width  image width (W dimension)
    * @param height image height (H dimension)
    * @return a new {@link ImmutableImage}
    * @throws IllegalArgumentException if the channel count is not 1, 3, or 4, or if the data
    *                                  length does not match width × height × channels
    */
   public ImmutableImage fromTorchTensor(float[] data, int width, int height) {
      int[] intData = new int[data.length];
      for (int i = 0; i < data.length; i++) {
         intData[i] = Math.round(data[i] * 255f);
      }
      return fromTorchTensor(intData, width, height);
   }

   private static int clamp(int value) {
      return Math.max(0, Math.min(255, value));
   }

   /**
    * Returns the width and height of the image in the given bytes without decoding its pixels,
    * where its reader can read them from the format's header (the javax.imageio formats, PNG,
    * and WebP with scrimage-webp); other formats are decoded to be measured.
    *
    * <p>The result is the size {@link #fromBytes} would load: the {@link #sourceRegion} is
    * applied, and the sides are swapped when {@link #detectOrientation} would turn the image a
    * quarter turn.
    */
   public Dimension dimensionsFromBytes(byte[] bytes) throws IOException {
      return dimensions(new ByteArrayImageSource(bytes));
   }

   /** As {@link #dimensionsFromBytes}, reading the image from the given file. */
   public Dimension dimensionsFromFile(File file) throws IOException {
      if (!file.exists()) throw new FileNotFoundException(file.toString());
      return dimensions(new FileImageSource(file));
   }

   /** As {@link #dimensionsFromBytes}, reading the image from the given path. */
   public Dimension dimensionsFromPath(Path path) throws IOException {
      return dimensionsFromFile(path.toFile());
   }

   /**
    * As {@link #dimensionsFromBytes}, reading the image from the given stream.
    * The stream should be closed by the caller after this method has returned.
    */
   public Dimension dimensionsFromStream(InputStream in) throws IOException {
      if (in == null)
         throw new IOException("Input stream is null");
      return dimensions(new InputStreamImageSource(in));
   }

   /** As {@link #dimensionsFromBytes}, reading the image from the given source. */
   public Dimension dimensions(ImageSource source) throws IOException {

      ImageSource cached = new CachedImageSource(source);
      Dimension stored;
      if (readers.isEmpty())
         stored = ImageReaders.dimensions(cached, classloader);
      else
         stored = ImageReaders.dimensions(cached, readers);

      int width = stored.getX();
      int height = stored.getY();
      if (rectangle != null) {
         // javax.imageio clips a source region to the image's bounds in the same way.
         Rectangle region = rectangle.intersection(new Rectangle(0, 0, width, height));
         if (region.isEmpty())
            throw new IOException("The source region " + rectangle + " lies outside the image's bounds " + width + "x" + height);
         width = region.width;
         height = region.height;
      }

      // load() reorients from the metadata it associates, so it needs both settings.
      if (metadata && reorientate && OrientationTools.swapsDimensions(ImageMetadata.load(cached))) {
         return new Dimension(height, width);
      }
      return new Dimension(width, height);
   }

   public ImmutableImage load(ImageSource source) throws IOException {

      ImageSource cached = new CachedImageSource(source);
      ImmutableImage image;
      if (readers.isEmpty())
         image = ImageReaders.read(cached, rectangle, classloader);
      else
         image = ImageReaders.read(cached, rectangle, readers);

      if (type > 0 && type != image.getType()) {
         image = image.copy(type);
      }

      if (metadata) {
         ImageMetadata metadata = ImageMetadata.load(cached);
         image = image.associateMetadata(metadata);
      }

      if (reorientate) {
         image = OrientationTools.reorient(image, image.getMetadata());
      }

      return image;
   }
}
