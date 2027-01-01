package app.manyaw.admin

import android.util.Base64
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Konfigurasi Firebase Admin.
 *
 * GANTI nilai di bawah dengan isi private key dari file JSON
 * service account (Project Settings -> Service Accounts ->
 * Generate new private key), yaitu nilai field "private_key".
 * JANGAN sebar aplikasi admin yang sudah berisi private key asli.
 */
object AdminConfig {
    const val PROJECT_ID = "manyaw-apps"
    // Nilai awal placeholder; admin bisa mengisi lewat aplikasi
    // (tersimpan lokal di HP admin) tanpa build ulang.
    var CLIENT_EMAIL = "Taruh_Client_Email"
    var PRIVATE_KEY = "Taruh_Private_key"
}

object FirebaseAdmin {
    private val client = OkHttpClient()
    private var cachedToken: String? = null
    private var tokenExpiry = 0L

    /** Pesan error terakhir (tanpa nilai rahasia) untuk ditampilkan di UI. */
    var lastError: String = ""
        private set

    /** Panggil saat kredensial diganti agar token lama tidak dipakai. */
    fun invalidateToken() {
        cachedToken = null
        tokenExpiry = 0L
        lastError = ""
    }

    /**
     * Normalisasi private key dari file JSON service account.
     * Di JSON, baris baru ditulis sebagai dua karakter backslash + n,
     * contoh: -----BEGIN PRIVATE KEY-----\\nMIIE...\\n-----END PRIVATE KEY-----\\n
     * Itu normal dan TIDAK perlu dihapus manual: fungsi ini membuang
     * penanda BEGIN/END, urutan backslash-n, tanda kutip, dan semua
     * whitespace, menyisakan Base64 murni untuk didekode.
     */
    fun normalizePrivateKey(raw: String): String = raw.trim()
        .trim('"', ',', ' ')
        .replace("-----BEGIN PRIVATE KEY-----", "")
        .replace("-----END PRIVATE KEY-----", "")
        .replace("\\n", "")
        .replace("\\r", "")
        .filter { !it.isWhitespace() && it != '"' }

    private fun b64Url(data: ByteArray): String =
        Base64.encodeToString(
            data, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

    /** OAuth2 access token dari service account (JWT RS256). */
    suspend fun accessToken(): String? = withContext(Dispatchers.IO) {
        if (AdminConfig.PRIVATE_KEY == "Taruh_Private_key" ||
            AdminConfig.PRIVATE_KEY.isBlank() ||
            !AdminConfig.CLIENT_EMAIL.contains("@")
        ) {
            lastError = "Client Email / Private Key belum terisi benar."
            return@withContext null
        }
        cachedToken?.takeIf { System.currentTimeMillis() < tokenExpiry }
            ?.let { return@withContext it }
        runCatching {
            val now = System.currentTimeMillis() / 1000
            val header = b64Url("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
            val claims = b64Url(
                JsonObject().apply {
                    addProperty("iss", AdminConfig.CLIENT_EMAIL)
                    addProperty(
                        "scope",
                        "https://www.googleapis.com/auth/firebase.messaging " +
                            "https://www.googleapis.com/auth/datastore " +
                            "https://www.googleapis.com/auth/identitytoolkit",
                    )
                    addProperty("aud", "https://oauth2.googleapis.com/token")
                    addProperty("iat", now)
                    addProperty("exp", now + 3600)
                }.toString().toByteArray()
            )
            val unsigned = "$header.$claims"
            val pem = normalizePrivateKey(AdminConfig.PRIVATE_KEY)
            val keyBytes = Base64.decode(pem, Base64.DEFAULT)
            val privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(privateKey)
            signer.update(unsigned.toByteArray())
            val jwt = "$unsigned.${b64Url(signer.sign())}"
            val body = "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer" +
                "&assertion=$jwt"
            val req = Request.Builder()
                .url("https://oauth2.googleapis.com/token")
                .post(
                    body.toRequestBody(
                        "application/x-www-form-urlencoded".toMediaType()
                    )
                ).build()
            client.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                val obj = runCatching {
                    JsonParser.parseString(text).asJsonObject
                }.getOrNull()
                val token = obj?.get("access_token")?.asString
                if (token != null) {
                    cachedToken = token
                    tokenExpiry = System.currentTimeMillis() + 50 * 60 * 1000L
                    lastError = ""
                } else {
                    lastError = "Login Firebase gagal (HTTP ${r.code}). " +
                        "Periksa Client Email dan Private Key terbaru."
                }
                token
            }
        }.onFailure {
            lastError = "Private Key tidak terbaca. Tempel apa adanya " +
                "dari file JSON, termasuk bagian BEGIN/END."
        }.getOrNull()
    }

    /** Kirim notifikasi FCM ke topic semua user atau token device. */
    suspend fun sendNotification(
        title: String, body: String, targetToken: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext false
        runCatching {
            val message = JsonObject().apply {
                if (targetToken.isNullOrBlank()) {
                    addProperty("topic", "manyaw_all")
                } else {
                    addProperty("token", targetToken)
                }
                add("notification", JsonObject().apply {
                    addProperty("title", title)
                    addProperty("body", body)
                })
                add("data", JsonObject().apply {
                    addProperty("title", title)
                    addProperty("body", body)
                })
                add("android", JsonObject().apply {
                    addProperty("priority", "HIGH")
                    add("notification", JsonObject().apply {
                        addProperty("channel_id", "manyaw_updates")
                        addProperty("sound", "default")
                    })
                })
            }
            val payload = JsonObject().apply { add("message", message) }
            val req = Request.Builder()
                .url(
                    "https://fcm.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/messages:send"
                )
                .header("Authorization", "Bearer $token")
                .post(
                    payload.toString()
                        .toRequestBody("application/json".toMediaType())
                ).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) {
                    lastError = "Kirim notifikasi gagal (HTTP ${r.code})."
                }
                r.isSuccessful
            }
        }.getOrDefault(false)
    }

    // ---- Parsing defensif nilai Firestore REST ----
    // Field client bisa berubah tipe antar versi (string/integer/
    // timestamp/array string/array map); semua dibaca aman di sini
    // agar satu field aneh tidak mengosongkan seluruh daftar device.

    private fun JsonObject?.field(key: String): JsonObject? =
        this?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    /** Nilai skalar Firestore sebagai String, apa pun tipe aslinya. */
    private fun JsonObject?.scalar(key: String): String {
        val v = field(key) ?: return ""
        return listOf(
            "stringValue", "integerValue", "doubleValue",
            "timestampValue", "booleanValue",
        ).firstNotNullOfOrNull { k ->
            v.get(k)?.takeIf { !it.isJsonNull }?.let {
                runCatching { it.asString }.getOrNull()
            }
        }?.trim().orEmpty()
    }

    private fun JsonObject?.firstScalar(vararg keys: String): String =
        keys.firstNotNullOfOrNull { k -> scalar(k).ifBlank { null } }
            .orEmpty()

    private fun JsonObject?.bool(key: String): Boolean {
        val v = field(key) ?: return false
        v.get("booleanValue")?.let {
            return runCatching { it.asBoolean }.getOrDefault(false)
        }
        return scalar(key).equals("true", ignoreCase = true)
    }

    /** Epoch millis dari integer/double/timestamp/string; 0 bila tidak ada. */
    private fun JsonObject?.epochMillis(vararg keys: String): Long {
        for (key in keys) {
            val raw = scalar(key)
            if (raw.isBlank()) continue
            raw.toLongOrNull()?.let { n ->
                // Detik vs millis: millis sekarang ~1,7e12, detik ~1,7e9.
                return if (n in 1_000_000_000L until 100_000_000_000L) {
                    n * 1000L
                } else n
            }
            raw.toDoubleOrNull()?.let { return it.toLong() }
            // timestampValue RFC3339, mis. 2026-12-21T15:00:00Z
            runCatching {
                java.time.Instant.parse(raw).toEpochMilli()
            }.getOrNull()?.let { return it }
        }
        return 0L
    }

    /** Satu item history (string polos atau map) jadi teks terbaca. */
    private fun historyItemText(value: JsonObject): String? {
        value.get("stringValue")?.let {
            return runCatching { it.asString }.getOrNull()
                ?.trim()?.ifBlank { null }
        }
        val map = value.getAsJsonObject("mapValue")
            ?.getAsJsonObject("fields") ?: return null
        val title = map.firstScalar("title", "name", "judul")
        if (title.isBlank()) return null
        val detail = listOf(
            map.firstScalar("episode", "ep").let {
                if (it.isBlank()) "" else "Episode $it"
            },
            map.firstScalar("chapter", "bab").let {
                if (it.isBlank()) "" else "Chapter $it"
            },
            map.firstScalar("type", "kind", "source"),
        ).filter { it.isNotBlank() }
        return if (detail.isEmpty()) title
        else "$title — ${detail.joinToString(" · ")}"
    }

    /** Daftar history dari field array/string/map, defensif. */
    private fun JsonObject?.historyList(vararg keys: String): List<String> {
        for (key in keys) {
            val v = field(key) ?: continue
            val values = v.getAsJsonObject("arrayValue")
                ?.getAsJsonArray("values")
            if (values != null) {
                val items = values.mapNotNull {
                    it.takeIf { e -> e.isJsonObject }
                        ?.asJsonObject?.let(::historyItemText)
                }
                if (items.isNotEmpty()) return items
                continue
            }
            val text = scalar(key)
            if (text.isNotBlank()) {
                return text.lines().map { it.trim() }
                    .filter { it.isNotBlank() }
            }
        }
        return emptyList()
    }

    /** Daftar device dari Firestore (REST, service account). */
    suspend fun listDevices(): List<JsonObject> = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext emptyList()
        runCatching {
            val req = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/devices?pageSize=200"
                )
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    lastError = "Muat device gagal (HTTP ${r.code})."
                    return@use emptyList()
                }
                val obj = JsonParser.parseString(text).asJsonObject
                val devices = obj.getAsJsonArray("documents")?.map { doc ->
                    val docObj = doc.asJsonObject
                    val fields = docObj.getAsJsonObject("fields")
                    // ID dokumen sebagai cadangan bila field deviceId kosong.
                    val docId = docObj.get("name")?.asString
                        ?.substringAfterLast('/') ?: ""
                    val reading = fields.historyList(
                        "history", "readingHistory",
                    )
                    val watching = fields.historyList(
                        "watchHistory", "watchingHistory",
                    )
                    JsonObject().apply {
                        addProperty(
                            "deviceId",
                            fields.scalar("deviceId").ifBlank { docId },
                        )
                        addProperty("username", fields.scalar("username"))
                        addProperty(
                            "accountEmail",
                            fields.firstScalar("accountEmail", "email"),
                        )
                        addProperty(
                            "accountUid",
                            fields.firstScalar("accountUid", "uid"),
                        )
                        addProperty(
                            "appVersion",
                            fields.firstScalar("appVersion", "version"),
                        )
                        addProperty(
                            "fcmToken", fields.scalar("fcmToken"),
                        )
                        addProperty("banned", fields.bool("banned"))
                        addProperty(
                            "lastSeen",
                            fields.epochMillis(
                                "lastSeen", "lastActive", "lastOnline",
                                "updatedAt",
                            ),
                        )
                        addProperty(
                            "latestRecent",
                            fields.firstScalar(
                                "latestRecent", "recentTitle",
                                "lastTitle", "recent",
                            ),
                        )
                        addProperty(
                            "historyText", reading.joinToString("\n"),
                        )
                        addProperty("historyCount", reading.size)
                        addProperty(
                            "watchHistoryText",
                            watching.joinToString("\n"),
                        )
                        addProperty("watchHistoryCount", watching.size)
                    }
                } ?: emptyList()
                // Terbaru terlihat di atas; yang belum pernah terlihat
                // (lastSeen 0) jatuh ke bawah.
                devices.sortedByDescending {
                    it.get("lastSeen")?.asLong ?: 0L
                }
            }
        }.onFailure {
            if (lastError.isBlank()) {
                lastError = "Muat device gagal: " +
                    (it.message ?: "kesalahan jaringan")
            }
        }.getOrDefault(emptyList())
    }

    /** Ganti username user dari admin (service account, bypass rules). */
    suspend fun setUsername(deviceId: String, newName: String): Boolean =
        withContext(Dispatchers.IO) {
            val token = accessToken() ?: return@withContext false
            runCatching {
                val payload = JsonObject().apply {
                    add("fields", JsonObject().apply {
                        add("username", JsonObject().apply {
                            addProperty("stringValue", newName)
                        })
                    })
                }
                val req = Request.Builder()
                    .url(
                        "https://firestore.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/databases/(default)" +
                            "/documents/devices/$deviceId" +
                            "?updateMask.fieldPaths=username"
                    )
                    .header("Authorization", "Bearer $token")
                    .patch(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    ).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        lastError = "Ganti nama gagal (HTTP ${r.code})."
                    }
                    r.isSuccessful
                }
            }.getOrDefault(false)
        }

    data class AppConfig(
        val updated: Boolean = false,
        val closed: Boolean = true,
        val maintenance: Boolean = false,
        val version: String = "1.0",
        val versionCode: Long = 0,
        val sha256: String = "",
    )

    suspend fun getAppConfig(): AppConfig = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext AppConfig()
        runCatching {
            val req = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/config/app"
                )
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { r ->
                val fields = JsonParser.parseString(
                    r.body?.string().orEmpty()
                ).asJsonObject.getAsJsonObject("fields")
                fun bool(key: String, def: Boolean) = fields
                    ?.getAsJsonObject(key)?.get("booleanValue")
                    ?.asBoolean ?: def
                AppConfig(
                    updated = bool("updated", false),
                    closed = bool("closed", true),
                    maintenance = bool("maintenance", false),
                    version = fields?.getAsJsonObject("version")
                        ?.get("stringValue")?.asString ?: "1.0",
                    versionCode = fields?.getAsJsonObject("versionCode")
                        ?.get("integerValue")?.asString
                        ?.toLongOrNull() ?: 0,
                    sha256 = fields?.getAsJsonObject("sha256")
                        ?.get("stringValue")?.asString ?: "",
                )
            }
        }.getOrDefault(AppConfig())
    }

    suspend fun setAppConfig(config: AppConfig): Boolean =
        withContext(Dispatchers.IO) {
            val token = accessToken() ?: return@withContext false
            runCatching {
                fun boolField(v: Boolean) = JsonObject().apply {
                    addProperty("booleanValue", v)
                }
                val payload = JsonObject().apply {
                    add("fields", JsonObject().apply {
                        add("updated", boolField(config.updated))
                        add("closed", boolField(config.closed))
                        add("maintenance", boolField(config.maintenance))
                        add("version", JsonObject().apply {
                            addProperty("stringValue", config.version)
                        })
                        add("versionCode", JsonObject().apply {
                            addProperty(
                                "integerValue",
                                config.versionCode.toString(),
                            )
                        })
                        add("sha256", JsonObject().apply {
                            addProperty("stringValue", config.sha256)
                        })
                    })
                }
                val req = Request.Builder()
                    .url(
                        "https://firestore.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/databases/(default)" +
                            "/documents/config/app" +
                            "?updateMask.fieldPaths=updated" +
                            "&updateMask.fieldPaths=closed" +
                            "&updateMask.fieldPaths=maintenance" +
                            "&updateMask.fieldPaths=version" +
                            "&updateMask.fieldPaths=versionCode" +
                            "&updateMask.fieldPaths=sha256"
                    )
                    .header("Authorization", "Bearer $token")
                    .patch(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    ).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        lastError = "Simpan pengaturan gagal " +
                            "(HTTP ${r.code})."
                    }
                    r.isSuccessful
                }
            }.getOrDefault(false)
        }

    data class DeleteResult(
        val deviceDeleted: Boolean,
        val accountDeleted: Boolean,
        val authDeleted: Boolean?,
        val message: String,
    )

    /**
     * Hapus data user total (service account, bypass rules):
     * user Firebase Auth (bila uid ada) lalu dokumen
     * accounts/{uid} + devices/{deviceId}. Auth dihapus dulu agar
     * bila Firestore gagal, device masih tampil di Admin dan
     * penghapusan bisa diulang. Dokumen yang sudah tidak ada
     * (404) dianggap berhasil. Client yang datanya terhapus akan
     * memperlakukan dirinya seperti akun baru.
     */
    suspend fun deleteUserData(
        deviceId: String, uid: String,
    ): DeleteResult = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext DeleteResult(
            false, false, null,
            lastError.ifBlank { "Kredensial Admin belum benar." },
        )
        fun deleteDoc(path: String): Boolean = runCatching {
            val req = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/$path"
                )
                .header("Authorization", "Bearer $token")
                .delete().build()
            client.newCall(req).execute().use { r ->
                r.isSuccessful || r.code == 404
            }
        }.getOrDefault(false)

        var authDeleted: Boolean? = null
        var authNote = ""
        if (uid.isNotBlank()) {
            authDeleted = runCatching {
                val payload = JsonObject().apply {
                    addProperty("localId", uid)
                }
                val req = Request.Builder()
                    .url(
                        "https://identitytoolkit.googleapis.com/v1/" +
                            "projects/${AdminConfig.PROJECT_ID}" +
                            "/accounts:delete"
                    )
                    .header("Authorization", "Bearer $token")
                    .post(
                        payload.toString().toRequestBody(
                            "application/json".toMediaType()
                        )
                    ).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful && r.code != 404) {
                        authNote = " User Auth gagal dihapus " +
                            "(HTTP ${r.code}); email masih terdaftar, " +
                            "user masuk lagi dengan email+password " +
                            "sebagai ikatan baru."
                    }
                    r.isSuccessful || r.code == 404
                }
            }.getOrDefault(false)
            if (authDeleted == false && authNote.isBlank()) {
                authNote = " User Auth gagal dihapus (jaringan); " +
                    "email mungkin masih terdaftar."
            }
        } else {
            authNote = " Device ini tidak punya uid akun, " +
                "tidak ada user Auth yang dihapus."
        }
        val accountDeleted = uid.isBlank() ||
            deleteDoc("accounts/$uid")
        val deviceDeleted = deviceId.isNotBlank() &&
            deleteDoc("devices/$deviceId")
        val ok = deviceDeleted && accountDeleted
        DeleteResult(
            deviceDeleted, accountDeleted, authDeleted,
            if (ok) {
                "Data user terhapus. Di client, user akan " +
                    "diperlakukan seperti akun baru (daftar ulang)." +
                    authNote
            } else {
                "Hapus data user belum tuntas " +
                    "(device=$deviceDeleted, akun=$accountDeleted). " +
                    "Coba lagi dari detail device ini." + authNote
            },
        )
    }


    /**
     * Lepas ikatan satu device tanpa menghapus akun/Auth/library.
     * accounts.deviceId dikosongkan agar akun boleh mengikat satu
     * device berikutnya; rules 1 email = 1 device kemudian
     * mencegah perpindahan device tanpa reset Admin lagi.
     */
    suspend fun unbindDevice(
        deviceId: String,
        uid: String,
    ): String = withContext(Dispatchers.IO) {
        lastError = ""
        val token = accessToken() ?: return@withContext lastError.ifBlank {
            "Kredensial Admin belum benar."
        }
        if (deviceId.isBlank()) {
            return@withContext "Device ID kosong."
        }
        runCatching {
            if (uid.isNotBlank()) {
                val payload = JsonObject().apply {
                    add("fields", JsonObject().apply {
                        add("deviceId", JsonObject().apply {
                            addProperty("stringValue", "")
                        })
                        add("updatedAt", JsonObject().apply {
                            addProperty(
                                "integerValue",
                                System.currentTimeMillis().toString(),
                            )
                        })
                    })
                }
                val patch = Request.Builder()
                    .url(
                        "https://firestore.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/databases/(default)" +
                            "/documents/accounts/" +
                            java.net.URLEncoder.encode(uid, "UTF-8") +
                            "?updateMask.fieldPaths=deviceId" +
                            "&updateMask.fieldPaths=updatedAt"
                    )
                    .header("Authorization", "Bearer $token")
                    .patch(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
                client.newCall(patch).execute().use { response ->
                    if (!response.isSuccessful && response.code != 404) {
                        throw IllegalStateException(
                            "Kosongkan accounts.deviceId gagal " +
                                "(HTTP ${response.code})."
                        )
                    }
                }
            }
            val delete = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/devices/" +
                        java.net.URLEncoder.encode(deviceId, "UTF-8")
                )
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            client.newCall(delete).execute().use { response ->
                if (!response.isSuccessful && response.code != 404) {
                    throw IllegalStateException(
                        "Hapus dokumen device gagal (HTTP ${response.code})."
                    )
                }
            }
            "Ikatan device dilepas. Akun, email, username, dan library " +
                "tetap ada; login berikutnya mengikat satu device baru."
        }.getOrElse { error ->
            lastError = error.message ?: "Lepas ikatan device gagal."
            lastError
        }
    }

    /** Ban/unban device di Firestore melalui Service Account Admin. */
    suspend fun setBanned(deviceId: String, banned: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            lastError = ""
            if (deviceId.isBlank()) {
                lastError = "Device ID kosong."
                return@withContext false
            }
            val token = accessToken() ?: return@withContext false
            runCatching {
                val payload = JsonObject().apply {
                    add("fields", JsonObject().apply {
                        add("banned", JsonObject().apply {
                            addProperty("booleanValue", banned)
                        })
                    })
                }
                val req = Request.Builder()
                    .url(
                        "https://firestore.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/databases/(default)" +
                            "/documents/devices/${java.net.URLEncoder.encode(deviceId, "UTF-8")}" +
                            "?updateMask.fieldPaths=banned"
                    )
                    .header("Authorization", "Bearer $token")
                    .patch(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    ).build()
                client.newCall(req).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = runCatching {
                            JsonParser.parseString(responseBody).asJsonObject
                                .getAsJsonObject("error")?.get("message")?.asString
                        }.getOrNull()
                        lastError = "Ban/unban gagal (HTTP ${response.code})" +
                            (detail?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ".")
                    }
                    response.isSuccessful
                }
            }.onFailure { error ->
                lastError = "Ban/unban gagal: ${error.localizedMessage ?: error.javaClass.simpleName}"
            }.getOrDefault(false)
        }


    /**
     * Migrasikan profil lama yang key dokumennya Device ID ke public_profiles/{auth.uid}.
     * Service Account dipakai agar ownerBadge dan claimedBadges tetap terlindungi
     * dari penulisan client biasa. Dokumen lama dihapus hanya setelah target berhasil.
     */
    suspend fun migrateLegacyPublicProfiles(): Int = withContext(Dispatchers.IO) {
        lastError = ""
        val token = accessToken() ?: return@withContext -1
        runCatching {
            val devices = listDevices()
            val deviceToUid = devices.mapNotNull { device ->
                val deviceId = device.get("deviceId")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val uid = device.get("accountUid")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                if (deviceId.isNotBlank() && uid.isNotBlank()) deviceId to uid else null
            }.toMap()
            var migrated = 0

            fun stringField(fields: JsonObject?, key: String): String =
                fields?.getAsJsonObject(key)?.get("stringValue")?.asString.orEmpty()

            fun stringListField(fields: JsonObject?, key: String): List<String> =
                fields?.getAsJsonObject(key)?.getAsJsonObject("arrayValue")
                    ?.getAsJsonArray("values")
                    ?.mapNotNull { value ->
                        value.asJsonObject.get("stringValue")?.asString
                    }.orEmpty()

            fun badgeArray(values: List<String>): JsonObject {
                val array = com.google.gson.JsonArray()
                values.forEach { badge ->
                    array.add(JsonObject().apply { addProperty("stringValue", badge) })
                }
                return JsonObject().apply {
                    add("arrayValue", JsonObject().apply { add("values", array) })
                }
            }

            fun readDocument(path: String): JsonObject? {
                val req = Request.Builder()
                    .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/$path")
                    .header("Authorization", "Bearer $token")
                    .build()
                return client.newCall(req).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    when {
                        response.code == 404 -> null
                        !response.isSuccessful -> {
                            lastError = "Baca $path gagal (HTTP ${response.code})."
                            null
                        }
                        else -> JsonParser.parseString(body).asJsonObject
                    }
                }
            }

            for (device in devices) {
                val uid = device.get("accountUid")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val deviceId = device.get("deviceId")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                if (uid.isBlank() || deviceId.isBlank() || uid == deviceId) continue

                val legacy = readDocument("public_profiles/${java.net.URLEncoder.encode(deviceId, "UTF-8")}") ?: continue
                val legacyFields = legacy.getAsJsonObject("fields") ?: continue
                val target = readDocument("public_profiles/${java.net.URLEncoder.encode(uid, "UTF-8")}")
                val targetFields = target?.getAsJsonObject("fields")

                val transferable = listOf(
                    "username", "bio", "avatarBase64", "activeBadge",
                    "ownerBadge", "backgroundUrl", "backgroundType",
                    "badgeClaimed", "updatedAt",
                )
                val patchFields = JsonObject()
                val masks = mutableListOf<String>()

                // Gabungkan seluruh Free Badge dari profil lama dan tujuan;
                // jangan kehilangan badge ketika kedua dokumen sama-sama punya klaim.
                val allowedBadges = setOf("anime_lovers", "manhwa_lovers", "donghua_lovers")
                val mergedBadges = (
                    stringListField(targetFields, "claimedBadges") +
                        stringListField(legacyFields, "claimedBadges") +
                        listOf(
                            stringField(targetFields, "activeBadge"),
                            stringField(legacyFields, "activeBadge"),
                        )
                    ).filter { it in allowedBadges }.distinct()
                val currentBadges = (
                    stringListField(targetFields, "claimedBadges") +
                        stringField(targetFields, "activeBadge").takeIf { it in allowedBadges }.orEmpty()
                    ).filter { it in allowedBadges }.distinct()
                if (mergedBadges != currentBadges) {
                    patchFields.add("claimedBadges", badgeArray(mergedBadges))
                    masks += "claimedBadges"
                }

                // Beberapa build lama menyimpan Owner sebagai activeBadge.
                val legacyActive = stringField(legacyFields, "activeBadge")
                val targetOwner = targetFields?.getAsJsonObject("ownerBadge")
                    ?.get("booleanValue")?.asBoolean == true
                if (!targetOwner && legacyActive in setOf("owner", "owner_badge")) {
                    patchFields.add("ownerBadge", JsonObject().apply {
                        addProperty("booleanValue", true)
                    })
                    masks += "ownerBadge"
                }

                for (field in transferable) {
                    val oldValue = legacyFields.get(field) ?: continue
                    val currentValue = targetFields?.get(field)
                    val shouldCopy = when (field) {
                        "ownerBadge" -> oldValue.asJsonObject.get("booleanValue")?.asBoolean == true &&
                            currentValue?.asJsonObject?.get("booleanValue")?.asBoolean != true
                        "claimedBadges" -> currentValue == null ||
                            (currentValue.asJsonObject.getAsJsonObject("arrayValue")
                                ?.getAsJsonArray("values")?.size() ?: 0) == 0
                        "badgeClaimed" -> oldValue.asJsonObject.get("booleanValue")?.asBoolean == true &&
                            currentValue?.asJsonObject?.get("booleanValue")?.asBoolean != true
                        "activeBadge" -> {
                            val legacyBadge = oldValue.asJsonObject.get("stringValue")?.asString.orEmpty()
                            val currentBadge = currentValue?.asJsonObject?.get("stringValue")?.asString.orEmpty()
                            legacyBadge in setOf("manyaw_user", "anime_lovers", "manhwa_lovers", "donghua_lovers") &&
                                (currentValue == null || currentBadge == "manyaw_user")
                        }
                        "avatarBase64", "bio", "backgroundUrl", "backgroundType" ->
                            currentValue == null ||
                                currentValue.asJsonObject.get("stringValue")?.asString.isNullOrBlank()
                        "username" -> currentValue == null ||
                            currentValue.asJsonObject.get("stringValue")?.asString.isNullOrBlank()
                        else -> currentValue == null
                    }
                    if (shouldCopy) {
                        patchFields.add(field, oldValue.deepCopy())
                        masks += field
                    }
                }

                if (target == null && masks.isEmpty()) {
                    // Tidak ada field legacy yang aman untuk dipulihkan; jangan hapus sumber.
                    continue
                }
                if (masks.isNotEmpty()) {
                    val payload = JsonObject().apply { add("fields", patchFields) }
                    val encodedUid = java.net.URLEncoder.encode(uid, "UTF-8")
                    val request = if (target == null) {
                        Request.Builder()
                            .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/public_profiles?documentId=$encodedUid")
                            .header("Authorization", "Bearer $token")
                            .post(payload.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                    } else {
                        val mask = masks.joinToString("&") {
                            "updateMask.fieldPaths=" + java.net.URLEncoder.encode(it, "UTF-8")
                        }
                        Request.Builder()
                            .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/public_profiles/$encodedUid?$mask")
                            .header("Authorization", "Bearer $token")
                            .patch(payload.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                    }
                    val written = client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            lastError = "Migrasi profil $deviceId ke UID gagal (HTTP ${response.code}): ${response.body?.string().orEmpty()}"
                        }
                        response.isSuccessful
                    }
                    if (!written) continue
                }

                // Jangan hapus dokumen lama jika target gagal atau belum ada field yang dipindahkan.
                val delete = Request.Builder()
                    .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/public_profiles/${java.net.URLEncoder.encode(deviceId, "UTF-8")}")
                    .header("Authorization", "Bearer $token")
                    .delete()
                    .build()
                val deleted = client.newCall(delete).execute().use { it.isSuccessful || it.code == 404 }
                if (deleted) migrated++
                else lastError = "Profil UID berhasil disiapkan, tetapi dokumen lama $deviceId belum terhapus."
            }

            // Satukan senderId/uid pesan lama yang masih menyimpan Device ID.
            var pageToken = ""
            do {
                val pageUrl = buildString {
                    append("https://firestore.googleapis.com/v1/projects/")
                    append(AdminConfig.PROJECT_ID)
                    append("/databases/(default)/documents/public_chat_messages?pageSize=300")
                    if (pageToken.isNotBlank()) {
                        append("&pageToken=")
                        append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                    }
                }
                val pageRequest = Request.Builder()
                    .url(pageUrl)
                    .header("Authorization", "Bearer $token")
                    .build()
                val page = client.newCall(pageRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        lastError = "Muat histori chat untuk migrasi gagal (HTTP ${response.code})."
                        null
                    } else JsonParser.parseString(body).asJsonObject
                } ?: break

                val documents = page.getAsJsonArray("documents")
                documents?.forEach { raw ->
                    val doc = raw.asJsonObject
                    val fields = doc.getAsJsonObject("fields") ?: return@forEach
                    val deviceId = fields.getAsJsonObject("deviceId")
                        ?.get("stringValue")?.asString.orEmpty()
                    val senderId = fields.getAsJsonObject("senderId")
                        ?.get("stringValue")?.asString.orEmpty()
                    val storedUid = fields.getAsJsonObject("uid")
                        ?.get("stringValue")?.asString.orEmpty()
                    val ownerUid = listOf(senderId, deviceId, storedUid)
                        .firstNotNullOfOrNull { deviceToUid[it] }
                        ?: return@forEach
                    if (senderId == ownerUid && storedUid == ownerUid) return@forEach

                    val documentName = doc.get("name")?.asString.orEmpty()
                    val messageId = documentName.substringAfterLast('/')
                    if (messageId.isBlank()) return@forEach
                    val payload = JsonObject().apply {
                        add("fields", JsonObject().apply {
                            add("uid", JsonObject().apply { addProperty("stringValue", ownerUid) })
                            add("senderId", JsonObject().apply { addProperty("stringValue", ownerUid) })
                        })
                    }
                    val encodedId = java.net.URLEncoder.encode(messageId, "UTF-8")
                    val patch = Request.Builder()
                        .url(
                            "https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/public_chat_messages/$encodedId" +
                                "?updateMask.fieldPaths=uid&updateMask.fieldPaths=senderId"
                        )
                        .header("Authorization", "Bearer $token")
                        .patch(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(patch).execute().use { response ->
                        if (!response.isSuccessful) {
                            lastError = "Migrasi identitas pesan $messageId gagal (HTTP ${response.code})."
                        }
                    }
                }
                pageToken = page.get("nextPageToken")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            } while (pageToken.isNotBlank())

            migrated
        }.getOrElse {
            lastError = "Migrasi profil lama gagal: ${it.message ?: it.javaClass.simpleName}"
            -1
        }
    }

    /** Daftar profil publik untuk pencarian username / Firebase User ID. */
    suspend fun listPublicProfiles(): List<JsonObject> = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext emptyList()
        runCatching {
            val req = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/public_profiles?pageSize=200"
                )
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    lastError = "Muat profil publik gagal (HTTP ${response.code})."
                    return@use emptyList()
                }
                val docs = JsonParser.parseString(body).asJsonObject
                    .getAsJsonArray("documents") ?: return@use emptyList()
                docs.map { raw ->
                    val doc = raw.asJsonObject
                    val fields = doc.getAsJsonObject("fields")
                    val uid = doc.get("name")?.asString?.substringAfterLast('/').orEmpty()
                    JsonObject().apply {
                        addProperty("uid", uid)
                        addProperty("username", fields.scalar("username"))
                        addProperty("bio", fields.scalar("bio"))
                        addProperty("activeBadge", fields.scalar("activeBadge"))
                        addProperty("ownerBadge", fields.bool("ownerBadge"))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun clearAllClientCaches(): String = withContext(Dispatchers.IO) {
        lastError = ""
        val token = accessToken() ?: return@withContext lastError.ifBlank {
            "Kredensial Admin belum benar."
        }
        var chatDeleted = 0
        var accountLibrariesCleared = 0
        var deviceHistoriesCleared = 0
        var failures = 0

        try {
            var chatPageToken = ""
            do {
                val url = buildString {
                    append("https://firestore.googleapis.com/v1/projects/")
                    append(AdminConfig.PROJECT_ID)
                    append("/databases/(default)/documents/public_chat_messages?pageSize=300")
                    if (chatPageToken.isNotBlank()) {
                        append("&pageToken=")
                        append(java.net.URLEncoder.encode(chatPageToken, "UTF-8"))
                    }
                }
                val page = client.newCall(
                    Request.Builder().url(url)
                        .header("Authorization", "Bearer $token").build()
                ).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.code == 404) null
                    else if (!response.isSuccessful) {
                        throw IllegalStateException("Muat Chat Public gagal (HTTP ${response.code}).")
                    } else JsonParser.parseString(body).asJsonObject
                } ?: break
                val docs = page.getAsJsonArray("documents")
                val names = docs?.mapNotNull {
                    it.asJsonObject.get("name")?.asString?.takeIf(String::isNotBlank)
                }.orEmpty()
                names.chunked(400).forEach { chunk ->
                    val writes = com.google.gson.JsonArray()
                    chunk.forEach { name ->
                        writes.add(JsonObject().apply { addProperty("delete", name) })
                    }
                    val payload = JsonObject().apply { add("writes", writes) }
                    val request = Request.Builder()
                        .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents:batchWrite")
                        .header("Authorization", "Bearer $token")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) chatDeleted += chunk.size
                        else failures += chunk.size
                    }
                }
                chatPageToken = page.get("nextPageToken")
                    ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            } while (chatPageToken.isNotBlank())

            for (collection in listOf("accounts", "devices")) {
                var pageToken = ""
                do {
                    val url = buildString {
                        append("https://firestore.googleapis.com/v1/projects/")
                        append(AdminConfig.PROJECT_ID)
                        append("/databases/(default)/documents/")
                        append(collection)
                        append("?pageSize=300")
                        if (pageToken.isNotBlank()) {
                            append("&pageToken=")
                            append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                        }
                    }
                    val page = client.newCall(
                        Request.Builder().url(url)
                            .header("Authorization", "Bearer $token").build()
                    ).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (response.code == 404) null
                        else if (!response.isSuccessful) {
                            throw IllegalStateException("Muat $collection gagal (HTTP ${response.code}).")
                        } else JsonParser.parseString(body).asJsonObject
                    } ?: break
                    page.getAsJsonArray("documents")?.forEach { raw ->
                        val name = raw.asJsonObject.get("name")?.asString.orEmpty()
                        val id = name.substringAfterLast("/")
                        if (id.isBlank()) return@forEach
                        val mask = if (collection == "accounts") {
                            "updateMask.fieldPaths=library"
                        } else {
                            listOf(
                                "history", "readingHistory", "watchHistory",
                                "watchingHistory", "latestRecent", "recentTitle",
                                "lastTitle", "recent",
                            ).joinToString("&") { "updateMask.fieldPaths=$it" }
                        }
                        val payload = JsonObject().apply { add("fields", JsonObject()) }
                        val request = Request.Builder()
                            .url(
                                "https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/$collection/${java.net.URLEncoder.encode(id, "UTF-8")}?$mask"
                            )
                            .header("Authorization", "Bearer $token")
                            .patch(payload.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        client.newCall(request).execute().use { response ->
                            if (response.isSuccessful) {
                                if (collection == "accounts") accountLibrariesCleared++
                                else deviceHistoriesCleared++
                            } else failures++
                        }
                    }
                    pageToken = page.get("nextPageToken")
                        ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                } while (pageToken.isNotBlank())
            }

            val signalSent = requestClientCacheClear()
            if (!signalSent) failures++
            "Cache client dibersihkan: $chatDeleted pesan Chat Public, " +
                "$accountLibrariesCleared library akun, dan $deviceHistoriesCleared riwayat device. " +
                "Sinyal ke client: ${if (signalSent) "terkirim" else "gagal"}; kegagalan: $failures. " +
                "Username akun di server tetap dipertahankan."
        } catch (error: Throwable) {
            lastError = error.message ?: "Pembersihan cache gagal."
            "Pembersihan cache berhenti sebagian: $lastError"
        }
    }



    data class ResetBindingsPreview(
        val accounts: Int = 0,
        val boundAccounts: Int = 0,
        val devices: Int = 0,
        val bannedDevices: Int = 0,
        val emailRegistry: Int = 0,
        val error: String = "",
    )

    data class ResetBindingsResult(
        val accountsReset: Int,
        val devicesDeleted: Int,
        val registryDeleted: Int,
        val failed: Int,
        val message: String,
    )

    suspend fun previewResetAllBindings(): ResetBindingsPreview =
        withContext(Dispatchers.IO) {
            lastError = ""
            val token = accessToken() ?: return@withContext
                ResetBindingsPreview(
                    error = lastError.ifBlank {
                        "Kredensial Admin belum benar."
                    },
                )
            runCatching {
                val accounts = listRawCollection(token, "accounts")
                val devices = listRawCollection(token, "devices")
                val registry = listRawCollection(token, "email_registry")
                ResetBindingsPreview(
                    accounts = accounts.size,
                    boundAccounts = accounts.count {
                        it.fields.scalar("deviceId").isNotBlank()
                    },
                    devices = devices.size,
                    bannedDevices = devices.count {
                        it.fields.bool("banned")
                    },
                    emailRegistry = registry.size,
                )
            }.getOrElse { error ->
                lastError = error.message ?: "Scan ikatan gagal."
                ResetBindingsPreview(error = lastError)
            }
        }

    /**
     * Reset semua ikatan akun-device dan email_registry.
     * Firebase Auth, accounts.email, username, dan library tetap.
     * Semua dokumen devices dihapus, termasuk status ban device.
     */
    suspend fun resetAllBindings(): ResetBindingsResult =
        withContext(Dispatchers.IO) {
            lastError = ""
            val token = accessToken() ?: return@withContext
                ResetBindingsResult(
                    0, 0, 0, 1,
                    lastError.ifBlank { "Kredensial Admin belum benar." },
                )
            var accountsReset = 0
            var devicesDeleted = 0
            var registryDeleted = 0
            var failed = 0
            try {
                val accounts = listRawCollection(token, "accounts")
                val devices = listRawCollection(token, "devices")
                val registry = listRawCollection(token, "email_registry")
                val now = System.currentTimeMillis().toString()

                fun batchWrite(writes: com.google.gson.JsonArray): Int {
                    if (writes.size() == 0) return 0
                    val payload = JsonObject().apply {
                        add("writes", writes)
                    }
                    val request = Request.Builder()
                        .url(
                            "https://firestore.googleapis.com/v1/projects/" +
                                "${AdminConfig.PROJECT_ID}/databases/" +
                                "(default)/documents:batchWrite"
                        )
                        .header("Authorization", "Bearer $token")
                        .post(
                            payload.toString().toRequestBody(
                                "application/json".toMediaType()
                            )
                        )
                        .build()
                    return client.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            lastError =
                                "Batch Firestore gagal (HTTP ${response.code})."
                            0
                        } else {
                            val statuses = runCatching {
                                JsonParser.parseString(body).asJsonObject
                                    .getAsJsonArray("status")
                            }.getOrNull()
                            if (statuses == null) writes.size()
                            else statuses.count {
                                it.asJsonObject.get("code")?.asInt == 0
                            }
                        }
                    }
                }

                accounts.chunked(400).forEach { chunk ->
                    val writes = com.google.gson.JsonArray()
                    chunk.forEach { account ->
                        writes.add(JsonObject().apply {
                            add("update", JsonObject().apply {
                                addProperty("name", account.name)
                                add("fields", JsonObject().apply {
                                    add("deviceId", JsonObject().apply {
                                        addProperty("stringValue", "")
                                    })
                                    add("updatedAt", JsonObject().apply {
                                        addProperty("integerValue", now)
                                    })
                                })
                            })
                            add("updateMask", JsonObject().apply {
                                add(
                                    "fieldPaths",
                                    com.google.gson.JsonArray().apply {
                                        add("deviceId")
                                        add("updatedAt")
                                    },
                                )
                            })
                        })
                    }
                    val ok = batchWrite(writes)
                    accountsReset += ok
                    failed += chunk.size - ok
                }

                fun deleteDocs(
                    docs: List<RawDocument>,
                ): Int {
                    var deleted = 0
                    docs.chunked(400).forEach { chunk ->
                        val writes = com.google.gson.JsonArray()
                        chunk.forEach { doc ->
                            writes.add(JsonObject().apply {
                                addProperty("delete", doc.name)
                            })
                        }
                        val ok = batchWrite(writes)
                        deleted += ok
                        failed += chunk.size - ok
                    }
                    return deleted
                }
                devicesDeleted = deleteDocs(devices)
                registryDeleted = deleteDocs(registry)
                ResetBindingsResult(
                    accountsReset,
                    devicesDeleted,
                    registryDeleted,
                    failed,
                    "Reset ikatan selesai: $accountsReset accounts " +
                        "dikosongkan deviceId-nya, $devicesDeleted " +
                        "devices dan $registryDeleted email_registry " +
                        "dihapus. Auth, username, dan library tetap. " +
                        "$failed kegagalan.",
                )
            } catch (error: Throwable) {
                lastError = error.message ?: "Reset semua ikatan gagal."
                ResetBindingsResult(
                    accountsReset,
                    devicesDeleted,
                    registryDeleted,
                    failed + 1,
                    lastError,
                )
            }
        }

    data class NoEmailPreview(
        val candidateDeviceIds: List<String> = emptyList(),
        val candidateUids: List<String> = emptyList(),
        val orphanAccountUids: List<String> = emptyList(),
        val accountDocuments: Int = 0,
        val excludedNoEmail: Int = 0,
        val examples: List<String> = emptyList(),
        val error: String = "",
    )

    data class NoEmailDeleteResult(
        val authDeleted: Int,
        val firestoreDeleted: Int,
        val failed: Int,
        val message: String,
    )

    private data class RawDocument(
        val name: String,
        val id: String,
        val fields: JsonObject?,
    )

    /**
     * Kandidat palsu tanpa email. Email kosong saja tidak cukup:
     * harus ada pola nama palsu atau aktivitas yang seluruhnya kosong,
     * dan tidak boleh ada riwayat nyata. Ini melindungi pengguna lama
     * yang field emailnya belum terisi tetapi aktivitasnya nyata.
     */
    internal fun isNoEmailFakeCandidate(
        username: String,
        deviceEmail: String,
        accountEmail: String,
        authEmail: String,
        lastSeen: Long,
        appVersion: String,
        fcmToken: String,
        historyCount: Int,
        watchHistoryCount: Int,
        owner: Boolean,
    ): Boolean {
        if (owner) return false
        if (deviceEmail.isNotBlank() || accountEmail.isNotBlank() ||
            authEmail.isNotBlank()
        ) return false
        if (historyCount > 0 || watchHistoryCount > 0) return false
        val name = username.trim().lowercase()
        val fakeName = name.isBlank() ||
            name == "manyaw-user" ||
            Regex("^anonim[_ -]?[0-9]+.*$").matches(name) ||
            Regex("^who am i[0-9]+.*$").matches(name)
        val emptyActivity = lastSeen <= 0L &&
            appVersion.isBlank() && fcmToken.isBlank()
        return emptyActivity || (fakeName && lastSeen <= 0L &&
            appVersion.isBlank())
    }

    private fun listRawCollection(
        token: String,
        collection: String,
    ): List<RawDocument> {
        val result = mutableListOf<RawDocument>()
        var pageToken = ""
        do {
            val url = buildString {
                append("https://firestore.googleapis.com/v1/projects/")
                append(AdminConfig.PROJECT_ID)
                append("/databases/(default)/documents/")
                append(collection)
                append("?pageSize=300")
                if (pageToken.isNotBlank()) {
                    append("&pageToken=")
                    append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .build()
            val page = client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when {
                    response.code == 404 -> null
                    !response.isSuccessful -> throw IllegalStateException(
                        "Muat koleksi $collection gagal (HTTP ${response.code})."
                    )
                    else -> JsonParser.parseString(body).asJsonObject
                }
            } ?: break
            page.getAsJsonArray("documents")?.forEach { raw ->
                val doc = raw.asJsonObject
                val name = doc.get("name")?.asString.orEmpty()
                if (name.isNotBlank()) {
                    result += RawDocument(
                        name = name,
                        id = name.substringAfterLast("/"),
                        fields = doc.getAsJsonObject("fields"),
                    )
                }
            }
            pageToken = page.get("nextPageToken")
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        } while (pageToken.isNotBlank())
        return result
    }

    private fun listAuthUsers(token: String): Map<String, JsonObject> {
        val result = LinkedHashMap<String, JsonObject>()
        var pageToken = ""
        do {
            val url = buildString {
                append("https://identitytoolkit.googleapis.com/v1/projects/")
                append(AdminConfig.PROJECT_ID)
                append("/accounts:batchGet?maxResults=1000")
                if (pageToken.isNotBlank()) {
                    append("&nextPageToken=")
                    append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .build()
            val page = client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(
                        "Daftar Firebase Auth gagal (HTTP ${response.code})."
                    )
                }
                JsonParser.parseString(body).asJsonObject
            }
            page.getAsJsonArray("users")?.forEach { raw ->
                val user = raw.asJsonObject
                val uid = user.get("localId")?.asString.orEmpty()
                if (uid.isNotBlank()) result[uid] = user
            }
            pageToken = page.get("nextPageToken")
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        } while (pageToken.isNotBlank())
        return result
    }

    private fun scanNoEmailLoginData(token: String): NoEmailPreview {
        val devices = listRawCollection(token, "devices")
        val accounts = listRawCollection(token, "accounts")
            .associateBy { it.id }
        val profiles = listRawCollection(token, "public_profiles")
        val ownerUids = profiles.filter { profile ->
            profile.fields.bool("ownerBadge") ||
                profile.fields.scalar("activeBadge") in
                setOf("owner", "owner_badge")
        }.map { it.id }.toSet()
        val authUsers = listAuthUsers(token)

        val candidates = mutableListOf<RawDocument>()
        var excludedNoEmail = 0
        devices.forEach { device ->
            val fields = device.fields
            val uid = fields.firstScalar("accountUid", "uid")
            val account = accounts[uid]
            val deviceEmail = fields.firstScalar("accountEmail", "email")
            val accountEmail = account?.fields?.scalar("email").orEmpty()
            val authEmail = authUsers[uid]?.get("email")
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val noEmail = deviceEmail.isBlank() &&
                accountEmail.isBlank() && authEmail.isBlank()
            if (!noEmail) return@forEach
            val candidate = isNoEmailFakeCandidate(
                username = fields.scalar("username"),
                deviceEmail = deviceEmail,
                accountEmail = accountEmail,
                authEmail = authEmail,
                lastSeen = fields.epochMillis(
                    "lastSeen", "lastActive", "lastOnline", "updatedAt",
                ),
                appVersion = fields.firstScalar("appVersion", "version"),
                fcmToken = fields.scalar("fcmToken"),
                historyCount = fields.historyList(
                    "history", "readingHistory",
                ).size,
                watchHistoryCount = fields.historyList(
                    "watchHistory", "watchingHistory",
                ).size,
                owner = uid in ownerUids,
            )
            if (candidate) candidates += device else excludedNoEmail++
        }
        val candidateUids = candidates.map {
            it.fields.firstScalar("accountUid", "uid")
        }.filter { it.isNotBlank() }.distinct()
        val candidateDeviceIdSet = candidates.map { it.id }.toSet()
        val deviceById = devices.associateBy { it.id }
        fun libraryHasData(fields: JsonObject?): Boolean {
            val library = fields?.getAsJsonObject("library")
                ?.getAsJsonObject("mapValue")
                ?.getAsJsonObject("fields") ?: return false
            return library.entrySet().any { (_, value) ->
                val obj = value.takeIf { it.isJsonObject }?.asJsonObject
                val array = obj?.getAsJsonObject("arrayValue")
                    ?.getAsJsonArray("values")
                when {
                    array != null -> array.size() > 0
                    obj?.get("stringValue") != null ->
                        obj.get("stringValue").asString.isNotBlank()
                    obj?.get("integerValue") != null ->
                        obj.get("integerValue").asString.toLongOrNull()
                            ?.let { it > 0 } == true
                    obj?.get("doubleValue") != null ->
                        obj.get("doubleValue").asDouble > 0.0
                    obj?.get("mapValue") != null ->
                        obj.getAsJsonObject("mapValue")
                            .getAsJsonObject("fields")?.size()?.let {
                                it > 0
                            } == true
                    else -> false
                }
            }
        }
        val orphanAccounts = accounts.values.filter { account ->
            val uid = account.id
            if (uid in candidateUids || uid in ownerUids) {
                return@filter false
            }
            val fields = account.fields
            val email = fields.scalar("email")
            val auth = authUsers[uid]
            val authEmail = auth?.get("email")
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val authVerified = auth?.get("emailVerified")
                ?.takeIf { !it.isJsonNull }?.asBoolean == true ||
                auth?.getAsJsonObject("customClaims")
                    ?.get("manyawVerified")
                    ?.takeIf { !it.isJsonNull }?.asBoolean == true
            val username = fields.scalar("username").trim().lowercase()
            val fakeName = username.isBlank() ||
                username == "manyaw-user" ||
                Regex("^anonim[_ -]?[0-9]+.*$").matches(username) ||
                Regex("^who am i[0-9]+.*$").matches(username)
            val deviceId = fields.scalar("deviceId")
            val linkedDevice = deviceById[deviceId]
            val deviceSafe = deviceId.isBlank() ||
                linkedDevice == null ||
                deviceId in candidateDeviceIdSet
            email.isBlank() && authEmail.isBlank() && !authVerified &&
                fakeName && deviceSafe && !libraryHasData(fields)
        }
        val orphanAccountUids = orphanAccounts.map { it.id }.distinct()
        val allCandidateUids =
            (candidateUids + orphanAccountUids).distinct()
        return NoEmailPreview(
            candidateDeviceIds = candidates.map { it.id }.distinct(),
            candidateUids = allCandidateUids,
            orphanAccountUids = orphanAccountUids,
            accountDocuments = allCandidateUids.count { it in accounts },
            excludedNoEmail = excludedNoEmail,
            examples = (
                candidates.take(5).map { device ->
                    val username = device.fields.scalar("username")
                        .ifBlank { "(tanpa username)" }
                    "$username · device ${device.id}"
                } + orphanAccounts.take(3).map { account ->
                    val username = account.fields.scalar("username")
                        .ifBlank { "(tanpa username)" }
                    "$username · accounts ${account.id}"
                }
            ),
        )
    }

    /** Scan saja; tidak menghapus apa pun. */
    suspend fun previewNoEmailLoginData(): NoEmailPreview =
        withContext(Dispatchers.IO) {
            lastError = ""
            val token = accessToken() ?: return@withContext NoEmailPreview(
                error = lastError.ifBlank { "Kredensial Admin belum benar." },
            )
            runCatching { scanNoEmailLoginData(token) }
                .getOrElse { error ->
                    lastError = error.message ?: "Scan data tanpa email gagal."
                    NoEmailPreview(error = lastError)
                }
        }

    /**
     * Hapus kandidat tanpa email setelah scan ulang. Hanya device yang
     * masih memenuhi kriteria dan termasuk pratinjau yang disentuh.
     */
    suspend fun deleteNoEmailLoginData(
        expectedDeviceIds: List<String>,
        expectedAccountUids: List<String> = emptyList(),
    ): NoEmailDeleteResult = withContext(Dispatchers.IO) {
        lastError = ""
        val token = accessToken() ?: return@withContext NoEmailDeleteResult(
            0, 0, 1, lastError.ifBlank { "Kredensial Admin belum benar." },
        )
        var authDeleted = 0
        var firestoreDeleted = 0
        var failed = 0
        try {
            val preview = scanNoEmailLoginData(token)
            val expected = expectedDeviceIds.toSet()
            val deviceIds = preview.candidateDeviceIds
                .filter { expected.isEmpty() || it in expected }
                .toSet()
            val devices = listRawCollection(token, "devices")
                .filter { it.id in deviceIds }
            val expectedUids = expectedAccountUids.toSet()
            val uids = (
                devices.map {
                    it.fields.firstScalar("accountUid", "uid")
                } + preview.candidateUids.filter {
                    expectedUids.isEmpty() || it in expectedUids
                }
            ).filter { it.isNotBlank() }.toSet()
            val authUsers = listAuthUsers(token)
            val authIds = uids.filter { it in authUsers }

            authIds.chunked(1000).forEach { batch ->
                val payload = JsonObject().apply {
                    val ids = com.google.gson.JsonArray()
                    batch.forEach { ids.add(it) }
                    add("localIds", ids)
                    addProperty("force", true)
                }
                val request = Request.Builder()
                    .url(
                        "https://identitytoolkit.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/accounts:batchDelete"
                    )
                    .header("Authorization", "Bearer $token")
                    .post(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val errors = runCatching {
                            JsonParser.parseString(body).asJsonObject
                                .getAsJsonArray("errors")?.size() ?: 0
                        }.getOrDefault(0)
                        authDeleted += (batch.size - errors).coerceAtLeast(0)
                        failed += errors
                    } else {
                        failed += batch.size
                        lastError =
                            "Hapus Firebase Auth gagal (HTTP ${response.code})."
                    }
                }
            }

            val names = LinkedHashSet<String>()
            devices.forEach { names += it.name }
            listOf("accounts", "public_profiles").forEach { collection ->
                listRawCollection(token, collection)
                    .filter { it.id in uids }
                    .forEach { names += it.name }
            }
            listRawCollection(token, "email_registry")
                .filter { doc ->
                    doc.fields.firstScalar("uid", "accountUid") in uids
                }
                .forEach { names += it.name }
            listRawCollection(token, "public_chat_messages")
                .filter { doc ->
                    val fields = doc.fields
                    fields.firstScalar("uid", "senderId", "accountUid") in uids ||
                        fields.scalar("deviceId") in deviceIds
                }
                .forEach { names += it.name }

            names.chunked(400).forEach { chunk ->
                val writes = com.google.gson.JsonArray()
                chunk.forEach { name ->
                    writes.add(JsonObject().apply {
                        addProperty("delete", name)
                    })
                }
                val payload = JsonObject().apply { add("writes", writes) }
                val request = Request.Builder()
                    .url(
                        "https://firestore.googleapis.com/v1/projects/" +
                            "${AdminConfig.PROJECT_ID}/databases/(default)" +
                            "/documents:batchWrite"
                    )
                    .header("Authorization", "Bearer $token")
                    .post(
                        payload.toString()
                            .toRequestBody("application/json".toMediaType())
                    )
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val statuses = runCatching {
                            JsonParser.parseString(body).asJsonObject
                                .getAsJsonArray("status")
                        }.getOrNull()
                        if (statuses == null) {
                            firestoreDeleted += chunk.size
                        } else {
                            val successes = statuses.count { status ->
                                status.asJsonObject.get("code")?.asInt == 0
                            }
                            firestoreDeleted += successes
                            failed += (chunk.size - successes)
                                .coerceAtLeast(0)
                        }
                    } else {
                        failed += chunk.size
                        lastError =
                            "Hapus dokumen Firestore gagal (HTTP ${response.code})."
                    }
                }
            }
            NoEmailDeleteResult(
                authDeleted,
                firestoreDeleted,
                failed,
                "Selesai: $authDeleted akun Auth dan $firestoreDeleted " +
                    "dokumen Firestore tanpa email dihapus. " +
                    "$failed kegagalan. Data tanpa email yang belum pasti " +
                    "dan akun Owner dipertahankan.",
            )
        } catch (error: Throwable) {
            lastError = error.message ?: "Hapus data tanpa email gagal."
            NoEmailDeleteResult(
                authDeleted,
                firestoreDeleted,
                failed + 1,
                "Proses berhenti sebagian: $lastError. " +
                    "Data yang sudah terhapus tidak otomatis dipulihkan.",
            )
        }
    }

    data class BulkDeleteResult(
        val authDeleted: Int,
        val firestoreDeleted: Int,
        val failed: Int,
        val message: String,
    )

    /**
     * Menerbitkan sinyal versi agar client dapat menghapus cache lokal
     * ketika kembali online. Client harus mengimplementasikan listener
     * cacheClearVersion untuk menjalankan penghapusan lokal.
     */
    suspend fun requestClientCacheClear(): Boolean = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext false
        runCatching {
            val base = "https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents/config/app"
            val get = Request.Builder()
                .url(base)
                .header("Authorization", "Bearer $token")
                .build()
            val current = client.newCall(get).execute().use { response ->
                if (response.code == 404) 0L
                else if (!response.isSuccessful) {
                    lastError = "Baca konfigurasi cache gagal (HTTP ${response.code})."
                    return@withContext false
                } else {
                    val fields = JsonParser.parseString(response.body?.string().orEmpty())
                        .asJsonObject.getAsJsonObject("fields")
                    fields?.getAsJsonObject("cacheClearVersion")
                        ?.get("integerValue")?.asString?.toLongOrNull() ?: 0L
                }
            }
            val payload = JsonObject().apply {
                add("fields", JsonObject().apply {
                    add("cacheClearVersion", JsonObject().apply {
                        addProperty("integerValue", (current + 1).toString())
                    })
                    add("cacheClearScope", JsonObject().apply {
                        addProperty("stringValue", "all")
                    })
                    add("cacheClearAt", JsonObject().apply {
                        addProperty("integerValue", System.currentTimeMillis().toString())
                    })
                })
            }
            val patch = Request.Builder()
                .url(base + "?updateMask.fieldPaths=cacheClearVersion" +
                    "&updateMask.fieldPaths=cacheClearScope" +
                    "&updateMask.fieldPaths=cacheClearAt")
                .header("Authorization", "Bearer $token")
                .patch(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(patch).execute().use { response ->
                if (!response.isSuccessful) {
                    lastError = "Perintah bersihkan cache gagal (HTTP ${response.code})."
                }
                response.isSuccessful
            }
        }.getOrElse {
            lastError = "Perintah bersihkan cache gagal: ${it.message ?: "kesalahan jaringan"}"
            false
        }
    }

    /**
     * Hapus semua data pengguna, kecuali akun yang memiliki Owner Badge.
     * Konfigurasi aplikasi dan notifikasi tidak disentuh. Chat publik
     * dibersihkan seluruhnya. Auth memakai batchDelete, Firestore memakai
     * batchWrite dengan paginasi agar tidak berhenti pada 200 dokumen.
     */
    suspend fun deleteAllUserData(): BulkDeleteResult = withContext(Dispatchers.IO) {
        lastError = ""
        val token = accessToken() ?: return@withContext BulkDeleteResult(
            0, 0, 1, lastError.ifBlank { "Kredensial Admin belum benar." }
        )
        var authDeleted = 0
        var firestoreDeleted = 0
        var failed = 0

        try {
            val knownDevices = listDevices()
            val protectedOwnerUids = listPublicProfiles()
                .filter { it.bool("ownerBadge") }
                .map { it.get("uid")?.asString.orEmpty() }
                .filter { it.isNotBlank() }
                .toSet()
            val protectedDeviceIds = knownDevices
                .filter { it.get("accountUid")?.asString.orEmpty() in protectedOwnerUids }
                .map { it.get("deviceId")?.asString.orEmpty() }
                .filter { it.isNotBlank() }
                .toSet()
            val protectedOwnerEmails = knownDevices
                .filter { it.get("accountUid")?.asString.orEmpty() in protectedOwnerUids }
                .map { it.get("accountEmail")?.asString.orEmpty().lowercase() }
                .filter { it.isNotBlank() }
                .toSet()

            // Terbitkan sinyal sebelum Auth dan dokumen akun dihapus.
            if (!requestClientCacheClear()) failed++

            val authIds = mutableListOf<String>()
            var authPageToken = ""
            do {
                val url = buildString {
                    append("https://identitytoolkit.googleapis.com/v1/projects/")
                    append(AdminConfig.PROJECT_ID)
                    append("/accounts:batchGet?maxResults=1000")
                    if (authPageToken.isNotBlank()) {
                        append("&nextPageToken=")
                        append(java.net.URLEncoder.encode(authPageToken, "UTF-8"))
                    }
                }
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .build()
                val page = client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Daftar Firebase Auth gagal (HTTP ${response.code}): $body")
                    }
                    JsonParser.parseString(body).asJsonObject
                }
                page.getAsJsonArray("users")?.forEach { raw ->
                    val uid = raw.asJsonObject.get("localId")?.asString.orEmpty()
                    if (uid.isNotBlank() && uid !in protectedOwnerUids) authIds += uid
                }
                authPageToken = page.get("nextPageToken")
                    ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            } while (authPageToken.isNotBlank())

            authIds.chunked(1000).forEach { batch ->
                val payload = JsonObject().apply {
                    val ids = com.google.gson.JsonArray()
                    batch.forEach { ids.add(it) }
                    add("localIds", ids)
                    addProperty("force", true)
                }
                val request = Request.Builder()
                    .url("https://identitytoolkit.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/accounts:batchDelete")
                    .header("Authorization", "Bearer $token")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val errors = runCatching {
                            JsonParser.parseString(body).asJsonObject
                                .getAsJsonArray("errors")?.size() ?: 0
                        }.getOrDefault(0)
                        authDeleted += (batch.size - errors).coerceAtLeast(0)
                        failed += errors
                    } else {
                        failed += batch.size
                        lastError = "Hapus Firebase Auth gagal (HTTP ${response.code})."
                    }
                }
            }

            val collections = listOf(
                "accounts", "devices", "public_profiles",
                "public_chat_messages", "email_registry",
            )
            for (collection in collections) {
                var pageToken = ""
                do {
                    val url = buildString {
                        append("https://firestore.googleapis.com/v1/projects/")
                        append(AdminConfig.PROJECT_ID)
                        append("/databases/(default)/documents/")
                        append(collection)
                        append("?pageSize=300")
                        if (pageToken.isNotBlank()) {
                            append("&pageToken=")
                            append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                        }
                    }
                    val request = Request.Builder()
                        .url(url)
                        .header("Authorization", "Bearer $token")
                        .build()
                    val page = client.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        when {
                            response.code == 404 -> null
                            !response.isSuccessful -> throw IllegalStateException(
                                "Muat koleksi $collection gagal (HTTP ${response.code})."
                            )
                            else -> JsonParser.parseString(body).asJsonObject
                        }
                    } ?: break

                    val docs = page.getAsJsonArray("documents")
                    val names = docs?.mapNotNull { raw ->
                        val doc = raw.asJsonObject
                        val name = doc.get("name")?.asString.orEmpty()
                        val id = name.substringAfterLast("/")
                        val fields = doc.getAsJsonObject("fields")
                        val linkedUid = fields.firstScalar("accountUid", "uid", "ownerUid")
                        val keepOwner = when (collection) {
                            "accounts", "public_profiles" -> id in protectedOwnerUids
                            "devices" -> id in protectedDeviceIds || linkedUid in protectedOwnerUids
                            "email_registry" -> linkedUid in protectedOwnerUids ||
                                id.lowercase() in protectedOwnerEmails
                            else -> false
                        }
                        name.takeIf { it.isNotBlank() && !keepOwner }
                    }.orEmpty()

                    names.chunked(400).forEach { chunk ->
                        val writes = com.google.gson.JsonArray()
                        chunk.forEach { name ->
                            writes.add(JsonObject().apply { addProperty("delete", name) })
                        }
                        val payload = JsonObject().apply { add("writes", writes) }
                        val batchRequest = Request.Builder()
                            .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents:batchWrite")
                            .header("Authorization", "Bearer $token")
                            .post(payload.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        client.newCall(batchRequest).execute().use { response ->
                            val body = response.body?.string().orEmpty()
                            if (response.isSuccessful) {
                                val statuses = runCatching {
                                    JsonParser.parseString(body).asJsonObject
                                        .getAsJsonArray("status")
                                }.getOrNull()
                                if (statuses == null) {
                                    firestoreDeleted += chunk.size
                                } else {
                                    val successes = statuses.count { status ->
                                        status.asJsonObject.get("code")?.asInt == 0
                                    }
                                    firestoreDeleted += successes
                                    failed += (chunk.size - successes).coerceAtLeast(0)
                                }
                            } else {
                                failed += chunk.size
                                lastError = "Hapus koleksi $collection gagal (HTTP ${response.code})."
                            }
                        }
                    }
                    pageToken = page.get("nextPageToken")
                        ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                } while (pageToken.isNotBlank())
            }

            val message = "Selesai: $authDeleted akun Auth dan $firestoreDeleted dokumen Firestore dihapus. " +
                "$failed kegagalan. Akun Owner, config/app, dan notifications dipertahankan."
            BulkDeleteResult(authDeleted, firestoreDeleted, failed, message)
        } catch (error: Throwable) {
            lastError = error.message ?: "Pembersihan massal gagal."
            BulkDeleteResult(
                authDeleted, firestoreDeleted, failed + 1,
                "Proses berhenti sebagian: $lastError. Data yang sudah terhapus tidak otomatis dipulihkan."
            )
        }
    }

    /**
     * Owner Badge hanya dikelola dari dashboard. Tidak ada audit/history
     * pemberian atau pencabutan badge yang dibuat oleh fungsi ini.
     */
    suspend fun setOwnerBadge(
        uid: String,
        enabled: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        lastError = ""
        if (uid.isBlank()) {
            lastError = "Firebase User ID kosong."
            return@withContext false
        }
        val token = accessToken() ?: return@withContext false
        runCatching {
            val payload = JsonObject().apply {
                add("fields", JsonObject().apply {
                    add("ownerBadge", JsonObject().apply {
                        addProperty("booleanValue", enabled)
                    })
                })
            }
            val req = Request.Builder()
                .url(
                    "https://firestore.googleapis.com/v1/projects/" +
                        "${AdminConfig.PROJECT_ID}/databases/(default)" +
                        "/documents/public_profiles/${java.net.URLEncoder.encode(uid, "UTF-8")}" +
                        "?updateMask.fieldPaths=ownerBadge"
                )
                .header("Authorization", "Bearer $token")
                .patch(
                    payload.toString()
                        .toRequestBody("application/json".toMediaType())
                )
                .build()
            val updated = client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    lastError = "Perubahan Owner Badge gagal (HTTP ${response.code})."
                }
                response.isSuccessful
            }
            if (updated) clearOwnerBadgeHistory(token)
            updated
        }.getOrElse {
            lastError = "Perubahan Owner Badge gagal: ${it.message ?: "kesalahan jaringan"}"
            false
        }
    }

    private fun clearOwnerBadgeHistory(token: String) {
        var pageToken = ""
        do {
            val url = buildString {
                append("https://firestore.googleapis.com/v1/projects/")
                append(AdminConfig.PROJECT_ID)
                append("/databases/(default)/documents/admin_audit_logs?pageSize=300")
                if (pageToken.isNotBlank()) {
                    append("&pageToken=")
                    append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .build()
            val page = client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    lastError = "Membersihkan histori badge lama gagal (HTTP ${response.code})."
                    return
                }
                JsonParser.parseString(body).asJsonObject
            }
            val names = page.getAsJsonArray("documents")?.mapNotNull { raw ->
                val doc = raw.asJsonObject
                val action = doc.getAsJsonObject("fields").scalar("action")
                doc.get("name")?.asString
                    ?.takeIf { action.startsWith("owner_badge_") }
            }.orEmpty()
            if (names.isNotEmpty()) {
                val writes = com.google.gson.JsonArray()
                names.forEach { name ->
                    writes.add(JsonObject().apply { addProperty("delete", name) })
                }
                val payload = JsonObject().apply { add("writes", writes) }
                val delete = Request.Builder()
                    .url("https://firestore.googleapis.com/v1/projects/${AdminConfig.PROJECT_ID}/databases/(default)/documents:batchWrite")
                    .header("Authorization", "Bearer $token")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(delete).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = "Menghapus histori badge lama gagal (HTTP ${response.code})."
                        return
                    }
                }
            }
            pageToken = page.get("nextPageToken")
                ?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        } while (pageToken.isNotBlank())
    }

}
