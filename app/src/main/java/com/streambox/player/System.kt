package com.streambox.player

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.asImageBitmap
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.ImageLoaderFactory
import java.util.concurrent.TimeUnit

// What differs between this version and the one for Windows, which has its own copy of this file in the desktop folder.

const val IS_PC = false
const val EXTRA_BOOT = "boot"
val UPDATE_NOTE get() = "Android will ask you to confirm, and may first ask you to allow installs from ${Brand.name}."

internal const val HOLD_OK = "Hold OK on"
internal val MenuKey = Key.Menu

/** How many times a held key has repeated. */
internal val KeyEvent.repeats get() = nativeKeyEvent.repeatCount

/** Whether to show buttons for touch or a mouse. A remote uses its arrow keys instead. */
@Composable internal fun hasPointer() = LocalContext.current.packageManager.hasSystemFeature("android.hardware.touchscreen")

/** For a PC's mouse and keyboard; nothing to do here. */
internal fun Modifier.rightClick(@Suppress("UNUSED_PARAMETER") action: () -> Unit) = this
internal fun Modifier.typing() = this
internal fun Modifier.screenMouse(@Suppress("UNUSED_PARAMETER") onMove: () -> Unit) = this
@Composable internal fun WindowButtons(@Suppress("UNUSED_PARAMETER") onBack: () -> Unit) = Unit

class StreamBoxApp : Application(), ImageLoaderFactory {
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { it.proceed(if (it.request().header("User-Agent") != null) it.request() else it.request().newBuilder().header("User-Agent", Brand.agent).build()) }
            .build()
    }
    val store by lazy { Store(this) }

    override fun onCreate() {
        super.onCreate()
        loadBrand(this)
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try { store.crashFile.writeText(describe(e)) } catch (_: Throwable) { }
            android?.uncaughtException(thread, e)
        }
    }

    override fun newImageLoader() = ImageLoader.Builder(this).okHttpClient(http).allowRgb565(true).build()
}

/** Reads the name, icon and panel put into an app made for someone else. The normal app has none of these files. */
internal fun loadBrand(context: Context) {
    val brand = try { context.assets.open("brand.json").use { org.json.JSONObject(it.reader().readText()) } } catch (_: IOException) { return }
    Brand.custom = true
    Brand.name = brand.getString("name")
    Brand.panels = brand.getString("url")
    Brand.versionCode = brand.getInt("versionCode")
    Brand.api = brand.getString("api")
    Brand.apk = brand.getString("apk")
    Brand.logo = try { context.assets.open("brand.png").use { BitmapFactory.decodeStream(it) }?.asImageBitmap() } catch (_: IOException) { null }
}

/** The key profiles are encrypted with. It never leaves the device. */
internal fun profileKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey("profiles", null) as? SecretKey)?.let { return it }
    val spec = KeyGenParameterSpec.Builder("profiles", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run { init(spec); generateKey() }
}

/** From Android 10 an app may only open itself with this permission. Asks for it, and returns what to tell the user. */
internal fun askToOpenAtStart(context: Context): String {
    if (Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(context)) return ""
    return try {
        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        "Android also needs you to allow ${Brand.name} to display over other apps."
    } catch (_: ActivityNotFoundException) {
        "This device has no screen for the \"display over other apps\" permission, so Android may block this."
    }
}

/** Every profile's, found without unlocking the profiles themselves. */
private fun everyReminder(context: Context, store: Store) =
    context.getSharedPreferences("streambox", Context.MODE_PRIVATE).all.keys.filter { it.startsWith("reminders:") }.flatMap { store.reminders(it.substringAfter(':')) }

/** Has Android wake the app for the next reminder, for when it isn't open. */
internal fun scheduleReminders(context: Context, store: Store) {
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val intent = PendingIntent.getBroadcast(context, 1, Intent(context, ReminderReceiver::class.java), flags)
    val now = System.currentTimeMillis()
    // Those already being announced are left to the one that is open.
    val next = everyReminder(context, store).map { (it.start - REMIND_BEFORE) * 1000 }.filter { it > now }.minOrNull() ?: return alarms.cancel(intent)
    if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
    else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
}

/** From Android 13 notifications need permission. Without it, reminders only show while the app is open. */
internal fun askToNotify(context: Context) {
    val activity = context as? Activity ?: return
    if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
}

/** A programme is about to start. While the app is on the screen, it asks there instead. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = (context.applicationContext as StreamBoxApp).store
        val now = System.currentTimeMillis() / 1000
        if (!MainActivity.showing) everyReminder(context, store).filter { it.start - REMIND_BEFORE <= now + 5 && it.start > now - 600 }.forEach { tell(context, it) }
        scheduleReminders(context, store)
    }

    private fun tell(context: Context, r: Reminder) {
        val text = "${clock(r.start)} on ${r.channel.name}"
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notices = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) notices?.createNotificationChannel(NotificationChannel("reminders", "Programme reminders", NotificationManager.IMPORTANCE_HIGH))
        @Suppress("DEPRECATION") val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, "reminders") else Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        notices?.notify(r.hashCode(), builder.setSmallIcon(R.drawable.ic_bell).setContentTitle(r.title).setContentText(text).setContentIntent(open).setAutoCancel(true).build())
        // Most TVs don't show notifications over what is on.
        if (!context.packageManager.hasSystemFeature("android.hardware.touchscreen")) Toast.makeText(context.applicationContext, "${r.title}: $text", Toast.LENGTH_LONG).show()
    }
}

/** Opens the app when the device starts, if the user turned that on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        (context.applicationContext as StreamBoxApp).let { scheduleReminders(it, it.store) } // Android forgets these when it restarts.
        if (!(context.applicationContext as StreamBoxApp).store.settings.startOnBoot) return
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_BOOT, true))
    }
}

/** Downloads a new version from the panel and hands it to Android, which asks the user and checks the signing key. */
object Updater {
    /** 0 to 1 while downloading, or null when idle. */
    var progress by mutableStateOf<Float?>(null)
    var error by mutableStateOf<String?>(null)

    suspend fun install(context: Context, http: OkHttpClient, url: String) = runInterruptible(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { try { installer.abandonSession(it.sessionId) } catch (_: SecurityException) { } }
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(context.packageName) })
        var sent = false
        try {
            installer.openSession(id).use { session ->
                http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("The panel answered ${r.code}.")
                    val body = r.body!!
                    val size = body.contentLength()
                    session.openWrite("app", 0, size).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                if (size > 0) progress = done.toFloat() / size
                            }
                        }
                        session.fsync(out)
                    }
                }
                // Android fills in the result, so the intent has to be mutable.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallReceiver::class.java), flags).intentSender)
                sent = true
            }
        } finally {
            if (!sent) try { installer.abandonSession(id) } catch (_: SecurityException) { }
        }
    }
}

/** Hears back from Android about an update. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Updater.progress = null
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Updater.error = "Android couldn't install the update. ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}".trim()
        }
    }
}
