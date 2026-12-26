package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Um ícone usado recentemente por um perfil, para a seção "Histórico" do seletor. */
data class AvatarHistoryItem(
    val spec: String,
    val label: String,
    val title: String? = null,
    val colorArgb: Int = 0,
)

/**
 * Ajustes de cada perfil, guardados neste aparelho (avatar, foto da galeria, PIN e opções de
 * reprodução). Fica separado dos dados do perfil para não mexer no que já está salvo.
 */
object ProfilePrefs {
    private var p: SharedPreferences? = null
    private var dir: File? = null

    /** Muda quando um avatar é trocado, para as telas redesenharem. */
    var version by mutableIntStateOf(0)
        private set

    fun init(ctx: Context) {
        if (p != null) return
        val app = ctx.applicationContext
        p = AppPrefs.open(app, "netcine_profile_prefs")
        dir = File(app.filesDir, "avatars").apply { mkdirs() }
    }

    private val SPACES_RE = Regex("\\s+")
    /** Nome de perfil normalizado: sem espaços nas pontas e sem espaços repetidos. */
    fun normalizeName(name: String): String = name.trim().replace(SPACES_RE, " ")

    private fun k(name: String, key: String) = "${normalizeName(name).lowercase()}|$key"
    private fun str(name: String, key: String): String? = p?.getString(k(name, key), null)
    private fun put(name: String, key: String, v: String?) {
        val e = p?.edit() ?: return
        if (v == null) e.remove(k(name, key)) else e.putString(k(name, key), v)
        e.apply()
    }

    // ---------------------------------------------------------------- histórico de ícones

    /** Ícones usados recentemente neste perfil (mais novo primeiro). */
    fun avatarHistory(name: String?): List<AvatarHistoryItem> {
        if (name == null) return emptyList()
        val raw = str(name, "history") ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<AvatarHistoryItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val spec = o.optString("spec").takeIf { it.isNotBlank() } ?: continue
                val label = o.optString("label").takeIf { it.isNotBlank() } ?: "Ícone"
                val title = o.optString("title").takeIf { it.isNotBlank() }
                out += AvatarHistoryItem(spec, label, title, o.optInt("color", 0))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun setAvatarHistory(name: String, items: List<AvatarHistoryItem>) {
        val clean = items.filter { it.spec.isNotBlank() }.distinctBy { it.spec }.take(12)
        val arr = JSONArray()
        clean.forEach { item ->
            val o = JSONObject().put("spec", item.spec).put("label", item.label).put("color", item.colorArgb)
            if (!item.title.isNullOrBlank()) o.put("title", item.title)
            arr.put(o)
        }
        put(name, "history", if (clean.isEmpty()) null else arr.toString())
    }

    fun recordAvatarHistory(name: String, item: AvatarHistoryItem) {
        if (item.spec.isBlank()) return
        val next = (listOf(item) + avatarHistory(name).filter { it.spec != item.spec }).take(12)
        setAvatarHistory(name, next)
    }

    /** Cor "pN".."p15" (ícones prontos), "photo" (foto da galeria), "icon|<url>" ou null. */
    fun avatar(name: String): String? = str(name, "avatar")

    fun setAvatar(name: String, spec: String?) {
        put(name, "avatar", spec)
        version++
    }

    fun photoFile(name: String): File? {
        val f = str(name, "photo")?.let { File(it) } ?: return null
        return f.takeIf { it.exists() }
    }

    /** Recorta a foto no centro (quadrada, 512 px), salva e passa a usá-la como avatar. */
    fun savePhoto(ctx: Context, name: String, uri: Uri): Boolean {
        val d = dir ?: return false
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / (sample * 2) >= 1024 && opts.outHeight / (sample * 2) >= 1024) sample *= 2
            val raw = ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return false
            val rot = try {
                ctx.contentResolver.openInputStream(uri)?.use { s ->
                    when (ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) { 0f }
            val side = minOf(raw.width, raw.height)
            val m = Matrix().apply { if (rot != 0f) postRotate(rot) }
            var sq = Bitmap.createBitmap(raw, (raw.width - side) / 2, (raw.height - side) / 2, side, side, m, true)
            if (sq.width > 512) sq = Bitmap.createScaledBitmap(sq, 512, 512, true)
            val out = File(d, UUID.randomUUID().toString() + ".jpg")
            out.outputStream().use { sq.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            str(name, "photo")?.let { File(it).delete() }
            put(name, "photo", out.path)
            setAvatar(name, "photo")
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------------------------------------------------------- PIN

    fun hasPin(name: String) = str(name, "pin") != null

    fun setPin(name: String, pin: String?) {
        if (pin == null) { put(name, "pin", null); put(name, "salt", null); return }
        val salt = PinHasher.newSalt()
        put(name, "salt", salt)
        put(name, "pin", PinHasher.encode(pin, salt))
    }

    fun checkPin(name: String, pin: String): Boolean {
        // Sem PIN definido o perfil não está bloqueado; com PIN salvo, a falta de
        // salt indica configuração corrompida e não pode liberar o acesso.
        val stored = str(name, "pin") ?: return true
        val salt = str(name, "salt") ?: return false
        val check = PinHasher.verify(stored, salt, pin)
        if (check.ok && check.needsUpgrade) setPin(name, pin)
        return check.ok
    }

    // ---------------------------------------------------------------- reprodução

    private fun bool(name: String, key: String, def: Boolean) = p?.getBoolean(k(name, key), def) ?: def
    private fun setBool(name: String, key: String, v: Boolean) { p?.edit()?.putBoolean(k(name, key), v)?.apply() }

    fun autoNext(name: String?) = if (name == null) true else bool(name, "autonext", true)
    fun setAutoNext(name: String, v: Boolean) = setBool(name, "autonext", v)

    fun autoPreview(name: String?) = if (name == null) true else bool(name, "autopreview", true)
    fun setAutoPreview(name: String, v: Boolean) = setBool(name, "autopreview", v)

    /** "pt", "en" ou "es". */
    fun audioLang(name: String?): String = name?.let { str(it, "audio") } ?: "pt"
    fun setAudioLang(name: String, v: String) = put(name, "audio", v)

    /** "pt", "en", "es" ou "off". */
    fun subLang(name: String?): String = name?.let { str(it, "sub") } ?: "pt"
    fun setSubLang(name: String, v: String) = put(name, "sub", v)

    /** "small", "medium" ou "large". */
    fun subSize(name: String?): String = name?.let { str(it, "subsize") } ?: "medium"
    fun setSubSize(name: String, v: String) = put(name, "subsize", v)

    /** "default", "box" (fundo preto) ou "yellow". */
    fun subStyle(name: String?): String = name?.let { str(it, "substyle") } ?: "default"
    fun setSubStyle(name: String, v: String) = put(name, "substyle", v)

    // ---------------------------------------------------------------- perfil

    /** Game ID do perfil: apelido público gerado uma vez e editável. */
    fun normalizeGameId(v: String): String =
        v.trim().filter { it.isLetterOrDigit() || it == '_' }.take(20)

    fun defaultGameId(name: String): String {
        val clean = normalizeName(name).filter { it.isLetterOrDigit() }
        val base = (clean.ifBlank { "Player" }).replaceFirstChar { it.uppercase() }.take(12)
        val n = ((normalizeName(name).lowercase().hashCode() and 0x7fffffff) % 900) + 100
        return base + n
    }

    fun gameId(name: String?): String {
        if (name == null) return "Player100"
        return str(name, "gameid")?.takeIf { it.isNotBlank() } ?: defaultGameId(name)
    }
    fun setGameId(name: String, v: String) {
        val n = normalizeGameId(v)
        put(name, "gameid", if (n.isBlank()) null else n)
    }

    /** "free" (sem restrições), "10", "12", "14", "16" ou "18". */
    fun parental(name: String?): String = name?.let { str(it, "parental") } ?: "free"
    fun setParental(name: String, v: String) = put(name, "parental", v)

    /** Idioma do texto do aplicativo (por enquanto o app fala português). */
    fun displayLang(name: String?): String = name?.let { str(it, "displang") } ?: "pt"
    fun setDisplayLang(name: String, v: String) = put(name, "displang", v)

    // ---------------------------------------------------------------- manutenção

    /** Acompanha a troca de nome do perfil. */
    fun rename(old: String, new: String) {
        val sp = p ?: return
        val from = "${normalizeName(old).lowercase()}|"
        val to = "${normalizeName(new).lowercase()}|"
        if (from == to) return
        val e = sp.edit()
        sp.all.forEach { (key, value) ->
            if (key.startsWith(from)) {
                val nk = to + key.removePrefix(from)
                when (value) {
                    is String -> e.putString(nk, value)
                    is Boolean -> e.putBoolean(nk, value)
                    is Float -> e.putFloat(nk, value)
                    is Int -> e.putInt(nk, value)
                    is Long -> e.putLong(nk, value)
                }
                e.remove(key)
            }
        }
        e.apply()
        version++
    }

    fun clear(name: String) {
        val sp = p ?: return
        str(name, "photo")?.let { File(it).delete() }
        val from = "${normalizeName(name).lowercase()}|"
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith(from) }.forEach { e.remove(it) }
        e.apply()
        version++
    }
}
