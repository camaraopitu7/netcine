package com.lumen.app.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Formatação pura dos dados do aparelho enviados no User-Agent e mostrados no
 * e-mail de novo login: nome configurado e modelo real (fabricante + Build.MODEL).
 */
class DeviceInfoFormatTest {

    @Test
    fun sanitizeRemoveControlesColapsaEspacosELimitaTamanho() {
        assertEquals("Meu Celular", DeviceInfoFormat.sanitize("  Meu\n\tCelular  "))
        assertEquals("POCO X7 Pro", DeviceInfoFormat.sanitize("POCO   X7\u0000 Pro"))
        assertEquals("Sem controle", DeviceInfoFormat.sanitize("Sem\u0007 controle"))
        assertEquals("", DeviceInfoFormat.sanitize(null))
        assertEquals("", DeviceInfoFormat.sanitize(" \n\t "))
        assertEquals(64, DeviceInfoFormat.sanitize("a".repeat(100)).length)
        assertEquals("abc", DeviceInfoFormat.sanitize("abc", maxChars = 3))
    }

    @Test
    fun formatModelJuntaFabricanteEModeloSemRepetirMarca() {
        assertEquals("Xiaomi 2412DPC0AG", DeviceInfoFormat.formatModel("Xiaomi", "2412DPC0AG"))
        assertEquals("POCO X7 Pro", DeviceInfoFormat.formatModel("POCO", "POCO X7 Pro"))
        assertEquals("Xiaomi 14", DeviceInfoFormat.formatModel("Xiaomi", "Xiaomi 14"))
        assertEquals("SmartTV 4K", DeviceInfoFormat.formatModel("", "SmartTV 4K"))
        assertEquals("TCL", DeviceInfoFormat.formatModel(" TCL ", " \n "))
        assertEquals("", DeviceInfoFormat.formatModel(null, null))
        assertEquals("TCL 55C655", DeviceInfoFormat.formatModel(" TCL ", " 55C655\n"))
    }

    @Test
    fun formatModelUsaModeloRealComMarcaDoFabricante() {
        // No aparelho de teste: Settings.Global.DEVICE_NAME = POCO X7 Pro (editável),
        // Build.MANUFACTURER = Xiaomi, Build.MODEL = 2412DPC0AG (modelo real).
        val model = DeviceInfoFormat.formatModel("Xiaomi", "2412DPC0AG")
        assertEquals("Xiaomi 2412DPC0AG", model)
        assertEquals(64, DeviceInfoFormat.formatModel("X".repeat(80), "Y".repeat(80)).length)
    }
}
