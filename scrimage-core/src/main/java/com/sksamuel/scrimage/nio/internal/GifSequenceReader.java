package com.sksamuel.scrimage.nio.internal;

import com.sksamuel.scrimage.DisposeMethod;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Class GifDecoder - Decodes a GIF file into one or more frames.
 *
 * Example:
 *
 * <pre>
 * {@code
 *    GifDecoder d = new GifDecoder();
 *    d.read("sample.gif");
 *    int n = d.getFrameCount();
 *    for (int i = 0; i < n; i++) {
 *       BufferedImage frame = d.getFrame(i);  // frame i
 *       int t = d.getDelay(i);  // display duration of frame in milliseconds
 *       // do something with frame
 *    }
 * }
 * </pre>
 * No copyright asserted on the source code of this class.  May be used for
 * any purpose, however, refer to the Unisys LZW patent for any additional
 * restrictions.  Please forward any corrections to questions at fmsware.com.
 *
 * @author Kevin Weiner, FM Software; LZW decoder adapted from John Cristy's ImageMagick.
 * @version 1.03 November 2003
 *
 */
public class GifSequenceReader {

   /**
    * File read status: No errors.
    */
   public static final int STATUS_OK = 0;

   /**
    * File read status: Error decoding file (may be partially decoded)
    */
   public static final int STATUS_FORMAT_ERROR = 1;

   /**
    * File read status: Unable to open source.
    */
   public static final int STATUS_OPEN_ERROR = 2;

   protected BufferedInputStream in;
   protected int status;

   protected int width; // full image width
   protected int height; // full image height
   protected boolean gctFlag; // global color table used
   protected int gctSize; // size of global color table
   protected int loopCount = 1; // iterations; 0 = repeat forever

   protected int[] gct; // global color table
   protected int[] lct; // local color table
   protected int[] act; // active color table

   protected int bgIndex; // background color index
   protected int bgColor; // background color
   protected int lastBgColor; // previous bg color
   protected int pixelAspect; // pixel aspect ratio

   protected boolean lctFlag; // local color table flag
   protected boolean interlace; // interlace flag
   protected int lctSize; // local color table size

   protected int ix, iy, iw, ih; // current image rectangle
   protected Rectangle lastRect; // last image rect
   protected BufferedImage image; // current frame
   protected BufferedImage lastImage; // previous frame

   protected byte[] block = new byte[256]; // current data block
   protected int blockSize = 0; // block size

   // -1 means "no do-not-dispose frame seen yet"; distinguishing this from a
   // legitimate index 0 matters for restore-to-previous (see setPixels).
   protected int frameIndexWithLastDoNotDispose = -1;
   // last graphic control extension info
   // 0=no action; 1=leave in place; 2=restore to bg; 3=restore to prev
   protected int dispose = 0;
   // The disposal code of the PREVIOUS frame. Per the GIF spec a frame's disposal
   // method describes what to do with the canvas after that frame is shown, before
   // the next frame is composited - so building frame N's canvas must consult frame
   // N-1's disposal, not frame N's.
   protected int lastDispose = 0;
   protected boolean transparency = false; // use transparent color
   protected int delay = 0; // delay in milliseconds
   protected int transIndex; // transparent color index

   protected static final int MaxStackSize = 4096;
   // max decoder pixel stack size

   /**
    * The largest array the JVM will allocate, allowing for the header words some
    * VMs reserve. Any pixel count above this cannot be allocated at all.
    */
   private static final long MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

   /**
    * The default maximum number of pixels (width * height) accepted for the logical
    * screen, and for any single frame, before a GIF is rejected as malformed.
    *
    * Every frame is materialised as a TYPE_INT_ARGB BufferedImage, so a frame costs
    * four bytes per pixel; this default therefore caps a single frame at roughly
    * 358MB. It is the same limit Pillow has long used for its decompression bomb
    * check, and is far above any real world animated GIF, whose frames are measured
    * in megapixels rather than gigapixels.
    *
    * @see #setMaxPixels(long)
    */
   public static final long DEFAULT_MAX_PIXELS = 89_478_485L;

   private long maxPixels = DEFAULT_MAX_PIXELS;

   /**
    * The maximum number of pixels decoded across ALL frames, or 0 to derive it from the
    * input size, see {@link #setMaxTotalPixels(long)}.
    */
   private long maxTotalPixels = 0;

   // length of the encoded GIF being read, used to derive the default total pixel budget
   private long inputLength;
   // logical screen pixels materialised so far (one full-screen ARGB image per frame)
   private long decodedPixels;

   // LZW decoder working arrays
   protected short[] prefix;
   protected byte[] suffix;
   protected byte[] pixelStack;
   protected byte[] pixels;

   protected List<GifFrame> frames; // frames read from current file
   protected int frameCount;
   protected byte[] source; // the encoded GIF exactly as it was read

   /**
    * Returns the maximum number of pixels accepted for the logical screen or for a
    * single frame.
    */
   public long getMaxPixels() {
      return maxPixels;
   }

   /**
    * Sets the maximum number of pixels (width * height) accepted for the logical
    * screen, and for any single frame. A GIF declaring more than this is rejected
    * with STATUS_FORMAT_ERROR rather than the allocation being attempted, which
    * stops a tiny crafted file from exhausting the heap.
    *
    * Raise this only if you have a genuine need to decode unusually large GIFs and
    * have sized the heap to match.
    *
    * @param maxPixels the new limit, which must be positive
    */
   public void setMaxPixels(long maxPixels) {
      if (maxPixels < 1)
         throw new IllegalArgumentException("maxPixels must be positive but was " + maxPixels);
      this.maxPixels = maxPixels;
   }

   /**
    * Returns the maximum number of pixels decoded across all frames, or 0 if the limit
    * is derived from the input size (the default).
    */
   public long getMaxTotalPixels() {
      return maxTotalPixels;
   }

   /**
    * Sets the maximum number of pixels (logical screen width * height, summed over every
    * frame) that may be decoded from one GIF. Every frame is materialised as a full
    * logical-screen TYPE_INT_ARGB image, so this bounds the memory held by the decoded
    * frames, which {@link #setMaxPixels(long)} alone does not: a few hundred bytes of 1x1
    * frames on a large logical screen would otherwise demand gigabytes.
    *
    * By default (0) the budget is derived from the input: {@link #getMaxPixels()} plus
    * MaxStackSize (4096) pixels per encoded byte, the same expansion bound used to reject
    * implausible individual frames.
    *
    * @param maxTotalPixels the new limit, which must be positive, or 0 to restore the default
    */
   public void setMaxTotalPixels(long maxTotalPixels) {
      if (maxTotalPixels < 0)
         throw new IllegalArgumentException("maxTotalPixels must not be negative but was " + maxTotalPixels);
      this.maxTotalPixels = maxTotalPixels;
   }

   private long totalPixelBudget() {
      if (maxTotalPixels > 0) return maxTotalPixels;
      long perByte = inputLength > Long.MAX_VALUE / MaxStackSize ? Long.MAX_VALUE : inputLength * MaxStackSize;
      return perByte > Long.MAX_VALUE - maxPixels ? Long.MAX_VALUE : maxPixels + perByte;
   }

   static class GifFrame {
      public GifFrame(BufferedImage im, int del, int disposeMethod) {
         image = im;
         delay = del;
         this.disposeMethod = disposeMethod;
      }
      public BufferedImage image;
      public int delay;
      public int disposeMethod;
   }

   /**
    * Gets display duration for specified frame.
    *
    * @param n int index of frame
    * @return delay in milliseconds
    */
   public int getDelay(int n) {
      //
      delay = -1;
      if ((n >= 0) && (n < frameCount)) {
         delay = frames.get(n).delay;
      }
      return delay;
   }

   /**
    * Gets dispose method for specified frame.
    *
    * @param n int index of frame
    * @return DisposeMethod enum for given frame
    */
   public DisposeMethod getDisposeMethod(int n) {
      //
      dispose = 0;
      if ((n >= 0) && (n < frameCount)) {
         dispose = frames.get(n).disposeMethod;
      }
      return DisposeMethod.getDisposeMethodFromId(dispose);
   }

   /**
    * Gets the number of frames read from file.
    * @return frame count
    */
   public int getFrameCount() {
      return frameCount;
   }

   /**
    * Gets the first (or only) image read.
    *
    * @return BufferedImage containing first frame, or null if none.
    */
   public BufferedImage getImage() {
      return getFrame(0);
   }

   /**
    * Gets the "Netscape" iteration count, if any.
    * A count of 0 means repeat indefinitiely.
    *
    * @return iteration count if one was specified, else 1.
    */
   public int getLoopCount() {
      return loopCount;
   }

   /**
    * Creates new frame image from current data (and previous
    * frames as specified by their disposition codes).
    */
   protected void setPixels() {
      // expose destination image's pixels as int array
      int[] dest =
         ((DataBufferInt) image.getRaster().getDataBuffer()).getData();

      // fill in starting image contents based on the PREVIOUS frame's dispose code
      if (lastDispose > 0) {
         if (lastDispose == 3) {
            // use the last image with a 'doNotDispose' code
            if (frameIndexWithLastDoNotDispose >= 0) {
               lastImage = getFrame(frameIndexWithLastDoNotDispose);
            } else {
               lastImage = null;
            }
         }

         if (lastImage != null) {
            int[] prev =
               ((DataBufferInt) lastImage.getRaster().getDataBuffer()).getData();
            System.arraycopy(prev, 0, dest, 0, dest.length);
            // copy pixels

            if (lastDispose == 2) {
               // fill last image rect area with background color
               Graphics2D g = image.createGraphics();
               try {
                  Color c = null;
                  if (transparency) {
                     c = new Color(0, 0, 0, 0); 	// assume background is transparent
                  } else {
                     c = new Color(lastBgColor); // use given background color
                  }
                  g.setColor(c);
                  g.setComposite(AlphaComposite.Src); // replace area
                  g.fill(lastRect);
               } finally {
                  g.dispose();
               }
            }
         }
      }

      // copy each source line to the appropriate place in the destination
      int pass = 1;
      int inc = 8;
      int iline = 0;
      for (int i = 0; i < ih; i++) {
         int line = i;
         if (interlace) {
            // Keep advancing passes until one yields a row inside the frame. For frames
            // shorter than 5 rows a pass can be empty (pass 2 = rows 4,12,.. for ih <= 4;
            // pass 3 = rows 2,6,.. for ih <= 2); advancing only one pass per source row
            // consumed a row for the empty pass and wrote it past the frame's edge.
            while (iline >= ih && pass < 4) {
               pass++;
               switch (pass) {
                  case 2 :
                     iline = 4;
                     break;
                  case 3 :
                     iline = 2;
                     inc = 4;
                     break;
                  case 4 :
                     iline = 1;
                     inc = 2;
               }
            }
            line = iline;
            iline += inc;
         }
         line += iy;
         if (line < height) {
            int k = line * width;
            int dx = k + ix; // start of line in dest
            int dlim = dx + iw; // end of dest line
            if ((k + width) < dlim) {
               dlim = k + width; // past dest edge
            }
            int sx = i * iw; // start of line in source
            while (dx < dlim) {
               // map color and insert in destination
               int index = ((int) pixels[sx++]) & 0xff;
               int c = act[index];
               if (c != 0) {
                  dest[dx] = c;
               }
               dx++;
            }
         }
      }
   }

   /**
    * Gets the image contents of frame n.
    *
    * @return BufferedImage representation of frame, or null if n is invalid.
    */
   public BufferedImage getFrame(int n) {
      BufferedImage im = null;
      if ((n >= 0) && (n < frameCount)) {
         im = frames.get(n).image;
      }
      return im;
   }

   /**
    * Gets image size.
    *
    * @return GIF image dimensions
    */
   public Dimension getFrameSize() {
      return new Dimension(width, height);
   }

   /**
    * Gets the gif image bytes exactly as they were read, so per-frame delays,
    * disposal methods, loop count and any extensions are all preserved.
    * Previously this re-encoded the decoded frames through GifSequenceWriter,
    * which forced every frame's disposal to "none" and applied frame 0's delay
    * to all frames.
    *
    * @return a copy of the GIF bytes that were read
    * @throws IOException if no GIF has been read
    */
   public byte[] bytes() throws IOException {
      if (source == null) {
         throw new IOException("No GIF has been read");
      }
      return source.clone();
   }

   /**
    * Reads GIF image from stream
    *
    * @param is BufferedInputStream containing GIF file.
    * @return read status code (0 = no errors)
    */
   public int read(BufferedInputStream is) {
      return read((InputStream) is);
   }

   /**
    * Reads GIF image from stream
    *
    * @param is InputStream containing GIF file.
    * @return read status code (0 = no errors)
    */
   public int read(InputStream is) {
      init();
      if (is != null) {
         // Buffer the whole source up front so that in.available() reports exactly how
         // many bytes are left. A stream that has not been fully buffered - a socket,
         // say - reports only what happens to have arrived, and remainingBytes() is
         // what stops a frame from declaring more pixels than the compressed data
         // could possibly expand to. The caller already holds the encoded GIF, and
         // every decoded frame is larger than the file it came from, so buffering it
         // costs nothing meaningful.
         try {

            source = is.readAllBytes();
            inputLength = source.length;
            in = new BufferedInputStream(new ByteArrayInputStream(source));

            readHeader();
            if (!err()) {
               readContents();
               if (frameCount < 0) {
                  status = STATUS_FORMAT_ERROR;
               }
            }
         } catch (IOException e) {
            status = STATUS_OPEN_ERROR;
         }
         // Only close if we actually had a stream — the null branch
         // sets STATUS_OPEN_ERROR and used to fall through to is.close()
         // which then NPE'd, defeating the null check.
         try {
            is.close();
         } catch (IOException e) {
         }
      } else {
         status = STATUS_OPEN_ERROR;
      }
      return status;
   }

   /**
    * Reads GIF file from specified file/URL source
    * (URL assumed if name contains ":/" or "file:")
    *
    * @param name String containing source
    * @return read status code (0 = no errors)
    */
   public int read(String name) {
      status = STATUS_OK;
      try {
         name = name.trim();
         // Only the scheme check is case insensitive; the path itself must keep its case or
         // a file called MixedCase.GIF cannot be opened on a case-sensitive filesystem.
         String lower = name.toLowerCase();
         if ((lower.indexOf("file:") >= 0) ||
            (lower.indexOf(":/") > 0)) {
            URL url = new URL(name);
            in = new BufferedInputStream(url.openStream());
         } else {
            in = new BufferedInputStream(new FileInputStream(name));
         }
         status = read(in);
      } catch (IOException e) {
         status = STATUS_OPEN_ERROR;
      }

      return status;
   }

   /**
    * Decodes LZW image data into pixel array.
    * Adapted from John Cristy's ImageMagick.
    */
   protected void decodeImageData() {
      int NullCode = -1;
      int npix = iw * ih;
      int available,
         clear,
         code_mask,
         code_size,
         end_of_information,
         in_code,
         old_code,
         bits,
         code,
         count,
         i,
         datum,
         data_size,
         first,
         top,
         bi,
         pi;

      if ((pixels == null) || (pixels.length < npix)) {
         pixels = new byte[npix]; // allocate new pixel array
      }
      if (prefix == null) prefix = new short[MaxStackSize];
      if (suffix == null) suffix = new byte[MaxStackSize];
      if (pixelStack == null) pixelStack = new byte[MaxStackSize + 1];

      //  Initialize GIF data stream decoder.

      data_size = read();
      // GIF LZW codes are at most 12 bits wide, so the minimum code size must be at
      // most 11 (the spec allows 2..8). prefix/suffix hold MaxStackSize (4096) entries;
      // a larger code size would index past them and escape as an
      // ArrayIndexOutOfBoundsException rather than a format error.
      if (data_size < 1 || data_size > 11) {
         status = STATUS_FORMAT_ERROR;
         return;
      }
      clear = 1 << data_size;
      end_of_information = clear + 1;
      available = clear + 2;
      old_code = NullCode;
      code_size = data_size + 1;
      code_mask = (1 << code_size) - 1;
      for (code = 0; code < clear; code++) {
         prefix[code] = 0;
         suffix[code] = (byte) code;
      }

      //  Decode GIF pixel stream.

      datum = bits = count = first = top = pi = bi = 0;

      for (i = 0; i < npix;) {
         if (top == 0) {
            if (bits < code_size) {
               //  Load bytes until there are enough bits for a code.
               if (count == 0) {
                  // Read a new data block.
                  count = readBlock();
                  if (count <= 0)
                     break;
                  bi = 0;
               }
               datum += (((int) block[bi]) & 0xff) << bits;
               bits += 8;
               bi++;
               count--;
               continue;
            }

            //  Get the next code.

            code = datum & code_mask;
            datum >>= code_size;
            bits -= code_size;

            //  Interpret the code

            if ((code > available) || (code == end_of_information))
               break;
            if (code == clear) {
               //  Reset decoder.
               code_size = data_size + 1;
               code_mask = (1 << code_size) - 1;
               available = clear + 2;
               old_code = NullCode;
               continue;
            }
            if (old_code == NullCode) {
               pixelStack[top++] = suffix[code];
               old_code = code;
               first = code;
               continue;
            }
            in_code = code;
            if (code == available) {
               pixelStack[top++] = (byte) first;
               code = old_code;
            }
            while (code > clear) {
               // A valid code expands to at most MaxStackSize pixels. Corrupt data can make the
               // prefix chain cycle (codes left over from earlier frames or out of order), which
               // used to run past pixelStack and escape as an ArrayIndexOutOfBoundsException.
               if (top >= MaxStackSize) {
                  status = STATUS_FORMAT_ERROR;
                  return;
               }
               pixelStack[top++] = suffix[code];
               code = prefix[code];
            }
            if (top >= MaxStackSize) {
               status = STATUS_FORMAT_ERROR;
               return;
            }
            first = ((int) suffix[code]) & 0xff;

            //  Add a new string to the string table,

            if (available >= MaxStackSize) {
               pixelStack[top++] = (byte) first;
               continue;
            }
            pixelStack[top++] = (byte) first;
            prefix[available] = (short) old_code;
            suffix[available] = (byte) first;
            available++;
            if (((available & code_mask) == 0)
               && (available < MaxStackSize)) {
               code_size++;
               code_mask += available;
            }
            old_code = in_code;
         }

         //  Pop a pixel off the pixel stack.

         top--;
         pixels[pi++] = pixelStack[top];
         i++;
      }

      for (i = pi; i < npix; i++) {
         pixels[i] = 0; // clear missing pixels
      }

   }

   /**
    * Returns true if the given declared dimensions can be decoded: both must be
    * positive, and the resulting pixel count must fit both the configured maximum
    * and the largest array the JVM can allocate.
    *
    * A truncated stream makes readShort return -1, so dimensions can legitimately
    * arrive negative, and 65535x65535 overflows an int to a negative pixel count -
    * both of which previously reached new byte[npix] as a NegativeArraySizeException.
    */
   private boolean acceptableDimensions(int w, int h) {
      if (w <= 0 || h <= 0)
         return false;
      long pixels = (long) w * (long) h;
      return pixels <= maxPixels && pixels <= MAX_ARRAY_SIZE;
   }

   /**
    * Returns the number of bytes left in the (fully buffered) input, or 0 if that
    * cannot be determined.
    */
   private int remainingBytes() {
      try {
         return Math.max(in.available(), 0);
      } catch (IOException e) {
         return 0;
      }
   }

   /**
    * Returns true if the compressed data still in the stream could plausibly expand
    * to the given number of pixels.
    *
    * An LZW code here is at most 12 bits wide, so a byte carries two thirds of a
    * code, and a single code expands to at most MaxStackSize pixels. The true
    * ceiling is therefore about 2730 pixels per byte; using MaxStackSize leaves
    * generous headroom while still rejecting the pathological case of a handful of
    * bytes claiming billions of pixels.
    */
   private boolean plausiblePixelCount(long npix) {
      return npix <= (long) remainingBytes() * MaxStackSize;
   }

   /**
    * Returns true if an error was encountered during reading/decoding
    */
   protected boolean err() {
      return status != STATUS_OK;
   }

   /**
    * Initializes or re-initializes reader
    */
   protected void init() {
      status = STATUS_OK;
      frameCount = 0;
      decodedPixels = 0;
      inputLength = 0;
      frames = new ArrayList<>();
      gct = null;
      lct = null;
      source = null;
   }

   /**
    * Reads a single byte from the input stream.
    */
   protected int read() {
      int curByte = 0;
      try {
         curByte = in.read();
      } catch (IOException e) {
         status = STATUS_FORMAT_ERROR;
      }
      return curByte;
   }

   /**
    * Reads next variable length block from input.
    *
    * @return number of bytes stored in "buffer"
    */
   protected int readBlock() {
      blockSize = read();
      int n = 0;
      if (blockSize > 0) {
         try {
            int count = 0;
            while (n < blockSize) {
               count = in.read(block, n, blockSize - n);
               if (count == -1)
                  break;
               n += count;
            }
         } catch (IOException e) {
         }

         if (n < blockSize) {
            status = STATUS_FORMAT_ERROR;
         }
      }
      return n;
   }

   /**
    * Reads color table as 256 RGB integer values
    *
    * @param ncolors int number of colors to read
    * @return int array containing 256 colors (packed ARGB with full alpha)
    */
   protected int[] readColorTable(int ncolors) {
      int nbytes = 3 * ncolors;
      int[] tab = null;
      byte[] c = new byte[nbytes];
      int n = 0;
      try {
         n = in.read(c);
      } catch (IOException e) {
      }
      if (n < nbytes) {
         status = STATUS_FORMAT_ERROR;
      } else {
         tab = new int[256]; // max size to avoid bounds checks
         int i = 0;
         int j = 0;
         while (i < ncolors) {
            int r = ((int) c[j++]) & 0xff;
            int g = ((int) c[j++]) & 0xff;
            int b = ((int) c[j++]) & 0xff;
            tab[i++] = 0xff000000 | (r << 16) | (g << 8) | b;
         }
      }
      return tab;
   }

   /**
    * Main file parser.  Reads GIF content blocks.
    */
   protected void readContents() {
      // read GIF file content blocks
      boolean done = false;
      while (!(done || err())) {
         int code = read();
         switch (code) {

            case 0x2C : // image separator
               readImage();
               break;

            case 0x21 : // extension
               code = read();
               switch (code) {
                  case 0xf9 : // graphics control extension
                     readGraphicControlExt();
                     break;

                  case 0xff : // application extension
                     readBlock();
                     String app = "";
                     for (int i = 0; i < 11; i++) {
                        app += (char) block[i];
                     }
                     if (app.equals("NETSCAPE2.0")) {
                        readNetscapeExt();
                     }
                     else
                        skip(); // don't care
                     break;

                  default : // uninteresting extension
                     skip();
               }
               break;

            case 0x3b : // terminator
               done = true;
               break;

            case 0x00 : // bad byte, but keep going and see what happens
               break;

            default :
               status = STATUS_FORMAT_ERROR;
         }
      }
   }

   /**
    * Reads Graphics Control Extension values
    */
   protected void readGraphicControlExt() {
      read(); // block size
      int packed = read(); // packed fields
      dispose = (packed & 0x1c) >> 2; // disposal method
      if (dispose == 0) {
         dispose = 1; // elect to keep old image if discretionary
      }
      transparency = (packed & 1) != 0;
      delay = readShort() * 10; // delay in milliseconds
      transIndex = read(); // transparent color index
      read(); // block terminator
   }

   /**
    * Reads GIF file header information.
    */
   protected void readHeader() {
      String id = "";
      for (int i = 0; i < 6; i++) {
         id += (char) read();
      }
      if (!id.startsWith("GIF")) {
         status = STATUS_FORMAT_ERROR;
         return;
      }

      readLSD();
      if (gctFlag && !err()) {
         gct = readColorTable(gctSize);
         // readColorTable returns null (and flags a format error) when the file ends inside
         // the table; dereferencing it escaped AnimatedGifReader as a NullPointerException.
         if (gct == null || err()) {
            status = STATUS_FORMAT_ERROR;
            return;
         }
         bgColor = gct[bgIndex];
      }
   }

   /**
    * Reads next frame image
    */
   protected void readImage() {
      ix = readShort(); // (sub)image position & size
      iy = readShort();
      iw = readShort();
      ih = readShort();

      // As for the logical screen, an unusable or absurd frame rectangle is rejected
      // before anything is sized from it.
      if (!acceptableDimensions(iw, ih)) {
         status = STATUS_FORMAT_ERROR;
         return;
      }

      int packed = read();
      lctFlag = (packed & 0x80) != 0; // 1 - local color table flag
      interlace = (packed & 0x40) != 0; // 2 - interlace flag
      // 3 - sort flag
      // 4-5 - reserved
      lctSize = 2 << (packed & 7); // 6-8 - local color table size

      if (lctFlag) {
         lct = readColorTable(lctSize); // read table
         act = lct; // make local table active
      } else {
         act = gct; // make global table active
         if (bgIndex == transIndex)
            bgColor = 0;
      }
      if (act == null) {
         status = STATUS_FORMAT_ERROR; // no color table defined
         return; // bail before dereferencing act below (a malformed GIF with
                 // no global/local colour table and the transparency flag set
                 // would otherwise NPE here rather than report a format error)
      }

      // A frame cannot contain more pixels than the compressed bytes left in the
      // stream could expand to. Checking this before decodeImageData allocates
      // new byte[iw * ih] is what stops a 35 byte file that declares a 65535x32767
      // frame from demanding a 2GB buffer.
      if (!plausiblePixelCount((long) iw * (long) ih)) {
         status = STATUS_FORMAT_ERROR;
         return;
      }

      // Every frame, however small its own rectangle, is materialised as a full logical
      // screen image below, so the per-frame checks above do not bound the total: a few
      // hundred bytes of 1x1 frames on a 4000x4000 screen demanded 64MB each and exhausted
      // the heap. Charge each frame's screen against a budget for the whole GIF.
      long screenPixels = (long) width * (long) height;
      if (screenPixels > totalPixelBudget() - decodedPixels) {
         status = STATUS_FORMAT_ERROR;
         return;
      }
      decodedPixels += screenPixels;

      // transIndex is read as an unsigned byte (0-255) but the active colour
      // table may hold fewer entries, so guard the index before indexing it.
      boolean applyTransparency = transparency && transIndex < act.length;
      int save = 0;
      if (applyTransparency) {
         save = act[transIndex];
         act[transIndex] = 0; // set transparent color if specified
      }

      if (err()) return;

      decodeImageData(); // decode pixel data
      skip();

      if (err()) return;

      frameCount++;

      // create new image to receive frame data
      image =
         new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);

      setPixels(); // transfer pixel data to image

      // The graphic control extension is optional. When it is present with disposal 0
      // readGraphicControlExt maps it to 1 (keep the previous canvas); do the same when
      // it is absent, otherwise the next frame sees lastDispose == 0 and is composited
      // onto a blank canvas instead of over this one.
      if (dispose == 0) {
         dispose = 1;
      }

      frames.add(new GifFrame(image, delay, dispose)); // add image to frame list

      if (applyTransparency) {
         act[transIndex] = save;
      }
      resetFrame();

   }

   /**
    * Reads Logical Screen Descriptor
    */
   protected void readLSD() {

      // logical screen size
      width = readShort();
      height = readShort();

      // Reject an unusable logical screen before the colour table is read, rather
      // than carrying it as far as new BufferedImage(width, height) in readImage,
      // where it either throws a raw IllegalArgumentException or, for a crafted
      // 65535x32767 screen, tries to allocate 8.6GB.
      if (!acceptableDimensions(width, height)) {
         status = STATUS_FORMAT_ERROR;
         return;
      }

      // packed fields
      int packed = read();
      gctFlag = (packed & 0x80) != 0; // 1   : global color table flag
      // 2-4 : color resolution
      // 5   : gct sort flag
      gctSize = 2 << (packed & 7); // 6-8 : gct size

      bgIndex = read(); // background color index
      pixelAspect = read(); // pixel aspect ratio
   }

   /**
    * Reads Netscape extenstion to obtain iteration count
    */
   protected void readNetscapeExt() {
      do {
         readBlock();
         if (block[0] == 1) {
            // loop count sub-block
            int b1 = ((int) block[1]) & 0xff;
            int b2 = ((int) block[2]) & 0xff;
            loopCount = (b2 << 8) | b1;
         }
      } while ((blockSize > 0) && !err());
   }

   /**
    * Reads next 16-bit value, LSB first
    */
   protected int readShort() {
      // read 16-bit value, LSB first
      return read() | (read() << 8);
   }

   /**
    * Resets frame state for reading next image.
    */
   protected void resetFrame() {
      if (dispose == 1) {
         this.frameIndexWithLastDoNotDispose = frameCount-1;
      }
      lastRect = new Rectangle(ix, iy, iw, ih);
      lastImage = image;
      lastBgColor = bgColor;
      // Remember this frame's disposal so the next frame's setPixels can act on it.
      lastDispose = dispose;
      // These three were previously declared as locals, shadowing the
      // instance fields. The intent is to reset the frame state ready for
      // the next image: per the GIF spec, the graphics control extension
      // is optional, so when a frame omits one the parser must fall back
      // to defaults rather than inheriting the previous frame's values.
      this.dispose = 0;
      this.transparency = false;
      this.delay = 0;
      lct = null;
   }

   /**
    * Skips variable length blocks up to and including
    * next zero length block.
    */
   protected void skip() {
      do {
         readBlock();
      } while ((blockSize > 0) && !err());
   }
}
