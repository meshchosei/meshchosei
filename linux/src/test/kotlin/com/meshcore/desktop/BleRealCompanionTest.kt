package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.InMemorySettings
import com.meshcore.desktop.transport.TransportKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Echter BLE-Companion (nur lesende Companion-Befehle): `MESHCHOSEI_BLE_COMPANION=<MAC> ./gradlew :desktop:test`.
 * Gibt Handshake-Ergebnis und Protokoll aus.
 */
class BleRealCompanionTest {
    @Test fun handshakeWithRealCompanion() = runBlocking {
        val mac = System.getenv("MESHCHOSEI_BLE_COMPANION")
        assumeTrue(!mac.isNullOrBlank())
        val session = DeviceSession(InMemorySettings())
        session.connect(TransportKind.BLE, mac!!)
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 20_000) {
            val s = session.state.value
            if (!s.connected && !s.connecting) break
            if (s.companion?.name?.isNotEmpty() == true && !s.contactsLoading && s.contacts.isNotEmpty()) break
            delay(200)
        }
        val s = session.state.value
        println("REAL-BLE status=${s.loginStatus} connected=${s.connected} name=${s.companion?.name} model=${s.companion?.model} fw=${s.companion?.firmwareVersion} contacts=${s.contacts.size} batt=${s.companionBatteryMv} err=${s.lastError}")
        session.logs(80).forEach { println("REAL-BLE-LOG ${it.direction} ${it.text}") }
        session.close()
    }
}
