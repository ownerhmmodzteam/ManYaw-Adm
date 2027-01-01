package app.manyaw.admin

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.gson.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/** ManYaw Admin Dashboard — semua sistem Firebase. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AdminApp() }
    }
}

// ---- Palet & ukuran seragam ----
private val Bg = Color(0xFF0B0B10)
private val CardBg = Color(0xFF17141F)
private val CardBorder = Color.White.copy(alpha = 0.12f)
private val Accent = Color(0xFFBF9FFF)
private val TextMain = Color.White
private val TextSoft = Color.White.copy(alpha = 0.72f)
private val TextFaint = Color.White.copy(alpha = 0.52f)
private val Red = Color(0xFFFF8A80)
private val Green = Color(0xFF69F0AE)
private val Amber = Color(0xFFFFD180)
private val CardShape = RoundedCornerShape(16.dp)

/** Placeholder client sebelum onboarding; bukan nama nyata. */
private const val PLACEHOLDER_NAME = "ManYaw-User"

private fun JsonObject.str(key: String): String =
    get(key)?.takeIf { !it.isJsonNull }
        ?.let { runCatching { it.asString }.getOrNull() }
        ?.trim().orEmpty()

private fun JsonObject.long(key: String): Long =
    get(key)?.let { runCatching { it.asLong }.getOrNull() } ?: 0L

private fun JsonObject.bool(key: String): Boolean =
    get(key)?.let { runCatching { it.asBoolean }.getOrNull() } ?: false

private fun JsonObject.int(key: String): Int =
    get(key)?.let { runCatching { it.asInt }.getOrNull() } ?: 0

/** Username nyata; kosong bila belum onboarding / placeholder. */
private fun JsonObject.realUsername(): String = str("username")
    .takeUnless {
        it.isBlank() || it == "-" ||
            it.equals(PLACEHOLDER_NAME, ignoreCase = true)
    }.orEmpty()

private fun JsonObject.isPlaceholder(): Boolean = realUsername().isBlank()

/**
 * Nama tampil: username nyata lebih dulu, lalu email akun.
 * Placeholder tidak pernah ditampilkan sebagai nama nyata.
 */
private fun JsonObject.displayName(): String =
    realUsername().ifBlank { str("accountEmail") }
        .ifBlank { "Belum onboarding" }

/**
 * Satu akun = satu card. Device dengan accountUid/email sama
 * digabung; data device lain tidak dihapus, tampil di detail.
 * Perwakilan card: device aktif terbaru (bukan yang sudah
 * digantikan install baru), lalu lastSeen paling baru.
 */
private data class AccountGroup(
    val primary: JsonObject,
    val devices: List<JsonObject>,
)

private fun JsonObject.isActiveDevice(): Boolean =
    get("active")?.let { runCatching { it.asBoolean }.getOrNull() } ?: true

private fun groupDevices(devices: List<JsonObject>): List<AccountGroup> {
    val grouped = LinkedHashMap<String, MutableList<JsonObject>>()
    devices.forEach { d ->
        val key = d.str("accountUid").ifBlank {
            d.str("accountEmail").lowercase()
        }.ifBlank { "device:" + d.str("deviceId") }
        grouped.getOrPut(key) { mutableListOf() }.add(d)
    }
    return grouped.values.map { group ->
        val primary = group.sortedWith(
            compareByDescending<JsonObject> { it.isActiveDevice() }
                .thenBy { it.bool("banned") }
                .thenByDescending { it.long("lastSeen") }
        ).first()
        AccountGroup(primary, group)
    }
}

private fun formatLastSeen(millis: Long): String {
    if (millis <= 0L) return "Belum tercatat"
    val date = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale("id", "ID"))
        .format(Date(millis))
    val diffMin = (System.currentTimeMillis() - millis) / 60_000L
    val relative = when {
        diffMin < 1 -> "baru saja"
        diffMin < 60 -> "$diffMin mnt lalu"
        diffMin < 60 * 24 -> "${diffMin / 60} jam lalu"
        diffMin < 60 * 24 * 30 -> "${diffMin / (60 * 24)} hari lalu"
        else -> ""
    }
    return if (relative.isBlank()) date else "$date · $relative"
}

private fun formatLastSeenShort(millis: Long): String {
    if (millis <= 0L) return "—"
    val diffMin = (System.currentTimeMillis() - millis) / 60_000L
    return when {
        diffMin < 1 -> "baru saja"
        diffMin < 60 -> "$diffMin mnt lalu"
        diffMin < 60 * 24 -> "${diffMin / 60} jam lalu"
        diffMin < 60 * 24 * 30 -> "${diffMin / (60 * 24)} hari lalu"
        else -> SimpleDateFormat("dd MMM yyyy", Locale("id", "ID"))
            .format(Date(millis))
    }
}

@Composable
private fun AdminApp() {
    var devices by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var profiles by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var ownerSearch by remember { mutableStateOf("") }
    var showDeleteAllDialog by remember { mutableStateOf(false) }
    var showCacheClearDialog by remember { mutableStateOf(false) }
    var deleteAllPhrase by remember { mutableStateOf("") }
    var noEmailPreview by remember {
    var resetBindingsPreview by remember {
        mutableStateOf<FirebaseAdmin.ResetBindingsPreview?>(null)
    }
    var resetBindingsPhrase by remember { mutableStateOf("") }
        mutableStateOf<FirebaseAdmin.NoEmailPreview?>(null)
    }
    var noEmailPhrase by remember { mutableStateOf("") }
    var bulkBusy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<JsonObject?>(null) }
    var search by remember { mutableStateOf("") }
    val context = LocalContext.current
    // Kredensial tersimpan terenkripsi di HP admin: cukup isi SEKALI,
    // sesudah itu aplikasi langsung siap tanpa isi ulang.
    var clientEmail by remember {
        mutableStateOf(SecureStore.get(context, "client_email"))
    }
    var privateKey by remember {
        mutableStateOf(SecureStore.get(context, "private_key"))
    }
    var showCredFields by remember {
        mutableStateOf(clientEmail.isBlank() || privateKey.isBlank())
    }
    var status by remember {
        mutableStateOf(
            if (clientEmail.isNotBlank() && privateKey.isNotBlank()) {
                "Kredensial tersimpan. Memuat device..."
            } else {
                "Tempel Client Email + Private Key sekali saja, " +
                    "atau tempel seluruh isi file JSON service account " +
                    "ke kolom Private Key."
            }
        )
    }
    var notifTitle by remember { mutableStateOf("") }
    var notifBody by remember { mutableStateOf("") }
    var cfgUpdated by remember { mutableStateOf(false) }
    var cfgClosed by remember { mutableStateOf(true) }
    var cfgMaintenance by remember { mutableStateOf(false) }
    var cfgVersion by remember { mutableStateOf("4.0") }
    var cfgVersionCode by remember { mutableStateOf("0") }
    var cfgSha256 by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun load() {
        scope.launch {
            status = "Memuat dari Firebase..."
            devices = FirebaseAdmin.listDevices()
            profiles = FirebaseAdmin.listPublicProfiles()
            val cfg = FirebaseAdmin.getAppConfig()
            cfgUpdated = cfg.updated
            cfgClosed = cfg.closed
            cfgMaintenance = cfg.maintenance
            cfgVersion = cfg.version
            cfgVersionCode = cfg.versionCode.toString()
            cfgSha256 = cfg.sha256
            status = when {
                devices.isNotEmpty() -> "${devices.size} device terdaftar."
                FirebaseAdmin.lastError.isNotBlank() -> FirebaseAdmin.lastError
                else -> "Belum ada device. Buka ManYaw client sekali " +
                    "agar terdaftar, lalu muat lagi."
            }
        }
    }
    LaunchedEffect(Unit) {
        if (clientEmail.isNotBlank() && privateKey.isNotBlank()) {
            AdminConfig.CLIENT_EMAIL = clientEmail.trim()
            AdminConfig.PRIVATE_KEY = privateKey.trim()
            load()
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            background = Bg,
            surface = CardBg,
            onSurface = TextMain,
        )
    ) {
        // Sedikit diperkecil agar tidak terasa zoom/kepenuhan,
        // tanpa mengecilkan teks sampai sulit dibaca.
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(
                density.density * 0.9f, density.fontScale,
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = Bg) {
                val allGroups = remember(devices) { groupDevices(devices) }
                val visible = remember(allGroups, search) {
                    val q = search.trim().lowercase()
                    if (q.isBlank()) allGroups else allGroups.filter { g ->
                        g.devices.any { d ->
                            d.displayName().lowercase().contains(q) ||
                                d.str("accountEmail").lowercase().contains(q) ||
                                d.str("deviceId").lowercase().contains(q)
                        }
                    }
                }
                // Device Manager 4 kolom, lanjut ke bawah.
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxSize()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(span = { GridItemSpan(4) }) {
                        Column(
                            Modifier.padding(top = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            HeaderCard(status)
                            if (!showCredFields) {
                                Row(
                                    horizontalArrangement =
                                        Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = { load() },
                                        modifier = Modifier.weight(1f)
                                            .height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("Muat Device") }
                                    OutlinedButton(
                                        onClick = { showCredFields = true },
                                        modifier = Modifier.weight(1f)
                                            .height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("Ganti Kredensial") }
                                }
                            } else {
                                SectionCard("Kredensial Firebase") {
                                    AdminField(
                                        value = clientEmail,
                                        onValueChange = { clientEmail = it },
                                        label = "Client Email",
                                        singleLine = true,
                                    )
                                    AdminField(
                                        value = privateKey,
                                        onValueChange = { privateKey = it },
                                        label = "Private Key / isi file JSON",
                                        minLines = 2, maxLines = 4,
                                    )
                                    Button(
                                        onClick = {
                                            val pasted = privateKey.trim()
                                            if (pasted.startsWith("{")) {
                                                runCatching {
                                                    val obj = com.google.gson
                                                        .JsonParser
                                                        .parseString(pasted)
                                                        .asJsonObject
                                                    obj.get("client_email")
                                                        ?.asString
                                                        ?.let {
                                                            clientEmail = it
                                                        }
                                                    obj.get("private_key")
                                                        ?.asString
                                                        ?.let {
                                                            privateKey = it
                                                        }
                                                }
                                            }
                                            clientEmail = clientEmail.trim()
                                                .trim('"', ',', ' ')
                                            privateKey = privateKey.trim()
                                            if (!clientEmail.contains("@") ||
                                                privateKey.length < 100
                                            ) {
                                                status = "Client Email / " +
                                                    "Private Key belum lengkap."
                                            } else {
                                                AdminConfig.CLIENT_EMAIL =
                                                    clientEmail
                                                AdminConfig.PRIVATE_KEY =
                                                    privateKey
                                                FirebaseAdmin
                                                    .invalidateToken()
                                                SecureStore.put(
                                                    context, "client_email",
                                                    clientEmail,
                                                )
                                                SecureStore.put(
                                                    context, "private_key",
                                                    privateKey,
                                                )
                                                showCredFields = false
                                                status = "Kredensial " +
                                                    "tersimpan. Muat device..."
                                                load()
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                            .height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("Simpan Sekali + Muat Device") }
                                }
                            }

                            SectionCard("Pengaturan Aplikasi") {
                                SwitchRow("Update Tersedia", cfgUpdated) {
                                    cfgUpdated = it
                                }
                                SwitchRow(
                                    "Dialog Update Bisa Ditutup", cfgClosed,
                                ) { cfgClosed = it }
                                SwitchRow(
                                    "Tutup / Maintenance", cfgMaintenance,
                                ) { cfgMaintenance = it }
                                AdminField(
                                    value = cfgVersion,
                                    onValueChange = { cfgVersion = it },
                                    label = "Versi Terbaru",
                                    singleLine = true,
                                )
                                AdminField(
                                    value = cfgVersionCode,
                                    onValueChange = { cfgVersionCode = it },
                                    label = "Version Code Terbaru",
                                    singleLine = true,
                                )
                                AdminField(
                                    value = cfgSha256,
                                    onValueChange = { cfgSha256 = it },
                                    label = "SHA-256 Aplikasi Resmi",
                                )
                                Button(
                                    onClick = {
                                        scope.launch {
                                            status =
                                                "Menyimpan pengaturan..."
                                            status = if (
                                                FirebaseAdmin.setAppConfig(
                                                    FirebaseAdmin.AppConfig(
                                                        updated = cfgUpdated,
                                                        closed = cfgClosed,
                                                        maintenance =
                                                            cfgMaintenance,
                                                        version = cfgVersion
                                                            .trim()
                                                            .ifBlank { "1.0" },
                                                        versionCode =
                                                            cfgVersionCode
                                                                .trim()
                                                                .toLongOrNull()
                                                                ?: 0,
                                                        sha256 = cfgSha256
                                                            .trim(),
                                                    )
                                                )
                                            ) {
                                                "Pengaturan tersimpan, " +
                                                    "langsung berlaku realtime."
                                            } else {
                                                FirebaseAdmin.lastError
                                                    .ifBlank {
                                                        "Gagal simpan " +
                                                            "pengaturan."
                                                    }
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                        .height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) { Text("Simpan Pengaturan") }
                            }

                            SectionCard("Kirim Notifikasi") {
                                AdminField(
                                    value = notifTitle,
                                    onValueChange = { notifTitle = it },
                                    label = "Judul notifikasi",
                                    singleLine = true,
                                )
                                AdminField(
                                    value = notifBody,
                                    onValueChange = { notifBody = it },
                                    label = "Isi notifikasi",
                                )
                                Button(
                                    onClick = {
                                        if (notifTitle.isBlank() ||
                                            notifBody.isBlank()
                                        ) {
                                            status = "Judul dan isi " +
                                                "notifikasi wajib diisi dulu."
                                        } else scope.launch {
                                            status =
                                                "Mengirim notifikasi..."
                                            status = if (
                                                FirebaseAdmin
                                                    .sendNotification(
                                                        notifTitle.trim(),
                                                        notifBody.trim(),
                                                    )
                                            ) {
                                                "Notifikasi terkirim ke " +
                                                    "semua user client."
                                            } else {
                                                FirebaseAdmin.lastError
                                                    .ifBlank {
                                                        "Gagal kirim " +
                                                            "notifikasi."
                                                    }
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                        .height(48.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) { Text("Kirim ke Semua User") }
                            }

                            SectionCard("Owner Badge") {
                                Text(
                                    "Cari akun berdasarkan email yang terdaftar, lalu berikan atau cabut Owner Badge. Perubahan tidak membuat riwayat badge.",
                                    color = TextFaint, fontSize = 12.sp,
                                )
                                AdminField(
                                    value = ownerSearch,
                                    onValueChange = { ownerSearch = it },
                                    label = "Cari email / username / Firebase UID",
                                    singleLine = true,
                                )
                                val profileByUid = profiles.associateBy { it.str("uid") }
                                val ownerTargets = devices
                                    .filter { it.str("accountUid").isNotBlank() }
                                    .distinctBy { it.str("accountUid") }
                                    .map { device ->
                                        val uid = device.str("accountUid")
                                        val profile = profileByUid[uid]
                                        JsonObject().apply {
                                            addProperty("uid", uid)
                                            addProperty("email", device.str("accountEmail"))
                                            addProperty(
                                                "username",
                                                profile?.str("username")
                                                    ?.ifBlank { device.str("username") }
                                                    ?: device.str("username"),
                                            )
                                            addProperty(
                                                "ownerBadge",
                                                profile?.bool("ownerBadge") ?: false,
                                            )
                                        }
                                    }
                                val query = ownerSearch.trim().lowercase()
                                val ownerMatches = ownerTargets.filter { target ->
                                    query.isBlank() ||
                                        target.str("email").lowercase().contains(query) ||
                                        target.str("username").lowercase().contains(query) ||
                                        target.str("uid").lowercase().contains(query)
                                }
                                Text(
                                    "${ownerTargets.count { it.bool("ownerBadge") }} pemegang Owner Badge dari ${ownerTargets.size} akun terhubung.",
                                    color = TextFaint, fontSize = 12.sp,
                                )
                                if (ownerMatches.isEmpty()) {
                                    Text(
                                        "Akun tidak ditemukan. Pastikan akun sudah terhubung ke Firebase Auth dan Device.",
                                        color = TextFaint, fontSize = 12.sp,
                                    )
                                }
                                ownerMatches.take(20).forEach { target ->
                                    val targetUid = target.str("uid")
                                    val hasOwner = target.bool("ownerBadge")
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                target.str("email").ifBlank { "Email tidak tersedia" },
                                                color = TextMain,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 12.sp,
                                            )
                                            Text(
                                                target.str("username") + " · " + targetUid,
                                                color = TextFaint,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                scope.launch {
                                                    status = if (FirebaseAdmin.setOwnerBadge(targetUid, !hasOwner)) {
                                                        profiles = FirebaseAdmin.listPublicProfiles()
                                                        devices = FirebaseAdmin.listDevices()
                                                        if (hasOwner) "Owner Badge dicabut untuk ${target.str("email")}."
                                                        else "Owner Badge diberikan untuk ${target.str("email")}."
                                                    } else {
                                                        FirebaseAdmin.lastError.ifBlank {
                                                            "Gagal mengubah Owner Badge."
                                                        }
                                                    }
                                                }
                                            },
                                            enabled = targetUid.isNotBlank(),
                                        ) {
                                            Text(if (hasOwner) "Cabut" else "Berikan")
                                        }
                                    }
                                }
                            }

                            SectionCard("Pembersihan Data") {
                                Text(
                                    "Hapus data akun pengguna secara massal. Akun yang memiliki Owner Badge tetap dipertahankan agar akses Owner tidak ikut terhapus.",
                                    color = TextFaint, fontSize = 12.sp,
                                )
                                Button(
                                    onClick = { showDeleteAllDialog = true },
                                    enabled = !bulkBusy,
                                    modifier = Modifier.fillMaxWidth().height(48.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Red),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text(if (bulkBusy) "Sedang menghapus..." else "Hapus Semua Data Pengguna")
                                }
                                Text(
                                    "Mencakup Firebase Auth, accounts, devices, public_profiles, email_registry, dan seluruh pesan Chat Public. Konfigurasi aplikasi serta notifikasi tidak dihapus.",
                                    color = TextFaint, fontSize = 11.sp,
                                )
                                OutlinedButton(
                                    onClick = {
                                        bulkBusy = true
                                        scope.launch {
                                            status = "Memindai data login tanpa email..."
                                            val preview =
                                                FirebaseAdmin.previewNoEmailLoginData()
                                            bulkBusy = false
                                            if (preview.error.isNotBlank()) {
                                                status = preview.error
                                            } else {
                                                noEmailPreview = preview
                                                noEmailPhrase = ""
                                                status = "Scan selesai: " +
                                                    "${preview.candidateDeviceIds.size} kandidat " +
                                                    "data tanpa email."
                                            }
                                        }
                                    },
                                    enabled = !bulkBusy,
                                    modifier = Modifier.fillMaxWidth().height(46.dp),
                                ) {
                                    Text("Hapus Data Tanpa Email")
                                }
                                Text(
                                    "Scan dulu tanpa menghapus. Hanya data tanpa email yang berpola palsu/kosong yang menjadi kandidat; data beraktivitas nyata dan akun Owner dikecualikan.",
                                    color = TextFaint, fontSize = 11.sp,
                                )
                                OutlinedButton(
                                    onClick = {
                                        bulkBusy = true
                                        scope.launch {
                                            status =
                                                "Memindai semua ikatan akun..."
                                            val preview = FirebaseAdmin
                                                .previewResetAllBindings()
                                            bulkBusy = false
                                            if (preview.error.isNotBlank()) {
                                                status = preview.error
                                            } else {
                                                resetBindingsPreview = preview
                                                resetBindingsPhrase = ""
                                                status = "Scan ikatan selesai."
                                            }
                                        }
                                    },
                                    enabled = !bulkBusy,
                                    modifier = Modifier.fillMaxWidth()
                                        .height(46.dp),
                                ) {
                                    Text("Reset Semua Ikatan Akun")
                                }
                                Text(
                                    "Mengosongkan accounts.deviceId, menghapus semua devices dan email_registry. Firebase Auth, username, dan library tetap; status ban device ikut hilang.",
                                    color = TextFaint, fontSize = 11.sp,
                                )
                                OutlinedButton(
                                    onClick = { showCacheClearDialog = true },
                                    enabled = !bulkBusy,
                                    modifier = Modifier.fillMaxWidth().height(46.dp),
                                ) {
                                    Text("Bersihkan Cache Semua Client")
                                }
                                Text(
                                    "Membersihkan data cache di Firestore dan mengirim cacheClearVersion=all ke semua client. Client perlu versi yang mendukung sinyal ini.",
                                    color = TextFaint, fontSize = 11.sp,
                                )
                            }

                            Column(
                                verticalArrangement =
                                    Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "Device Manager (" + visible.size +
                                        " akun · ${devices.size} device)",
                                    style = MaterialTheme.typography
                                        .titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = TextMain,
                                )
                                Text(
                                    "Satu akun satu kartu. Ketuk untuk detail, " +
                                        "daftar device terkait, history, " +
                                        "ganti nama, ban, dan notifikasi.",
                                    color = TextFaint, fontSize = 12.sp,
                                )
                                StatsRow(devices)
                                AdminField(
                                    value = search,
                                    onValueChange = { search = it },
                                    label = "Cari nama / email / Device ID",
                                    singleLine = true,
                                )
                                if (visible.isEmpty()) {
                                    Text(
                                        if (devices.isEmpty()) {
                                            "Belum ada device tampil."
                                        } else {
                                            "Tidak ada device cocok " +
                                                "dengan pencarian."
                                        },
                                        color = TextFaint, fontSize = 13.sp,
                                    )
                                }
                            }
                        }
                    }
                    items(
                        visible,
                        key = { it.primary.str("deviceId") },
                    ) { group ->
                        DeviceCard(group.primary, group.devices.size) {
                            selected = group.primary
                        }
                    }
                    item(span = { GridItemSpan(4) }) {
                        Spacer(Modifier.height(20.dp))
                    }
                }
            }
        }
    }

    resetBindingsPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = {
                if (!bulkBusy) {
                    resetBindingsPreview = null
                    resetBindingsPhrase = ""
                }
            },
            title = { Text("Reset semua ikatan akun?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Accounts: ${preview.accounts} " +
                            "(${preview.boundAccounts} terikat device)\n" +
                            "Devices yang dihapus: ${preview.devices} " +
                            "(${preview.bannedDevices} banned)\n" +
                            "email_registry yang dihapus: " +
                            "${preview.emailRegistry}\n\n" +
                            "Firebase Auth, email, username, dan library " +
                            "tetap. Semua user harus login lagi untuk " +
                            "mengikat device. Status ban device hilang.",
                        color = TextSoft,
                    )
                    AdminField(
                        value = resetBindingsPhrase,
                        onValueChange = { resetBindingsPhrase = it },
                        label = "Ketik RESET SEMUA IKATAN",
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !bulkBusy &&
                        resetBindingsPhrase.trim() ==
                            "RESET SEMUA IKATAN",
                    onClick = {
                        bulkBusy = true
                        scope.launch {
                            val result =
                                FirebaseAdmin.resetAllBindings()
                            bulkBusy = false
                            resetBindingsPreview = null
                            resetBindingsPhrase = ""
                            status = result.message
                            load()
                        }
                    },
                ) { Text("Reset Semua", color = Red) }
            },
            dismissButton = {
                TextButton(
                    enabled = !bulkBusy,
                    onClick = {
                        resetBindingsPreview = null
                        resetBindingsPhrase = ""
                    },
                ) { Text("Batal") }
            },
        )
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!bulkBusy) {
                    showDeleteAllDialog = false
                    deleteAllPhrase = ""
                }
            },
            title = { Text("Hapus seluruh data pengguna?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Tindakan ini menghapus akun Firebase Auth dan seluruh dokumen pengguna, termasuk riwayat Chat Public. Akun Owner Badge, konfigurasi aplikasi, dan notifikasi dipertahankan. Penghapusan tidak dapat dibatalkan.",
                        color = TextSoft,
                    )
                    AdminField(
                        value = deleteAllPhrase,
                        onValueChange = { deleteAllPhrase = it },
                        label = "Ketik HAPUS SEMUA untuk konfirmasi",
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !bulkBusy && deleteAllPhrase.trim() == "HAPUS SEMUA",
                    onClick = {
                        bulkBusy = true
                        showDeleteAllDialog = false
                        scope.launch {
                            status = "Menghapus seluruh data pengguna..."
                            val result = FirebaseAdmin.deleteAllUserData()
                            devices = FirebaseAdmin.listDevices()
                            profiles = FirebaseAdmin.listPublicProfiles()
                            bulkBusy = false
                            deleteAllPhrase = ""
                            status = result.message
                        }
                    },
                ) { Text("Hapus Permanen", color = Red) }
            },
            dismissButton = {
                TextButton(
                    enabled = !bulkBusy,
                    onClick = {
                        showDeleteAllDialog = false
                        deleteAllPhrase = ""
                    },
                ) { Text("Batal") }
            },
        )
    }

    noEmailPreview?.let { preview ->
        AlertDialog(
            onDismissRequest = {
                if (!bulkBusy) {
                    noEmailPreview = null
                    noEmailPhrase = ""
                }
            },
            title = { Text("Hapus data login tanpa email?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Kandidat: ${preview.candidateDeviceIds.size} device, " +
                            "${preview.candidateUids.size} UID, " +
                            "${preview.accountDocuments} dokumen accounts " +
                            "(${preview.orphanAccountUids.size} accounts yatim). " +
                            "${preview.excludedNoEmail} data tanpa email " +
                            "dikecualikan karena belum pasti atau Owner.",
                        color = TextSoft,
                    )
                    if (preview.examples.isNotEmpty()) {
                        Text(
                            "Contoh kandidat:\n" +
                                preview.examples.joinToString("\n"),
                            color = TextFaint,
                            fontSize = 12.sp,
                        )
                    }
                    Text(
                        "Penghapusan mencakup Firebase Auth, accounts, devices, email_registry, public_profiles, dan pesan chat terkait kandidat. Tindakan ini tidak dapat dibatalkan.",
                        color = TextSoft,
                    )
                    AdminField(
                        value = noEmailPhrase,
                        onValueChange = { noEmailPhrase = it },
                        label = "Ketik HAPUS TANPA EMAIL untuk konfirmasi",
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !bulkBusy &&
                        (preview.candidateDeviceIds.isNotEmpty() ||
                            preview.candidateUids.isNotEmpty()) &&
                        noEmailPhrase.trim() == "HAPUS TANPA EMAIL",
                    onClick = {
                        val expected = preview.candidateDeviceIds
                        val expectedUids = preview.candidateUids
                        bulkBusy = true
                        noEmailPreview = null
                        scope.launch {
                            status = "Menghapus data login tanpa email..."
                            val result =
                                FirebaseAdmin.deleteNoEmailLoginData(
                                    expected,
                                    expectedUids,
                                )
                            devices = FirebaseAdmin.listDevices()
                            profiles = FirebaseAdmin.listPublicProfiles()
                            bulkBusy = false
                            noEmailPhrase = ""
                            status = result.message
                        }
                    },
                ) { Text("Hapus Permanen", color = Red) }
            },
            dismissButton = {
                TextButton(
                    enabled = !bulkBusy,
                    onClick = {
                        noEmailPreview = null
                        noEmailPhrase = ""
                    },
                ) { Text("Batal") }
            },
        )
    }

    if (showCacheClearDialog) {
        AlertDialog(
            onDismissRequest = { showCacheClearDialog = false },
            title = { Text("Bersihkan cache semua client?") },
            text = {
                Text(
                    "Tindakan ini menghapus riwayat Chat Public, library riwayat/favorit cloud, dan history device. Semua client yang mendukung cacheClearVersion juga akan menghapus cache lokal seperti username tersimpan, Room, favorit, watch history, serta cache gambar ketika kembali online. Username akun di server tetap dipertahankan.",
                    color = TextSoft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCacheClearDialog = false
                        scope.launch {
                            status = "Menghapus cache server dan mengirim perintah ke client..."
                            status = FirebaseAdmin.clearAllClientCaches()
                        }
                    },
                ) { Text("Kirim Perintah") }
            },
            dismissButton = {
                TextButton(onClick = { showCacheClearDialog = false }) {
                    Text("Batal")
                }
            },
        )
    }

    selected?.let { device ->
        DeviceDetailDialog(
            device = device,
            relatedDevices = groupDevices(devices)
                .firstOrNull { g ->
                    g.devices.any { it.str("deviceId") == device.str("deviceId") }
                }?.devices ?: listOf(device),
            onSelectDevice = { selected = it },
            initialNotifTitle = notifTitle,
            initialNotifBody = notifBody,
            onDismiss = { selected = null },
            onStatus = { status = it },
            onChanged = {
                selected = null
                load()
            },
        )
    }
}

@Composable
private fun HeaderCard(status: String) {
    Card(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, CardBorder, CardShape),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = CardBg),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "ManYaw Admin Dashboard",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = TextMain,
            )
            Text(
                "Firebase: ${AdminConfig.PROJECT_ID}",
                color = TextFaint, fontSize = 12.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(status, color = TextSoft, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, CardBorder, CardShape),
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = CardBg),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TextMain,
            )
            content()
        }
    }
}

@Composable
private fun AdminField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    password: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = if (password) {
            androidx.compose.ui.text.input.PasswordVisualTransformation()
        } else androidx.compose.ui.text.input.VisualTransformation.None,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextMain,
            unfocusedTextColor = TextMain,
            focusedBorderColor = Accent,
            unfocusedBorderColor = CardBorder,
            focusedLabelColor = Accent,
            unfocusedLabelColor = TextFaint,
            cursorColor = Accent,
        ),
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(44.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextMain, fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun StatsRow(devices: List<JsonObject>) {
    val banned = devices.count { it.bool("banned") }
    val pending = devices.count { it.isPlaceholder() }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatBox("Total", devices.size.toString(), Modifier.weight(1f))
        StatBox(
            "Aktif", (devices.size - banned).toString(),
            Modifier.weight(1f),
        )
        StatBox("Banned", banned.toString(), Modifier.weight(1f))
        StatBox(
            "Belum onboarding", pending.toString(), Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatBox(label: String, value: String, modifier: Modifier) {
    Card(
        modifier = modifier.border(1.dp, CardBorder, RoundedCornerShape(12.dp)),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
    ) {
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                value, color = TextMain, fontSize = 17.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Text(
                label, color = TextFaint, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusPill(banned: Boolean, placeholder: Boolean) {
    val (text, color) = when {
        banned -> "BANNED" to Red
        placeholder -> "BELUM ONBOARDING" to Amber
        else -> "AKTIF" to Green
    }
    Box(
        Modifier.background(
            color.copy(alpha = 0.14f), RoundedCornerShape(999.dp),
        ).border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            text, color = color, fontSize = 9.sp,
            fontWeight = FontWeight.Bold, maxLines = 1,
        )
    }
}

@Composable
private fun DeviceCard(device: JsonObject, deviceCount: Int = 1, onClick: () -> Unit) {
    val banned = device.bool("banned")
    val placeholder = device.isPlaceholder()
    val email = device.str("accountEmail")
    Card(
        modifier = Modifier.fillMaxWidth().height(132.dp)
            .border(
                1.dp,
                if (banned) Red.copy(alpha = 0.55f) else CardBorder,
                CardShape,
            )
            .clickable { onClick() },
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = CardBg),
    ) {
        Column(
            Modifier.fillMaxSize().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                device.displayName(),
                fontWeight = FontWeight.Bold,
                color = TextMain,
                fontSize = 13.sp, lineHeight = 16.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    placeholder && email.isNotBlank() -> "belum onboarding"
                    placeholder -> device.str("deviceId").take(10) + "…"
                    email.isNotBlank() -> email
                    else -> device.str("deviceId").take(10) + "…"
                },
                color = TextFaint, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (deviceCount > 1) Text(
                "$deviceCount DEVICE · 1 AKUN",
                color = Amber, fontSize = 8.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            StatusPill(banned, placeholder)
            Text(
                "Baca ${device.int("historyCount")} · " +
                    "Tonton ${device.int("watchHistoryCount")}",
                color = TextSoft, fontSize = 10.sp, maxLines = 1,
            )
            Text(
                formatLastSeenShort(device.long("lastSeen")),
                color = TextFaint, fontSize = 10.sp, maxLines = 1,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = TextMain) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            label, color = TextFaint, fontSize = 12.sp,
            modifier = Modifier.width(128.dp),
        )
        SelectionContainer(Modifier.weight(1f)) {
            Text(value, color = valueColor, fontSize = 13.sp)
        }
    }
}

@Composable
private fun HistorySection(title: String, items: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "$title (${items.size})",
            fontWeight = FontWeight.Bold, color = TextMain, fontSize = 14.sp,
        )
        if (items.isEmpty()) {
            Text("Belum ada data.", color = TextFaint, fontSize = 13.sp)
        } else {
            items.forEachIndexed { index, item ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${index + 1}.", color = TextFaint, fontSize = 12.sp,
                        modifier = Modifier.width(28.dp),
                    )
                    Text(
                        item, color = TextSoft, fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceDetailDialog(
    device: JsonObject,
    relatedDevices: List<JsonObject> = listOf(device),
    onSelectDevice: (JsonObject) -> Unit = {},
    initialNotifTitle: String,
    initialNotifBody: String,
    onDismiss: () -> Unit,
    onStatus: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val deviceId = device.str("deviceId")
    val banned = device.bool("banned")
    val placeholder = device.isPlaceholder()
    val email = device.str("accountEmail")
    val token = device.str("fcmToken")
    var nameDraft by remember(deviceId) {
        mutableStateOf(device.realUsername())
    }
    var titleDraft by remember(deviceId) {
        mutableStateOf(initialNotifTitle)
    }
    var bodyDraft by remember(deviceId) {
        mutableStateOf(initialNotifBody)
    }
    val reading = device.str("historyText")
        .lines().filter { it.isNotBlank() }
    val watching = device.str("watchHistoryText")
        .lines().filter { it.isNotBlank() }
    var confirmDelete by remember(deviceId) { mutableStateOf(false) }
    var confirmUnbind by remember(deviceId) { mutableStateOf(false) }
    var deleting by remember(deviceId) { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f)
                .border(1.dp, CardBorder, CardShape),
            shape = CardShape,
            color = CardBg,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            device.displayName(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = TextMain,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        StatusPill(banned, placeholder)
                    }
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        InfoRow(
                            "Username",
                            device.realUsername().ifBlank {
                                "— (placeholder $PLACEHOLDER_NAME, " +
                                    "belum onboarding)"
                            },
                        )
                        InfoRow(
                            "Email akun",
                            email.ifBlank { "—" },
                        )
                        if (relatedDevices.size > 1) InfoRow(
                            "Device terkait",
                            "${relatedDevices.size} device · 1 akun",
                            Amber,
                        )
                        InfoRow("Device ID", deviceId.ifBlank { "—" })
                        InfoRow(
                            "Status",
                            if (banned) "BANNED" else "Aktif",
                            if (banned) Red else Green,
                        )
                        InfoRow(
                            "Terakhir terlihat",
                            formatLastSeen(device.long("lastSeen")),
                        )
                        device.str("latestRecent").takeIf { it.isNotBlank() }
                            ?.let { InfoRow("Terbaru", it) }
                        InfoRow(
                            "Versi aplikasi",
                            device.str("appVersion").ifBlank { "—" },
                        )
                        InfoRow(
                            "Token notifikasi",
                            if (token.isNotBlank()) "Ada" else "Tidak ada",
                        )
                        InfoRow(
                            "Akun terikat",
                            if (email.isNotBlank() ||
                                device.str("accountUid").isNotBlank()
                            ) "Ya" else "Tidak",
                        )
                    }

                    if (relatedDevices.size > 1) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Device Terkait (${relatedDevices.size})",
                                fontWeight = FontWeight.Bold,
                                color = TextMain, fontSize = 14.sp,
                            )
                            Text(
                                "Email/akun sama digabung satu kartu. " +
                                    "Ketuk device untuk mengelola device itu; " +
                                    "data tidak dihapus.",
                                color = TextFaint, fontSize = 12.sp,
                            )
                            relatedDevices.forEach { rel ->
                                val isCurrent =
                                    rel.str("deviceId") == deviceId
                                Card(
                                    modifier = Modifier.fillMaxWidth()
                                        .border(
                                            1.dp,
                                            if (isCurrent) Accent
                                            else CardBorder,
                                            RoundedCornerShape(12.dp),
                                        )
                                        .clickable {
                                            if (!isCurrent) {
                                                onSelectDevice(rel)
                                            }
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = CardBg,
                                    ),
                                ) {
                                    Column(
                                        Modifier.padding(12.dp),
                                        verticalArrangement =
                                            Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            rel.displayName() + when {
                                                isCurrent -> " · ditampilkan"
                                                rel.isActiveDevice() ->
                                                    " · aktif"
                                                else -> " · device lama"
                                            },
                                            color = TextMain,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            rel.str("deviceId"),
                                            color = TextFaint,
                                            fontSize = 11.sp, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            (if (rel.bool("banned")) {
                                                "BANNED · "
                                            } else "") +
                                                formatLastSeen(
                                                    rel.long("lastSeen")
                                                ),
                                            color = if (rel.bool("banned")) {
                                                Red
                                            } else TextSoft,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Ganti Username",
                            fontWeight = FontWeight.Bold,
                            color = TextMain, fontSize = 14.sp,
                        )
                        AdminField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it },
                            label = "Username baru",
                            singleLine = true,
                        )
                        Button(
                            onClick = {
                                val newName = nameDraft.trim()
                                if (newName.length <= 3) {
                                    onStatus(
                                        "Username harus lebih dari " +
                                            "3 karakter."
                                    )
                                } else scope.launch {
                                    if (FirebaseAdmin.setUsername(
                                            deviceId, newName,
                                        )
                                    ) {
                                        onStatus(
                                            "Username diganti jadi " +
                                                "$newName. Client " +
                                                "mengikuti saat dibuka."
                                        )
                                        onChanged()
                                    } else {
                                        onStatus(
                                            FirebaseAdmin.lastError
                                                .ifBlank {
                                                    "Gagal ganti username."
                                                }
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Simpan Nama User") }
                    }

                    HistorySection("Watch History (Anime/Donghua)", watching)
                    HistorySection("Reading History", reading)

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Notifikasi ke Device Ini",
                            fontWeight = FontWeight.Bold,
                            color = TextMain, fontSize = 14.sp,
                        )
                        AdminField(
                            value = titleDraft,
                            onValueChange = { titleDraft = it },
                            label = "Judul notifikasi",
                            singleLine = true,
                        )
                        AdminField(
                            value = bodyDraft,
                            onValueChange = { bodyDraft = it },
                            label = "Isi notifikasi",
                        )
                        OutlinedButton(
                            onClick = {
                                when {
                                    titleDraft.isBlank() ||
                                        bodyDraft.isBlank() ->
                                        onStatus(
                                            "Isi judul + isi notifikasi " +
                                                "dulu."
                                        )
                                    token.isBlank() ->
                                        onStatus(
                                            "Device ini belum punya " +
                                                "token notifikasi."
                                        )
                                    else -> scope.launch {
                                        onStatus(
                                            if (FirebaseAdmin
                                                    .sendNotification(
                                                        titleDraft.trim(),
                                                        bodyDraft.trim(),
                                                        token,
                                                    )
                                            ) {
                                                "Notifikasi terkirim ke " +
                                                    "device ini."
                                            } else {
                                                FirebaseAdmin.lastError
                                                    .ifBlank {
                                                        "Gagal kirim " +
                                                            "notifikasi."
                                                    }
                                            }
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Kirim Notifikasi ke Device Ini") }
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                if (FirebaseAdmin.setBanned(
                                        deviceId, !banned,
                                    )
                                ) {
                                    onStatus(
                                        if (banned) {
                                            "${device.displayName()} " +
                                                "di-unban."
                                        } else {
                                            "${device.displayName()} " +
                                                "dibanned."
                                        }
                                    )
                                    onChanged()
                                } else {
                                    onStatus(
                                        FirebaseAdmin.lastError.ifBlank {
                                            "Gagal mengubah status ban."
                                        }
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (banned) {
                                Color(0xFF1B5E20)
                            } else Color(0xFFB71C1C),
                            contentColor = Color.White,
                        ),
                    ) { Text(if (banned) "Unban Device" else "Ban Device") }

                    OutlinedButton(
                        onClick = { confirmUnbind = true },
                        enabled = !deleting,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Lepas Ikatan Device")
                    }
                    Text(
                        "Menghapus dokumen device dan mengosongkan " +
                            "accounts.deviceId. Akun, email, username, " +
                            "dan library tetap ada; login berikutnya " +
                            "mengikat satu device baru.",
                        color = TextFaint, fontSize = 12.sp,
                    )

                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = !deleting,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Red,
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, Red,
                        ),
                    ) {
                        Text(
                            if (deleting) "Menghapus..." else
                                "Hapus Data User"
                        )
                    }
                    Text(
                        "Menghapus dokumen device + ikatan akun + " +
                            "user login-nya. Di HP user, aplikasi " +
                            "kembali seperti akun baru dan harus " +
                            "daftar ulang.",
                        color = TextFaint, fontSize = 12.sp,
                    )
                }
            }
        }
    }

    if (confirmUnbind) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirmUnbind = false },
            title = { Text("Lepas ikatan device?") },
            text = {
                Text(
                    "Device ID: $deviceId\n" +
                        "Email: ${email.ifBlank { "—" }}\n\n" +
                        "Akun dan library tidak dihapus. Setelah ini, " +
                        "login berikutnya akan mengikat device yang " +
                        "dipakai saat itu sebagai satu-satunya device."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            val message = FirebaseAdmin.unbindDevice(
                                deviceId,
                                device.str("accountUid"),
                            )
                            deleting = false
                            confirmUnbind = false
                            onStatus(message)
                            if (message.startsWith("Ikatan device dilepas")) {
                                onChanged()
                            }
                        }
                    },
                ) { Text("Lepas Ikatan") }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = { confirmUnbind = false },
                ) { Text("Batal") }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirmDelete = false },
            title = { Text("Hapus Data User?") },
            text = {
                Text(
                    "Data berikut dihapus permanen dari server:\n\n" +
                        "Nama: ${device.displayName()}\n" +
                        "Email: ${email.ifBlank { "—" }}\n" +
                        "Device ID: $deviceId\n\n" +
                        "User akan diperlakukan seperti akun baru " +
                        "di client dan harus daftar ulang. " +
                        "Tindakan ini tidak bisa dibatalkan."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            val result = FirebaseAdmin.deleteUserData(
                                deviceId, device.str("accountUid"),
                            )
                            deleting = false
                            confirmDelete = false
                            onStatus(result.message)
                            if (result.deviceDeleted &&
                                result.accountDeleted
                            ) onChanged()
                        }
                    },
                ) { Text("Hapus Permanen", color = Red) }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = { confirmDelete = false },
                ) { Text("Batal") }
            },
        )
    }
}
