package co.rotalabs.obd

import android.app.Application
import co.rotalabs.obd.ui.ObdViewModel

/**
 * A leitura do carro pertence ao processo, não à tela: a mesma [ObdViewModel] serve a tela, o serviço em
 * primeiro plano e o início junto com a central. Assim o app conecta e grava sem ninguém abrir a tela, e
 * fechar a tela (Voltar) não derruba a conexão.
 */
class RotaObdApp : Application() {
    /** A tela já abriu neste processo: um aviso de boot atrasado não pode tratá-lo como "sem tela". */
    @Volatile var screenSeen = false

    /** Criada no primeiro uso, sempre na thread principal (tela, serviço ou receptor). */
    val vm: ObdViewModel by lazy { ObdViewModel(this) }
}
