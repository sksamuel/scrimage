package com.sksamuel.scrimage.webp;

import com.sksamuel.scrimage.Dimension;

/**
 * Reads a WebP's canvas size from its RIFF header, as laid out in RFC 9649 (WebP Image Format).
 */
class WebpHeader {

   /** RIFF header (12 bytes), then the first chunk's FourCC and size (8 bytes). */
   private static final int CHUNK_DATA = 20;

   static boolean isWebp(byte[] bytes) {
      return bytes != null && bytes.length >= 16 && fourCC(bytes, 0).equals("RIFF") && fourCC(bytes, 8).equals("WEBP");
   }

   /**
    * The canvas size stated by the first chunk, or null where the chunk is of no kind known here or too short to
    * hold its size.
    */
   static Dimension dimensions(byte[] bytes) {
      switch (fourCC(bytes, 12)) {
         case "VP8X":
            // Extended format: 24-bit little-endian canvas width minus one, then height minus one, after
            // 4 bytes of flags and reserved bits.
            if (bytes.length < CHUNK_DATA + 10) return null;
            return new Dimension(1 + uint24(bytes, CHUNK_DATA + 4), 1 + uint24(bytes, CHUNK_DATA + 7));
         case "VP8L": {
            // Lossless: a 0x2f signature byte, then 14 bits of width minus one and 14 bits of height minus one.
            if (bytes.length < CHUNK_DATA + 5 || (bytes[CHUNK_DATA] & 0xff) != 0x2f) return null;
            int bits = uint32(bytes, CHUNK_DATA + 1);
            return new Dimension(1 + (bits & 0x3fff), 1 + ((bits >>> 14) & 0x3fff));
         }
         case "VP8 ":
            // Lossy: a 3-byte frame tag and the 9d 01 2a start code, then 16-bit width and height whose top
            // two bits are a scale the decoder does not apply.
            if (bytes.length < CHUNK_DATA + 10 ||
               (bytes[CHUNK_DATA + 3] & 0xff) != 0x9d ||
               (bytes[CHUNK_DATA + 4] & 0xff) != 0x01 ||
               (bytes[CHUNK_DATA + 5] & 0xff) != 0x2a) return null;
            return new Dimension(uint16(bytes, CHUNK_DATA + 6) & 0x3fff, uint16(bytes, CHUNK_DATA + 8) & 0x3fff);
         default:
            return null;
      }
   }

   private static String fourCC(byte[] bytes, int offset) {
      if (bytes.length < offset + 4) return "";
      return new String(bytes, offset, 4, java.nio.charset.StandardCharsets.US_ASCII);
   }

   private static int uint16(byte[] bytes, int offset) {
      return (bytes[offset] & 0xff) | (bytes[offset + 1] & 0xff) << 8;
   }

   private static int uint24(byte[] bytes, int offset) {
      return uint16(bytes, offset) | (bytes[offset + 2] & 0xff) << 16;
   }

   private static int uint32(byte[] bytes, int offset) {
      return uint24(bytes, offset) | (bytes[offset + 3] & 0xff) << 24;
   }
}
