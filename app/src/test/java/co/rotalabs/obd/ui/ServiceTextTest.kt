package co.rotalabs.obd.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServiceTextTest {
    @Test
    fun semConexaoComInicioJuntoDaCentralFicaEmEspera() {
        // Na central, sem serviço em primeiro plano o app é fechado ao sair da tela.
        assertEquals("Em espera", serviceText(ConnState.Idle, null, autoStart = true))
        assertEquals("Em espera", serviceText(ConnState.Failed("sem adaptador"), null, autoStart = true))
    }

    @Test
    fun semConexaoESemInicioJuntoDaCentralOServicoSai() {
        assertNull(serviceText(ConnState.Idle, null, autoStart = false))
        assertNull(serviceText(ConnState.Failed("sem adaptador"), null, autoStart = false))
    }

    @Test
    fun conectandoEConectado() {
        assertEquals("Aguardando o carro ligar", serviceText(ConnState.Connecting("OBDII (aguardando o carro)"), null, false))
        assertEquals("Conectando ao adaptador", serviceText(ConnState.Connecting("OBDII"), null, false))
        assertEquals("Conectado a OBDII · Gravando", serviceText(ConnState.Connected("OBDII", "ELM327"), "Gravando", false))
        assertEquals("Conectado a OBDII", serviceText(ConnState.Connected("OBDII", "ELM327"), null, true))
    }
}
