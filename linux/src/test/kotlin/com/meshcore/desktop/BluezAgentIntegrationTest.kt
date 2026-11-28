package com.meshcore.desktop

import com.github.hypfvieh.bluetooth.DeviceManager
import com.meshcore.desktop.transport.BluezPairingAgent
import com.meshcore.desktop.transport.PairingAgentLogic
import com.meshcore.desktop.transport.PairingBroker
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Gegen echtes BlueZ (Systembus). Nur mit `MESHCHOSEI_BLUEZ_IT=1 ./gradlew :desktop:test`. */
class BluezAgentIntegrationTest {
    @Test fun registersAsDefaultAgentAtBluez() {
        assumeTrue(System.getenv("MESHCHOSEI_BLUEZ_IT") == "1")
        val m = DeviceManager.createInstance(false)
        try {
            assertTrue(BluezPairingAgent.register(m.dbusConnection, PairingAgentLogic(PairingBroker())))
        } finally {
            BluezPairingAgent.unregister(m.dbusConnection)
            m.closeConnection()
        }
    }
}
