package com.example.data.scanner

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File

data class MountedStorageDevice(
    val id: String,
    val label: String,
    val subtitle: String,
    val rootDir: File,
    val isPrimary: Boolean,
    val isRemovable: Boolean
)

/**
 * Discovers mounted storage volumes cleanly:
 * - Shows "0" first for primary device storage (/storage/emulated/0)
 * - Lists removable SD cards (/storage/XXXX-XXXX) when available
 * - Deduplicates symlinks and virtual mount aliases (/storage/self, /storage/emulated, /sdcard, etc.)
 */
object StorageVolumeEnumerator {

    private val excludedStorageNames = setOf(
        "self",
        "emulated",
        "enc_emulated",
        "knox-emulated",
        "asec",
        "obb",
        "secure",
        "private"
    )

    fun discoverMountedDevices(context: Context): List<MountedStorageDevice> {
        val candidates = mutableListOf<CandidateVolume>()

        // 1. StorageManager volumes (authoritative on Android)
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        val volumes: List<StorageVolume> = sm?.storageVolumes.orEmpty()
        for (vol in volumes) {
            val dir = resolveVolumeDirectory(vol) ?: continue
            candidates.add(
                CandidateVolume(
                    dir = dir,
                    isPrimary = vol.isPrimary,
                    isRemovable = vol.isRemovable,
                    description = runCatching { vol.getDescription(context) }.getOrNull().orEmpty()
                )
            )
        }

        // 2. Fallback via getExternalFilesDirs(null) -> trim /Android/data/<pkg>/files
        context.getExternalFilesDirs(null).forEachIndexed { idx, appDir ->
            if (appDir != null) {
                val root = extractVolumeRootFromAppDir(appDir)
                if (root != null) {
                    candidates.add(
                        CandidateVolume(
                            dir = root,
                            isPrimary = idx == 0,
                            isRemovable = idx > 0,
                            description = if (idx == 0) "Device Storage" else "SD Card"
                        )
                    )
                }
            }
        }

        // 3. Direct /storage scan skipping symlinks like /storage/self and /storage/emulated
        val primaryExternal = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        if (primaryExternal != null) {
            candidates.add(
                CandidateVolume(
                    dir = primaryExternal,
                    isPrimary = true,
                    isRemovable = false,
                    description = "Device Storage"
                )
            )
        }

        val storageRoot = File("/storage")
        storageRoot.listFiles()?.forEach { child ->
            val name = child.name
            if (name.lowercase() !in excludedStorageNames && child.isDirectory) {
                candidates.add(
                    CandidateVolume(
                        dir = child,
                        isPrimary = false,
                        isRemovable = true,
                        description = "SD Card ($name)"
                    )
                )
            }
        }

        return filterAndOrderVolumes(candidates)
    }

    internal data class CandidateVolume(
        val dir: File,
        val isPrimary: Boolean,
        val isRemovable: Boolean,
        val description: String = ""
    )

    /**
     * Pure filtering + deduplication + ordering logic:
     * - Excludes symlink/alias paths (/storage/self, /sdcard, /storage/emulated/legacy)
     * - Deduplicates by canonical path
     * - Orders primary "0" first, followed by removable SD cards sorted naturally
     */
    internal fun filterAndOrderVolumes(candidates: List<CandidateVolume>): List<MountedStorageDevice> {
        val seenCanonical = LinkedHashMap<String, CandidateVolume>()

        for (cand in candidates) {
            val rawPath = cand.dir.path.trimEnd('/')
            if (isExcludedAliasPath(rawPath)) continue
            if (!cand.dir.exists() || !cand.dir.isDirectory) continue

            val canonical = runCatching { cand.dir.canonicalPath }.getOrDefault(rawPath).trimEnd('/')
            if (isExcludedAliasPath(canonical)) continue

            val existing = seenCanonical[canonical]
            if (existing == null || (!existing.isPrimary && cand.isPrimary)) {
                seenCanonical[canonical] = cand.copy(dir = File(canonical))
            }
        }

        val devices = seenCanonical.entries.map { (canonicalPath, cand) ->
            val name = File(canonicalPath).name
            val primary = cand.isPrimary || canonicalPath.endsWith("/emulated/0") || name == "0"
            if (primary) {
                MountedStorageDevice(
                    id = canonicalPath,
                    label = "0",
                    subtitle = "Device Storage",
                    rootDir = cand.dir,
                    isPrimary = true,
                    isRemovable = false
                )
            } else {
                MountedStorageDevice(
                    id = canonicalPath,
                    label = name.ifBlank { "SD" },
                    subtitle = cand.description.ifBlank { "SD Card ($name)" },
                    rootDir = cand.dir,
                    isPrimary = false,
                    isRemovable = true
                )
            }
        }

        return devices.sortedWith(
            compareByDescending<MountedStorageDevice> { it.isPrimary }
                .thenBy { it.label.lowercase() }
        )
    }

    internal fun isExcludedAliasPath(path: String): Boolean {
        val norm = path.trimEnd('/').lowercase()
        if (norm == "/storage/self" || norm.startsWith("/storage/self/")) return true
        if (norm == "/storage/emulated" || norm == "/storage/emulated/legacy") return true
        if (norm == "/sdcard" || norm == "/mnt/sdcard") return true
        val segments = norm.split('/')
        if (segments.any { it in excludedStorageNames && it != "emulated" }) return true
        return false
    }

    private fun resolveVolumeDirectory(vol: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val d = vol.directory
            if (d != null) return d
        }
        return runCatching {
            val method = StorageVolume::class.java.getMethod("getPathFile")
            method.invoke(vol) as? File
        }.getOrNull()
    }

    private fun extractVolumeRootFromAppDir(appDir: File): File? {
        val path = appDir.absolutePath
        val marker = "/Android/data/"
        val idx = path.indexOf(marker)
        if (idx <= 0) return null
        return File(path.substring(0, idx))
    }

    fun hasAllFilesAccess(context: Context): Boolean =
        com.example.services.permissions.AppPermissions.hasAllFilesAccess(context)
}
