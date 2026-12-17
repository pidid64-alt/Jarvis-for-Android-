package kz.jarvis.app

/** Strict path classifier; never treats Screenshots or generic gallery folders as camera captures. */
object ExternalPhotoPolicy {
    private val acceptedFolders = setOf("camera", "opencamera", "google camera")

    fun isCameraDirectory(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val parts = path.replace('\\', '/').lowercase().split('/').filter { it.isNotBlank() }
        return parts.indices.any { index ->
            (parts[index] == "dcim" || parts[index] == "pictures") &&
                parts.getOrNull(index + 1)?.let { it in acceptedFolders } == true
        }
    }
}
