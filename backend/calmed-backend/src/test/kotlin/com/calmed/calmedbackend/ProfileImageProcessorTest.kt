package com.calmed.calmedbackend

import com.calmed.calmedbackend.service.implementation.ProfileImageProcessor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class ProfileImageProcessorTest {
    @TempDir lateinit var dir: Path

    private fun makeImage(name: String, format: String, width: Int, height: Int): Path {
        val source = dir.resolve(name)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().let {
            try {
                it.color = Color.BLUE
                it.fillRect(0, 0, width, height)
            } finally { it.dispose() }
        }
        assertTrue(ImageIO.write(image, format, source.toFile()))
        image.flush()
        return source
    }

    @Test
    fun normalizesRealPngRegardlessOfFileExtension() {
        val source = makeImage("claimed.jpg", "PNG", 3200, 1600)
        val result = ProfileImageProcessor.normalize(source)
        try {
            val bytes = Files.readAllBytes(result)
            assertEquals(0xff, bytes[0].toInt() and 0xff)
            assertEquals(0xd8, bytes[1].toInt() and 0xff)
            assertTrue(bytes.size.toLong() <= ProfileImageProcessor.MAX_STORED_BYTES)
            val image = ImageIO.read(result.toFile())
            assertEquals(1024, image.width)
            assertEquals(512, image.height)
        } finally {
            Files.deleteIfExists(result)
        }
    }

    @Test
    fun rejectsNonImageAndUnsupportedGif() {
        val fake = Files.writeString(dir.resolve("fake.jpg"), "<html>not a photo</html>")
        val gif = makeImage("pretend.jpg", "GIF", 20, 20)
        for (input in listOf(fake, gif)) {
            val failure = assertThrows(ProfileImageProcessor.InvalidImageException::class.java) {
                ProfileImageProcessor.normalize(input)
            }
            assertFalse(failure.isTooLarge())
        }
    }

    @Test
    fun rejectsEmptyAndTruncatedImage() {
        val empty = Files.createFile(dir.resolve("empty.jpg"))
        val real = makeImage("real.jpg", "JPEG", 100, 100)
        val truncated = Files.write(dir.resolve("truncated.jpg"), Files.readAllBytes(real).copyOf(30))
        for (input in listOf(empty, truncated)) {
            assertThrows(ProfileImageProcessor.InvalidImageException::class.java) {
                ProfileImageProcessor.normalize(input)
            }
        }
    }

    @Test
    fun rejectsOversizedUpload() {
        val source = dir.resolve("huge.jpg")
        RandomAccessFile(source.toFile(), "rw").use {
            it.setLength(ProfileImageProcessor.MAX_UPLOAD_BYTES + 1)
        }
        val failure = assertThrows(ProfileImageProcessor.InvalidImageException::class.java) {
            ProfileImageProcessor.normalize(source)
        }
        assertTrue(failure.isTooLarge())
    }

    @Test
    fun rejectsExcessiveResolutionBeforeFullDecode() {
        val source = makeImage("wide.png", "PNG", 9000, 8)
        val failure = assertThrows(ProfileImageProcessor.InvalidImageException::class.java) {
            ProfileImageProcessor.normalize(source)
        }
        assertTrue(failure.isTooLarge())
    }

    @Test
    fun appliesExifOrientationAndDiscardsOriginalMetadata() {
        val source = makeImage("original.jpg", "JPEG", 160, 80)
        val original = Files.readAllBytes(source)
        // EXIF APP1, little-endian TIFF, orientation=6, followed by an identifying metadata marker.
        val exif = byteArrayOf(
            0x45, 0x78, 0x69, 0x66, 0, 0,
            0x49, 0x49, 42, 0, 8, 0, 0, 0,
            1, 0,
            0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
            0, 0, 0, 0
        ) + "PRIVATE_GPS_TEST_MARKER".encodeToByteArray()
        val withExif = ByteArrayOutputStream().also { stream ->
            DataOutputStream(stream).use {
                it.write(original, 0, 2)
                it.writeShort(0xffe1)
                it.writeShort(exif.size + 2)
                it.write(exif)
                it.write(original, 2, original.size - 2)
            }
        }.toByteArray()
        val tagged = Files.write(dir.resolve("tagged.jpg"), withExif)
        val result = ProfileImageProcessor.normalize(tagged)
        try {
            val image = ImageIO.read(result.toFile())
            assertEquals(80, image.width)
            assertEquals(160, image.height)
            val output = String(Files.readAllBytes(result), Charsets.ISO_8859_1)
            assertFalse(output.contains("Exif"))
            assertFalse(output.contains("PRIVATE_GPS_TEST_MARKER"))
        } finally {
            Files.deleteIfExists(result)
        }
    }
}
