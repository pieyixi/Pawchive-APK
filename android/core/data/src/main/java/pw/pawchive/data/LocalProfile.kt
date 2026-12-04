package pw.pawchive.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.UUID

private val Context.localProfilePreferences by preferencesDataStore("local_profiles")

@Serializable
data class LocalProfile(val nickname: String = "", val avatar: String? = null)

class LocalProfileStore(private val context: Context) {
    private fun key(owner: String) = stringPreferencesKey(
        MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
    )

    fun profile(owner: String): Flow<LocalProfile> = context.localProfilePreferences.data.map { values ->
        values[key(owner)]?.let { runCatching { wireJson.decodeFromString<LocalProfile>(it) }.getOrNull() } ?: LocalProfile()
    }.distinctUntilChanged()

    suspend fun save(owner: String, nickname: String, pickedAvatar: Uri?) = withContext(Dispatchers.IO) {
        require(nickname.length <= 64) { "昵称最多 64 个字符" }
        var created: File? = null
        var previous: String? = null
        try {
            if (pickedAvatar != null) {
                val folder = File(context.filesDir, "profile-avatars").apply { check(isDirectory || mkdirs()) }
                val bitmap = readAvatar(pickedAvatar)
                try {
                    created = File(folder, "${UUID.randomUUID()}.jpg")
                    check(created!!.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }) { "无法保存头像" }
                } finally { bitmap.recycle() }
            }
            context.localProfilePreferences.edit { values ->
                val stored = values[key(owner)]?.let { runCatching { wireJson.decodeFromString<LocalProfile>(it) }.getOrNull() } ?: LocalProfile()
                previous = stored.avatar
                values[key(owner)] = wireJson.encodeToString(LocalProfile(nickname.trim(), created?.absolutePath ?: stored.avatar))
            }
        } catch (error: Exception) {
            created?.delete()
            throw error
        }
        if (created != null) previous?.let { path ->
            val old = File(path)
            if (old.parentFile?.canonicalFile == File(context.filesDir, "profile-avatars").canonicalFile) old.delete()
        }
    }

    suspend fun clear(owner: String) = withContext(Dispatchers.IO) {
        var avatar: String? = null
        context.localProfilePreferences.edit { values ->
            avatar = values.remove(key(owner))?.let { runCatching { wireJson.decodeFromString<LocalProfile>(it).avatar }.getOrNull() }
        }
        avatar?.let { path ->
            val file = File(path)
            if (file.parentFile?.canonicalFile == File(context.filesDir, "profile-avatars").canonicalFile) file.delete()
        }
    }

    private fun readAvatar(uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val scale = (maxOf(info.size.width, info.size.height) / 768f).coerceAtLeast(1f)
                decoder.setTargetSize((info.size.width / scale).toInt().coerceAtLeast(1), (info.size.height / scale).toInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0) { "无法读取这张图片" }
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 768) options.inSampleSize *= 2
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("无法读取这张图片")
    }
}
