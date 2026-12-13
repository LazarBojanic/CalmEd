package com.calmed.calmedbackend.service.implementation

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

class ProfileImageStorage(private val root: Path = Path.of("uploads", "profile")) {
    companion object {
        val allowedExtensions = setOf("jpg", "jpeg", "png", "webp")
        private const val prefix = "/uploads/profile/"
        private val logger = LoggerFactory.getLogger(ProfileImageStorage::class.java)
        private val suffix = Regex("""(?:[0-9]+|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.(?:jpg|jpeg|png|webp)""")

        fun discardStaged(path: Path) {
            try {
                Files.deleteIfExists(path)
            } catch (e: Exception) {
                logger.warn("Failed to remove staged profile image", e)
            }
        }
    }

    private fun owns(userId: UUID, name: String): Boolean =
        name.startsWith("${userId}_") && suffix.matches(name.removePrefix("${userId}_"))

    fun publish(userId: UUID, staged: Path, extension: String): String {
        require(extension in allowedExtensions)
        require(Files.isRegularFile(staged, NOFOLLOW_LINKS) && Files.size(staged) > 0)
        Files.createDirectories(root)
        check(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Invalid profile storage directory" }
        val name = "${userId}_${UUID.randomUUID()}.$extension"
        val target = root.resolve(name)
        var created = false
        try {
            Files.newOutputStream(target, CREATE_NEW, WRITE).use { output ->
                created = true
                Files.newInputStream(staged).use { it.copyTo(output) }
            }
        } catch (e: Exception) {
            if (created) deleteFile(target)
            throw e
        }
        return prefix + name
    }

    fun deleteOwnedUrl(userId: UUID, url: String?) {
        if (url == null || !url.startsWith(prefix)) return
        val name = url.removePrefix(prefix)
        if (!owns(userId, name)) return
        if (Files.isDirectory(root, NOFOLLOW_LINKS)) deleteFile(root.resolve(name))
    }

    fun deleteAll(userId: UUID) {
        try {
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return
            Files.newDirectoryStream(root).use { entries ->
                for (entry in entries) {
                    if (owns(userId, entry.fileName.toString())) deleteFile(entry)
                }
            }
        } catch (e: Exception) {
            logger.warn("Failed to enumerate profile images for account cleanup", e)
        }
    }

    private fun deleteFile(path: Path) {
        try {
            if (Files.isRegularFile(path, NOFOLLOW_LINKS)) Files.deleteIfExists(path)
        } catch (e: Exception) {
            logger.warn("Failed to delete profile image", e)
        }
    }
}
