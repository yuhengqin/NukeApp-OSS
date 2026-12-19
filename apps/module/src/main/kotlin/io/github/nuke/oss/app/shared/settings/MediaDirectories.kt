package io.github.nuke.oss.app.shared.settings

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException

internal enum class MediaCategory(val path: String) {
    VIDEO("Movies/douyin"), IMAGE("Pictures/douyin"), AUDIO("Music/douyin"), STICKER("Pictures/douyin/comment");

    val preference get() = "media.custom." + name.lowercase()
    val localTree get() = "local.media.tree." + name.lowercase()
}

// The switch travels with a configuration. Only this host installation can supply the corresponding tree.
internal sealed interface MediaDirectory {
    data object Default : MediaDirectory
    data class Custom(val tree: String?) : MediaDirectory
}

internal class MediaDirectories(private val values: ConfigValues) {
    @Synchronized
    fun read(category: MediaCategory): MediaDirectory {
        return if (values.boolean(category.preference)) MediaDirectory.Custom(values.string(category.localTree))
        else MediaDirectory.Default
    }

    @Synchronized
    fun reset(category: MediaCategory) {
        values.remove(category.preference)
        values.remove(category.localTree)
    }

    @Synchronized
    fun select(category: MediaCategory, tree: String) {
        values.put(category.localTree, tree)
        values.put(category.preference, true)
    }
}

internal class DirectoryUnavailable : IOException()

// Both the picker and the writer use the host resolver. A transient activity grant alone is insufficient.
internal object MediaTrees {
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun persist(resolver: ContentResolver, uri: Uri) {
        if (!DocumentsContract.isTreeUri(uri) || uri.scheme != ContentResolver.SCHEME_CONTENT) throw DirectoryUnavailable()
        val before = try { permissions(resolver, uri) } catch (failure: RuntimeException) {
            throw DirectoryUnavailable().apply { initCause(failure) }
        }
        try {
            resolver.takePersistableUriPermission(uri, ACCESS)
            open(resolver, uri.toString())
        } catch (failure: Exception) {
            // A failed selection must not remove any pre-existing host access.
            try {
                val added = permissions(resolver, uri) and before.inv()
                if (added != 0) resolver.releasePersistableUriPermission(uri, added)
            } catch (cleanup: RuntimeException) {
                failure.addSuppressed(cleanup)
            }
            throw DirectoryUnavailable().apply { initCause(failure) }
        }
    }

    private fun permissions(resolver: ContentResolver, uri: Uri): Int {
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return 0
        return (if (grant.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (grant.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
    }

    class Tree(val root: Uri, val name: String)

    fun open(resolver: ContentResolver, value: String?): Tree {
        try {
            val uri = Uri.parse(value ?: throw DirectoryUnavailable())
            if (permissions(resolver, uri) != ACCESS) throw DirectoryUnavailable()
            val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            val columns = arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_DISPLAY_NAME)
            resolver.query(root, columns, null, null, null)?.use {
                if (it.moveToFirst() && it.getString(0) == Document.MIME_TYPE_DIR &&
                    it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE != 0 && !it.getString(2).isNullOrBlank()
                ) return Tree(root, it.getString(2))
            }
        } catch (failure: RuntimeException) {
            throw DirectoryUnavailable().apply { initCause(failure) }
        }
        throw DirectoryUnavailable()
    }
}
