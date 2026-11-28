package com.meshcore.desktop.transport

import org.bluez.Agent1
import org.bluez.AgentManager1
import org.bluez.exceptions.BluezCanceledException
import org.bluez.exceptions.BluezRejectedException
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.types.UInt16
import org.freedesktop.dbus.types.UInt32

/**
 * D-Bus-Adapter `org.bluez.Agent1` → [PairingAgentLogic]. Übersetzt Abbrüche in die BlueZ-Fehler
 * `org.bluez.Error.Canceled` / `org.bluez.Error.Rejected`.
 */
class BluezPairingAgent(private val logic: PairingAgentLogic) : Agent1 {
    override fun getObjectPath(): String = AGENT_PATH
    override fun isRemote(): Boolean = false

    override fun Release() = Unit

    override fun RequestPinCode(device: DBusPath): String = mapped { logic.requestPinCode(device.path) }
    override fun DisplayPinCode(device: DBusPath, pincode: String) = logic.displayPasskey(device.path, pincode.toLongOrNull() ?: 0L)
    override fun RequestPasskey(device: DBusPath): UInt32 = mapped { UInt32(logic.requestPasskey(device.path)) }
    override fun DisplayPasskey(device: DBusPath, passkey: UInt32, entered: UInt16) = logic.displayPasskey(device.path, passkey.toLong())
    override fun RequestConfirmation(device: DBusPath, passkey: UInt32) = mapped { logic.requestConfirmation(device.path, passkey.toLong()) }
    /** "Just Works" ohne Rückfrage – die eigentliche Absicherung macht die PIN bzw. der Node selbst. */
    override fun RequestAuthorization(device: DBusPath) = Unit
    /** Dienste werden nur für Geräte autorisiert, mit denen die App selbst verbindet. */
    override fun AuthorizeService(device: DBusPath, uuid: String) = Unit
    override fun Cancel() = logic.cancel()

    private inline fun <T> mapped(block: () -> T): T = try { block() } catch (e: PairingCanceled) {
        throw BluezCanceledException(e.message ?: "Canceled")
    } catch (e: PairingRejected) {
        throw BluezRejectedException(e.message ?: "Rejected")
    }

    companion object {
        const val AGENT_PATH = "/com/meshcore/meshchosei/agent"
        const val CAPABILITY = "KeyboardOnly"

        @Volatile private var registered = false

        /**
         * Exportiert den Agenten auf der Systembus-Verbindung und meldet ihn bei BlueZ als Standard-Agent an
         * (`AgentManager1.RegisterAgent(path, "KeyboardOnly")` + `RequestDefaultAgent`). Idempotent.
         */
        @Synchronized
        fun register(conn: DBusConnection, logic: PairingAgentLogic): Boolean {
            if (registered) return true
            return try {
                conn.exportObject(AGENT_PATH, BluezPairingAgent(logic))
                val am = conn.getRemoteObject("org.bluez", "/org/bluez", AgentManager1::class.java, false)
                try { am.RegisterAgent(DBusPath(AGENT_PATH), CAPABILITY) } catch (_: org.bluez.exceptions.BluezAlreadyExistsException) {}
                am.RequestDefaultAgent(DBusPath(AGENT_PATH))
                registered = true
                true
            } catch (e: Exception) {
                System.err.println("meshchōsei: BlueZ-Agent nicht registriert: ${e.message}")
                false
            }
        }

        /** Abmelden (App-Ende, Integrationstest). */
        @Synchronized
        fun unregister(conn: DBusConnection) {
            if (!registered) return
            try { conn.getRemoteObject("org.bluez", "/org/bluez", AgentManager1::class.java, false).UnregisterAgent(DBusPath(AGENT_PATH)) } catch (_: Exception) {}
            try { conn.unExportObject(AGENT_PATH) } catch (_: Exception) {}
            registered = false
        }
    }
}
