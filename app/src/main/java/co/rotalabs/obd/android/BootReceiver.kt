package co.rotalabs.obd.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * "Iniciar junto com a central": quando a central liga (ou o app é atualizado), sobe o serviço, que
 * conecta ao último adaptador sem abrir a tela. Só com o interruptor ligado e um adaptador já escolhido.
 *
 * Central que mata os apps ao dormir, em vez de desligar, não avisa ninguém ao acordar: nesse caso quem
 * resolve é a opção de início automático da própria central.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val trigger = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> StartLog.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> StartLog.UPDATED
            else -> return
        }
        if (!ObdService.autoStartWanted(context)) return
        StartLog.add(context, trigger)
        // Já está no ar (a pessoa abriu o app antes de o aviso chegar): só anota.
        if (!ObdService.running) ObdService.startHeadless(context)
    }
}
