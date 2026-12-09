package co.rotalabs.obd.android

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * "Iniciar junto com a central": quando a central liga (ou o app é atualizado), sobe o serviço, que
 * conecta ao último adaptador sem abrir a tela. Só com o interruptor ligado e um adaptador já escolhido.
 *
 * Central que só dorme ao desligar o carro não manda o aviso de boot ao acordar (visto em 07–09/12/2026:
 * nenhum início sozinho). Por isso o app também escuta, como tentativa:
 * - um aparelho Bluetooth conectando à central (o celular, ao ligar o carro). É um dos poucos avisos que
 *   o Android ainda entrega a apps fechados;
 * - o aviso de "inicialização rápida" que algumas centrais mandam ao acordar.
 * Cada um que chegar fica anotado no [StartLog]; se nenhum chegar, a central mata o app ao dormir e só a
 * opção de início automático dela resolve.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trigger = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> StartLog.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> StartLog.UPDATED
            BluetoothDevice.ACTION_ACL_CONNECTED -> StartLog.BLUETOOTH
            QUICKBOOT -> StartLog.QUICKBOOT
            else -> return
        }
        if (!ObdService.autoStartWanted(context)) return
        // Com o app no ar, uma conexão Bluetooth é só o próprio adaptador (ou o celular) e não muda nada.
        if (trigger == StartLog.BLUETOOTH && ObdService.running) return
        StartLog.add(context, trigger)
        // Já está no ar (a pessoa abriu o app antes de o aviso chegar): só anota.
        if (!ObdService.running) ObdService.startHeadless(context)
    }

    private companion object {
        const val QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON"
    }
}
