package com.meshcore.repeater.service

import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.RadioParams
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.0: Schreibablauf der Node-Konfiguration auf Android. Der Fake-Companion antwortet synchron im send-Callback –
 * so wie die Firmware je Befehl genau ein RESP_OK/RESP_ERR liefert.
 */
class CompanionCommandClientTest {
    private var info: CompanionNodeInfo? = CompanionNodeInfo(name = "Alt", maxTxPowerDbm = 22, telemetryModes = 0x21, manualAddContacts = true, advertLocPolicy = 1, multiAcks = 2, pathHashMode = 0, autoaddMaxHops = 3)
    private val sent = mutableListOf<ByteArray>()
    private val logs = mutableListOf<String>()
    /** Antwort je Befehlsbyte: null = OK, Zahl = RESP_ERR-Code, -99 = keine Antwort. */
    private val replies = HashMap<Byte, Int?>()
    private lateinit var client: CompanionCommandClient

    private fun newClient(timeout: Long = 300L) = CompanionCommandClient(
        send = { f -> sent += f; respond(f) }, info = { info }, log = { logs += it }, timeoutMs = timeout, pathHashConfirmMs = 600L
    ).also { client = it }

    private fun respond(f: ByteArray) {
        when (f[0]) {
            RepeaterProtocol.CMD_APP_START -> client.onSelfInfo()
            0x16.toByte() -> Unit   // DEVICE_QUERY: Test stellt info selbst um
            CompanionProtocol.CMD_SET_PATH_HASH_MODE -> if (replies[f[0]] == null) info = info?.copy(pathHashMode = f[2].toInt())
            CompanionProtocol.CMD_EXPORT_PRIVATE_KEY -> when (val r = replies[f[0]]) {
                null -> client.onPrivateKey(byteArrayOf(CompanionProtocol.RESP_PRIVATE_KEY) + ByteArray(64) { it.toByte() })
                -15 -> client.onDisabled()
                -99 -> Unit
                else -> client.onError(r)
            }
            else -> when (val r = replies[f[0]]) { null -> client.onOk(); -99 -> Unit; -15 -> client.onDisabled(); else -> client.onError(r) }
        }
    }

    private fun cmds() = sent.map { it[0] }

    @Test fun nameIsSentAndConfirmed() = runBlocking {
        newClient()
        val r = client.apply(CompanionConfigChange(name = " Handy "))
        assertTrue(r.errors.toString(), r.ok)
        assertArrayEquals(byteArrayOf(CompanionProtocol.CMD_SET_ADVERT_NAME) + "Handy".toByteArray(), sent.first())
        assertEquals(RepeaterProtocol.CMD_APP_START, cmds().last())   // SELF_INFO neu lesen
    }

    @Test fun errorsAndTimeoutsArePerField() = runBlocking {
        newClient()
        replies[CompanionProtocol.CMD_SET_RADIO_PARAMS] = 6
        replies[CompanionProtocol.CMD_SET_RADIO_TX_POWER] = -99
        val r = client.apply(CompanionConfigChange(name = "X", radio = RadioParams(869.618, 62.5, 8, 8), txPowerDbm = 10))
        assertFalse(r.ok)
        assertEquals(listOf("Name" to null, "Funkprofil" to "Fehler ILLEGAL_ARG (Code 6)", "Sendeleistung" to "keine Antwort vom Companion"), r.results)
    }

    @Test fun validationStopsBeforeSending() = runBlocking {
        newClient()
        val r = client.apply(CompanionConfigChange(txPowerDbm = 30))
        assertFalse(r.ok); assertTrue(sent.isEmpty())
        assertFalse(client.apply(CompanionConfigChange()).ok)
    }

    @Test fun otherParamsKeepUnchangedFieldsFromSelfInfo() = runBlocking {
        newClient()
        // 0x21 = Sensoren 2, Standort 0, Akku 1 → nur Standort auf „alle“
        assertTrue(client.apply(CompanionConfigChange(telemetryLoc = 2)).ok)
        val f = sent.first { it[0] == CompanionProtocol.CMD_SET_OTHER_PARAMS }
        assertArrayEquals(byteArrayOf(CompanionProtocol.CMD_SET_OTHER_PARAMS, 1, 0x29, 1, 2), f)
    }

    @Test fun pinIsNeverLogged() = runBlocking {
        newClient()
        assertTrue(client.apply(CompanionConfigChange(devicePin = 482913)).ok)
        assertTrue(logs.none { "482913" in it })
    }

    @Test fun autoaddIsReReadAfterSuccess() = runBlocking {
        newClient()
        assertTrue(client.apply(CompanionConfigChange(autoaddConfig = CompanionProtocol.AUTO_ADD_REPEATER)).ok)
        assertArrayEquals(byteArrayOf(CompanionProtocol.CMD_SET_AUTOADD_CONFIG, 0x04, 3), sent[0])
        assertEquals(CompanionProtocol.CMD_GET_AUTOADD_CONFIG, sent[1][0])
    }

    @Test fun pathHashModeIsConfirmedViaDeviceInfo() = runBlocking {
        newClient()
        assertTrue(client.apply(CompanionConfigChange(pathHashMode = 2)).ok)
        assertEquals(2, info?.pathHashMode)
        replies[CompanionProtocol.CMD_SET_PATH_HASH_MODE] = 1   // Firmware ignoriert den Befehl
        val r = client.apply(CompanionConfigChange(pathHashMode = 1))
        assertEquals("nicht bestätigt (Firmware ohne Unterstützung?)", r.results.single().second)
    }

    @Test fun privateKeyExportVariantsAndNoLogging() = runBlocking {
        newClient()
        val k = client.exportPrivateKey() as CompanionCommandClient.KeyExport.Key
        assertEquals(64, k.bytes.size)
        assertTrue(logs.none { "000102" in it })
        replies[CompanionProtocol.CMD_EXPORT_PRIVATE_KEY] = -15
        assertTrue(client.exportPrivateKey() is CompanionCommandClient.KeyExport.Disabled)
        replies[CompanionProtocol.CMD_EXPORT_PRIVATE_KEY] = -99
        assertTrue(client.exportPrivateKey() is CompanionCommandClient.KeyExport.Timeout)
        // Unangeforderter Schlüssel wird nicht angenommen
        assertFalse(client.onPrivateKey(byteArrayOf(CompanionProtocol.RESP_PRIVATE_KEY) + ByteArray(64)))
    }

    @Test fun privateKeyImportChecksLength() = runBlocking {
        newClient()
        assertFalse(client.importPrivateKey(ByteArray(10)).ok)
        assertTrue(sent.isEmpty())
        assertTrue(client.importPrivateKey(ByteArray(64) { 1 }).ok)
        assertEquals(CompanionProtocol.CMD_IMPORT_PRIVATE_KEY, sent.first()[0])
        assertEquals(65, sent.first().size)
    }

    @Test fun disabledFeatureIsReported() = runBlocking {
        newClient()
        replies[CompanionProtocol.CMD_SET_DEVICE_PIN] = -15
        assertEquals("in dieser Firmware deaktiviert", client.apply(CompanionConfigChange(devicePin = 0)).results.single().second)
    }

    @Test fun advertFrames() = runBlocking {
        newClient()
        assertTrue(client.sendAdvert(true).ok)
        assertArrayEquals(byteArrayOf(CompanionProtocol.CMD_SEND_SELF_ADVERT, 1), sent.single())
        assertNull(client.command(byteArrayOf(0x7F), "test"))
    }

    @Test fun batteryParsing() {
        assertEquals(4012, CompanionProtocol.parseBatteryMv(byteArrayOf(0x0C, 0xAC.toByte(), 0x0F, 0, 0, 0, 0)))
        assertNull(CompanionProtocol.parseBatteryMv(byteArrayOf(0x0C, 0, 0)))
        assertNull(CompanionProtocol.parseBatteryMv(byteArrayOf(0x0D, 1, 1)))
    }
}
