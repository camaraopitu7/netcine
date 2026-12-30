package com.lumen.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID
import com.lumen.app.cloud.CloudSchema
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
 * reprodução). Os dados ficam em `<uuid>|<campo>` (nunca pelo nome exibido): renomear o
 * perfil mantém todas as preferências. A API pública continua aceitando o nome como fachada
 * de compatibilidade e resolve o UUID pelo [ProfileDirectory] em memória.
 *
 * As chaves legadas `<nome>|<campo>` ficam inertes como backup após a migração
 * (`migrated_v2=true`); nenhuma leitura pós-migração cai nelas.
 */
object ProfilePrefs {
    private var p: SharedPreferences? = null
    private var dir: File? = null

    @Volatile
    private var directory: ProfileDirectory? = null

    /** Muda quando um avatar é trocado, para as telas redesenharem. */
    var version by mutableIntStateOf(0)
        private set

    // ---------------------------------------------------------------- sync de conta

    /** Chaves simples (sem as listas de AD, que vivem no UserData) que podem ir para a nuvem. */
    private val SYNC_KEYS: List<String> =
        CloudSchema.PREFERENCE_KEYS.filterNot { it in CloudSchema.LARGE_PREFERENCE_KEYS }

    private val syncLock = Any()
    private var syncableListener: ((String) -> Unit)? = null
    private var suppressSyncNotify = false

    /** Avisa quando uma preferência da allowlist muda (nunca PIN/avatar/foto/histórico). */
    fun setSyncableChangedListener(listener: ((String) -> Unit)?) {
        synchronized(syncLock) { syncableListener = listener }
    }

    private fun notifySyncable(id: String) {
        val l = synchronized(syncLock) { if (suppressSyncNotify) null else syncableListener }
        runCatching { l?.invoke(id) }
    }

    /** Valores atuais (ou padrão) das preferências sincronizáveis do perfil, por UUID. */
    fun syncablePrefs(profileId: String): Map<String, String> {
        val sp = p ?: return emptyMap()
        val name = directory?.nameFor(profileId)
        val out = LinkedHashMap<String, String>()
        for (key in SYNC_KEYS) {
            val v = when (key) {
                "autonext" -> sp.getBoolean(k(profileId, key), true).toString()
                "autopreview" -> sp.getBoolean(k(profileId, key), true).toString()
                "gameid" -> sp.getString(k(profileId, key), null)?.takeIf { it.isNotBlank() }
                    ?: (name?.let { defaultGameId(it) } ?: "Player100")
                else -> sp.getString(k(profileId, key), null) ?: CloudSchema.defaultPreference(key)
            }
            val canonical = canonicalSyncPreference(key, v) ?: CloudSchema.defaultPreference(key)
            out[key] = canonical.take(CloudSchema.preferenceMax(key))
        }
        return out
    }

    /**
     * Aplica preferências vindas da nuvem pelo UUID do perfil, só nas chaves da allowlist.
     * Usa commit e não dispara o observador (evita loop de sincronização).
     */
    fun applySyncedPrefs(profileId: String, values: Map<String, String>): Boolean {
        if (!ProfileIdentity.isValidId(profileId)) return false
        val sp = p ?: return false
        val e = sp.edit()
        var changed = false
        for ((key, value) in values) {
            if (key !in SYNC_KEYS) continue
            val canonical = canonicalSyncPreference(key, value) ?: continue
            if (!CloudSchema.isValidPreferenceValue(key, canonical)) continue
            val v = canonical.take(CloudSchema.preferenceMax(key))
            val field = k(profileId, key)
            val old: String? = when (key) {
                "autonext", "autopreview" -> sp.getBoolean(field, true).toString()
                else -> sp.getString(field, null)
            }
            if (old == v) continue
            when (key) {
                "autonext", "autopreview" -> e.putBoolean(field, v.toBoolean())
                else -> e.putString(field, v)
            }
            changed = true
        }
        if (!changed) return true
        synchronized(syncLock) { suppressSyncNotify = true }
        return try {
            e.commit()
        } finally {
            synchronized(syncLock) { suppressSyncNotify = false }
        }
    }

    fun init(ctx: Context) {
        if (p != null) return
        val app = ctx.applicationContext
        p = AppPrefs.open(app, UserStore.PROFILE_PREFS)
        dir = File(app.filesDir, "avatars").apply { mkdirs() }
    }

    /** Liga a fachada nome→UUID ao diretório mantido pelo [UserStore]. */
    fun bindDirectory(d: ProfileDirectory) {
        directory = d
    }

    /** UUID do perfil, ou null se o nome não pertence a nenhum perfil conhecido. */
    fun idFor(name: String?): String? {
        val n = name?.takeIf { it.isNotBlank() } ?: return null
        return directory?.idFor(n)
    }

    private val SPACES_RE = Regex("\\s+")
    /** Nome de perfil normalizado: sem espaços nas pontas e sem espaços repetidos. */
    fun normalizeName(name: String): String = name.trim().replace(SPACES_RE, " ")

    private fun k(id: String, key: String) = ProfileIdentity.fieldKey(id, key)
    private fun str(name: String?, key: String): String? {
        val id = idFor(name) ?: return null
        return p?.getString(k(id, key), null)
    }
    private fun put(name: String?, key: String, v: String?) {
        val id = idFor(name) ?: return
        val sp = p ?: return
        val e = sp.edit()
        val field = k(id, key)
        if (v == null) e.remove(field) else e.putString(field, v)
        e.apply()
    }
    private fun bool(name: String?, key: String, def: Boolean): Boolean {
        val id = idFor(name) ?: return def
        return p?.getBoolean(k(id, key), def) ?: def
    }
    private fun setBool(name: String?, key: String, v: Boolean) {
        val id = idFor(name) ?: return
        p?.edit()?.putBoolean(k(id, key), v)?.apply()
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

    // ---------------------------------------------------------------- PIN (bloqueio de perfil, não é conta)

    fun hasPin(name: String): Boolean = str(name, "pin") != null

    fun setPin(name: String, pin: String?) {
        val id = idFor(name) ?: return
        val sp = p ?: return
        val e = sp.edit()
        if (pin == null) {
            e.remove(k(id, "pin"))
            e.remove(k(id, "salt"))
            // Sem PIN não há alternativa garantida: a digital ligada ao bloqueio sai junto.
            e.remove(k(id, "bio"))
        } else {
            val salt = PinHasher.newSalt()
            e.putString(k(id, "salt"), salt)
            e.putString(k(id, "pin"), PinHasher.encode(pin, salt))
        }
        // Redefinir/remover o PIN zera o bloqueio por tentativas.
        e.remove(k(id, "pin_fails"))
        e.remove(k(id, "pin_until"))
        e.commit()
    }

    /**
     * Digital habilitada para entrar neste perfil. É um atalho local do aparelho
     * (nunca sincronizado): exige PIN cadastrado e some quando o PIN é removido.
     */
    fun biometricEnabled(name: String): Boolean {
        if (!hasPin(name)) return false
        val id = idFor(name) ?: return false
        return p?.getBoolean(k(id, "bio"), false) ?: false
    }

    /**
     * Liga/desliga a entrada por digital deste perfil. Ligar sem PIN é recusado
     * (o PIN continua sendo a alternativa/fallback obrigatória).
     */
    fun setBiometric(name: String, on: Boolean): Boolean {
        val id = idFor(name) ?: return false
        val sp = p ?: return false
        if (on && !hasPin(name)) return false
        return sp.edit().putBoolean(k(id, "bio"), on).commit()
    }

    private fun failures(id: String): Int = p?.getInt(k(id, "pin_fails"), 0) ?: 0
    private fun lockedUntil(id: String): Long = p?.getLong(k(id, "pin_until"), 0L) ?: 0L

    /** Milissegundos até o PIN deste perfil aceitar novas tentativas (0 = liberado). */
    fun pinLockedRemainingMs(name: String, now: Long = System.currentTimeMillis()): Long {
        val id = idFor(name) ?: return 0L
        return PinLockout.remainingMs(lockedUntil(id), now)
    }

    /**
     * Confere o PIN com bloqueio progressivo persistente por UUID. Sem PIN definido o
     * perfil não está bloqueado; com PIN salvo, salt ausente/corrompido nega (fail-closed).
     */
    fun checkPinResult(name: String, pin: String, now: Long = System.currentTimeMillis()): PinResult {
        val id = idFor(name) ?: return PinResult.Wrong
        val sp = p ?: return PinResult.Wrong
        val stored = sp.getString(k(id, "pin"), null) ?: return PinResult.Ok
        val until = lockedUntil(id)
        if (now < until) return PinResult.Locked(until - now)
        val salt = sp.getString(k(id, "salt"), null)
        val check = salt?.let { PinHasher.verify(stored, it, pin) } ?: PinHasher.Check(false, false)
        if (check.ok) {
            val e = sp.edit()
            if (check.needsUpgrade) {
                val ns = PinHasher.newSalt()
                e.putString(k(id, "salt"), ns)
                e.putString(k(id, "pin"), PinHasher.encode(pin, ns))
            }
            e.remove(k(id, "pin_fails"))
            e.remove(k(id, "pin_until"))
            e.commit()
            return PinResult.Ok
        }
        val fails = failures(id).coerceAtLeast(0) + 1
        val untilNext = PinLockout.lockUntil(fails, now)
        val e = sp.edit().putInt(k(id, "pin_fails"), fails)
        if (untilNext > now) e.putLong(k(id, "pin_until"), untilNext) else e.remove(k(id, "pin_until"))
        e.commit()
        return if (untilNext > now) PinResult.Locked(untilNext - now) else PinResult.Wrong
    }

    /** Mesma verificação de [checkPinResult], mas sem bloquear a resposta por corrida. */
    fun checkPin(name: String, pin: String): Boolean = checkPinResult(name, pin) == PinResult.Ok

    /**
     * Autorização de responsável (criar perfil): aceita o PIN de qualquer perfil que
     * tenha PIN. O bloqueio e a contagem de falhas valem para o conjunto de perfis com PIN.
     */
    fun checkGuardianPin(candidates: List<String>, pin: String, now: Long = System.currentTimeMillis()): PinResult {
        val sp = p ?: return PinResult.Wrong
        val ids = candidates.mapNotNull { idFor(it) }
            .filter { sp.getString(k(it, "pin"), null) != null }
            .distinct()
        if (ids.isEmpty()) return PinResult.Wrong
        var wait = 0L
        for (id in ids) {
            val until = lockedUntil(id)
            if (now < until) wait = maxOf(wait, until - now)
        }
        if (wait > 0L) return PinResult.Locked(wait)
        var matched: String? = null
        var upgrade = false
        for (id in ids) {
            val stored = sp.getString(k(id, "pin"), null) ?: continue
            val salt = sp.getString(k(id, "salt"), null) ?: continue
            val chk = PinHasher.verify(stored, salt, pin)
            if (chk.ok) {
                matched = id
                upgrade = chk.needsUpgrade
                break
            }
        }
        val e = sp.edit()
        if (matched != null) {
            if (upgrade) {
                val ns = PinHasher.newSalt()
                e.putString(k(matched, "salt"), ns)
                e.putString(k(matched, "pin"), PinHasher.encode(pin, ns))
            }
            for (id in ids) {
                e.remove(k(id, "pin_fails"))
                e.remove(k(id, "pin_until"))
            }
            e.commit()
            return PinResult.Ok
        }
        var lockedMs = 0L
        for (id in ids) {
            val fails = failures(id).coerceAtLeast(0) + 1
            val untilNext = PinLockout.lockUntil(fails, now)
            if (untilNext > now) lockedMs = maxOf(lockedMs, untilNext - now)
            e.putInt(k(id, "pin_fails"), fails)
            if (untilNext > now) e.putLong(k(id, "pin_until"), untilNext) else e.remove(k(id, "pin_until"))
        }
        e.commit()
        return if (lockedMs > 0L) PinResult.Locked(lockedMs) else PinResult.Wrong
    }

    // ---------------------------------------------------------------- reprodução

    fun autoNext(name: String?) = bool(name, "autonext", true)
    fun setAutoNext(name: String, v: Boolean) {
        setBool(name, "autonext", v)
        idFor(name)?.let(::notifySyncable)
    }

    fun autoPreview(name: String?) = bool(name, "autopreview", true)
    fun setAutoPreview(name: String, v: Boolean) {
        setBool(name, "autopreview", v)
        idFor(name)?.let(::notifySyncable)
    }

    /** Idioma preferido de áudio: "pt", "en" ou "es" (valores salvos são normalizados). */
    fun audioLang(name: String?): String =
        normalizeProfileAudioLang(name?.let { str(it, "audio") })

    fun setAudioLang(name: String, v: String) {
        put(name, "audio", normalizeProfileAudioLang(v))
        idFor(name)?.let(::notifySyncable)
    }

    /** "pt", "en", "es" ou "off". */
    fun subLang(name: String?): String = normalizeProfileSubLang(name?.let { str(it, "sub") })

    fun setSubLang(name: String, v: String) {
        put(name, "sub", normalizeProfileSubLang(v))
        idFor(name)?.let(::notifySyncable)
    }

    /** "small", "medium" ou "large". */
    fun subSize(name: String?): String = name?.let { str(it, "subsize") } ?: "medium"
    fun setSubSize(name: String, v: String) {
        put(name, "subsize", v)
        idFor(name)?.let(::notifySyncable)
    }

    /** "default", "box" (fundo preto) ou "yellow". */
    fun subStyle(name: String?): String = name?.let { str(it, "substyle") } ?: "default"
    fun setSubStyle(name: String, v: String) {
        put(name, "substyle", v)
        idFor(name)?.let(::notifySyncable)
    }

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
        idFor(name)?.let(::notifySyncable)
    }

    /** "free" (sem restrições), "10", "12", "14", "16" ou "18". */
    fun parental(name: String?): String = name?.let { str(it, "parental") } ?: "free"
    fun setParental(name: String, v: String) {
        put(name, "parental", v)
        idFor(name)?.let(::notifySyncable)
    }

    /** Idioma do texto do aplicativo (por enquanto o app fala português). */
    fun displayLang(name: String?): String = name?.let { str(it, "displang") } ?: "pt"
    fun setDisplayLang(name: String, v: String) {
        put(name, "displang", v)
        idFor(name)?.let(::notifySyncable)
    }

    // ---------------------------------------------------------------- manutenção

    /**
     * Antes as chaves eram por nome e precisavam ser movidas ao renomear. Agora são por
     * UUID, então renomear não move nada: mantido como no-op para compatibilidade.
     */
    fun rename(old: String, new: String) {
    }

    fun clear(name: String) {
        val id = idFor(name) ?: return
        str(name, "photo")?.let { File(it).delete() }
        val sp = p ?: return
        val prefix = "$id|"
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith(prefix) }.forEach { e.remove(it) }
        e.commit()
        version++
    }
}
