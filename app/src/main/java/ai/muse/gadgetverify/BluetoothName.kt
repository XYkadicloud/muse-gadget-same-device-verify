package ai.muse.gadgetverify

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * Android advertises only the adapter's own name, so while setup is open the
 * adapter is lent a "MuseGadgetXXXXXX" name the Muse app lists, then given back.
 * Adapted from muse-gadget-everywhere (Apache-2.0).
 */
object BluetoothName {
    private const val CONFIRM_MS = 5000L
    private const val POLL_MS = 50L
    private const val OWN = "own"
    private const val LENT = "lent"
    private val PREFIXES = listOf("MuseGadget", "Muse Gadget", "MG-")

    private val prefs get() = VerifyApp.app.getSharedPreferences("bluetooth_name", Context.MODE_PRIVATE)
    private val lock = Any()
    private val borrowers = ConcurrentHashMap.newKeySet<Any>()

    private fun adapter(): BluetoothAdapter? =
        VerifyApp.app.getSystemService(BluetoothManager::class.java)?.adapter

    fun listed(name: String?): Boolean = PREFIXES.any {
        name != null && name.startsWith(it, ignoreCase = true) &&
            name.drop(it.length).trimStart('-', ' ').isNotEmpty()
    }

    fun fits(name: String): Boolean = name.toByteArray().size <= 24

    private fun works(name: String?): Boolean = name != null && listed(name) && fits(name)

    @SuppressLint("MissingPermission")
    fun lend(name: String, to: Any = this): Boolean {
        borrowers += to
        return synchronized(lock) {
            try {
                if (to !in borrowers) return@synchronized false
                val radio = adapter() ?: return@synchronized false
                if (!radio.isEnabled) return@synchronized false
                val now = radio.name ?: return@synchronized false
                if (works(now)) return@synchronized true
                val record = prefs
                val lent = record.getString(LENT, null)
                val own = record.getString(OWN, null)?.takeIf { now == it || (lent != null && lent.startsWith(now, ignoreCase = true)) }
                record.edit().putString(OWN, own ?: now).putString(LENT, name).commit()
                if (!radio.setName(name)) return@synchronized works(radio.name)
                val deadline = SystemClock.elapsedRealtime() + CONFIRM_MS
                while (radio.name != name && SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(POLL_MS)
                }
                works(radio.name)
            } catch (_: SecurityException) {
                false
            }
        }
    }

    fun giveBack(from: Any = this) {
        borrowers.remove(from)
        if (borrowers.isEmpty()) Thread({ restore() }, "bluetooth-name").start()
    }

    @SuppressLint("MissingPermission")
    private fun restore(): Boolean = synchronized(lock) {
        if (borrowers.isNotEmpty()) return@synchronized false
        val record = prefs
        val own = record.getString(OWN, null) ?: return@synchronized true
        try {
            val radio = adapter() ?: return@synchronized false
            if (!radio.isEnabled) return@synchronized false
            val now = radio.name
            val lent = record.getString(LENT, null)
            val userChanged = now != null && now != own && !(lent != null && lent.startsWith(now, ignoreCase = true))
            if (userChanged) {
                record.edit().remove(OWN).remove(LENT).commit()
                return@synchronized true
            }
            val ok = radio.setName(own)
            if (ok) record.edit().remove(OWN).remove(LENT).commit()
            ok
        } catch (_: SecurityException) {
            false
        }
    }
}
