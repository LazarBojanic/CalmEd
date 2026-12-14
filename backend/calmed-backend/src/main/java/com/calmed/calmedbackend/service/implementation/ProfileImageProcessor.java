package com.calmed.calmedbackend.service.implementation;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.FileImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;

/** Only the newly rendered JPEG is returned; original metadata is never copied. */
public final class ProfileImageProcessor {
    public static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;
    public static final long MAX_STORED_BYTES = 2L * 1024 * 1024;
    public static final int MAX_OUTPUT_EDGE = 1024;
    private static final int MAX_INPUT_EDGE = 8192;
    private static final long MAX_INPUT_PIXELS = 32_000_000L;
    private static final float JPEG_QUALITY = 0.80f;

    private ProfileImageProcessor() {}

    public static final class InvalidImageException extends IOException {
        private final boolean tooLarge;

        public InvalidImageException(String message, boolean tooLarge) {
            super(message);
            this.tooLarge = tooLarge;
        }

        public boolean isTooLarge() {
            return tooLarge;
        }
    }

    /** Caller owns the temporary result and must delete it even if publication fails. */
    public static Path normalize(Path source) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || Files.size(source) == 0) {
            throw new InvalidImageException("Image file is empty or invalid", false);
        }
        if (Files.size(source) > MAX_UPLOAD_BYTES) {
            throw new InvalidImageException("Image exceeds 10 MB", true);
        }

        BufferedImage decoded = null;
        BufferedImage rgb = null;
        Path result = null;
        boolean success = false;
        try {
            int orientation;
            try (FileImageInputStream input = new FileImageInputStream(source.toFile())) {
                Iterator<ImageReader> candidates = ImageIO.getImageReaders(input);
                if (!candidates.hasNext()) {
                    throw new InvalidImageException("Invalid or unsupported image format", false);
                }
                ImageReader reader = candidates.next();
                try {
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!format.equals("jpeg") && !format.equals("jpg") && !format.equals("png")) {
                        throw new InvalidImageException("Only JPEG and PNG images are supported", false);
                    }
                    orientation = format.equals("png") ? 1 : readJpegOrientation(source);
                    input.seek(0);
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if (width <= 0 || height <= 0) {
                        throw new InvalidImageException("Invalid image dimensions", false);
                    }
                    if (width > MAX_INPUT_EDGE || height > MAX_INPUT_EDGE
                            || (long) width * height > MAX_INPUT_PIXELS) {
                        throw new InvalidImageException("Image resolution is too large", true);
                    }
                    // Bound the decoded raster before allocating it.
                    int sample = Math.max(1, Math.max(width, height) / MAX_OUTPUT_EDGE);
                    ImageReadParam param = reader.getDefaultReadParam();
                    param.setSourceSubsampling(sample, sample, 0, 0);
                    boolean[] warned = {false};
                    reader.addIIOReadWarningListener((r, warning) -> warned[0] = true);
                    decoded = reader.read(0, param);
                    if (decoded == null || warned[0]) {
                        throw new InvalidImageException("Invalid or damaged image", false);
                    }
                } finally {
                    reader.dispose();
                }
            } catch (InvalidImageException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                // Do not return parser details or user-controlled metadata.
                throw new InvalidImageException("Invalid or damaged image", false);
            }

            rgb = renderRgb(decoded, orientation);
            result = Files.createTempFile("calmed-profile-normalized-", ".jpg");
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("JPEG");
            if (!writers.hasNext()) {
                throw new IOException("JPEG encoder unavailable");
            }
            ImageWriter writer = writers.next();
            try (FileImageOutputStream output = new FileImageOutputStream(result.toFile())) {
                writer.setOutput(output);
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
                // No input metadata, thumbnails, EXIF, GPS, or original file bytes.
                writer.write(null, new IIOImage(rgb, null, null), param);
            } finally {
                writer.dispose();
            }
            long size = Files.size(result);
            if (size == 0 || size > MAX_STORED_BYTES) {
                throw new InvalidImageException("Optimized image exceeds 2 MB", true);
            }
            success = true;
            return result;
        } finally {
            if (rgb != null) rgb.flush();
            if (decoded != null) decoded.flush();
            if (!success && result != null) Files.deleteIfExists(result);
        }
    }

    private static BufferedImage renderRgb(BufferedImage input, int orientation) {
        int w = input.getWidth(), h = input.getHeight();
        boolean swap = orientation >= 5 && orientation <= 8;
        int ow = swap ? h : w, oh = swap ? w : h;
        double scale = Math.min(1.0, (double) MAX_OUTPUT_EDGE / Math.max(ow, oh));
        int outW = Math.max(1, (int) Math.round(ow * scale));
        int outH = Math.max(1, (int) Math.round(oh * scale));
        BufferedImage result = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, outW, outH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.scale((double) outW / ow, (double) outH / oh);
            AffineTransform transform = switch (orientation) {
                case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
                case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
                case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
                case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
                case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
                case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
                case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
                default -> new AffineTransform();
            };
            g.drawImage(input, transform, null);
        } finally {
            g.dispose();
        }
        return result;
    }

    /** Read only orientation (not location or other EXIF tags) from a bounded JPEG APP1 segment. */
    private static int readJpegOrientation(Path source) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(source)))) {
            if (in.readUnsignedShort() != 0xffd8) return 1;
            while (true) {
                if (in.readUnsignedByte() != 0xff) return 1;
                int marker;
                do { marker = in.readUnsignedByte(); } while (marker == 0xff);
                if (marker == 0xda || marker == 0xd9) return 1;
                if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
                int length = in.readUnsignedShort() - 2;
                if (length < 0) return 1;
                if (marker == 0xe1) {
                    byte[] bytes = in.readNBytes(length);
                    if (bytes.length != length) return 1;
                    int value = exifOrientation(bytes);
                    if (value != 0) return value;
                } else {
                    in.skipNBytes(length);
                }
            }
        } catch (EOFException e) {
            return 1;
        }
    }

    /** Return zero for non-EXIF or absent orientation; never follow GPS/other IFD pointers. */
    private static int exifOrientation(byte[] b) {
        if (b.length < 14 || b[0] != 'E' || b[1] != 'x' || b[2] != 'i'
                || b[3] != 'f' || b[4] != 0 || b[5] != 0) return 0;
        ByteBuffer tiff = ByteBuffer.wrap(b, 6, b.length - 6).slice();
        int order = tiff.getShort(0) & 0xffff;
        if (order == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
        else if (order != 0x4d4d) return 0;
        if ((tiff.getShort(2) & 0xffff) != 42) return 0;
        long offset = tiff.getInt(4) & 0xffffffffL;
        if (offset < 8 || offset > tiff.limit() - 2L) return 0;
        int count = tiff.getShort((int) offset) & 0xffff;
        for (int i = 0; i < count; i++) {
            long entry = offset + 2L + 12L * i;
            if (entry > tiff.limit() - 12L) return 0;
            int e = (int) entry;
            if ((tiff.getShort(e) & 0xffff) == 0x0112
                    && (tiff.getShort(e + 2) & 0xffff) == 3 && tiff.getInt(e + 4) == 1) {
                int value = tiff.getShort(e + 8) & 0xffff;
                return value >= 1 && value <= 8 ? value : 0;
            }
        }
        return 0;
    }
}
