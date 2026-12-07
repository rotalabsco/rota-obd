package co.rotalabs.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.rotalabs.obd.core.Contribution
import co.rotalabs.obd.ui.theme.Rl
import co.rotalabs.obd.ui.theme.RlIcons
import co.rotalabs.obd.ui.theme.RlType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * O pedido de consentimento para enviar dados à RotaLabs. O mesmo texto e os mesmos interruptores aparecem
 * na primeira abertura (tour) e em Versão → Dados enviados, para a pessoa poder mudar de ideia quando quiser.
 * Mudou o que é enviado: muda o texto aqui, a política no site e sobe Contribution.TERM.
 */

@Composable
private fun ChoiceRow(title: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) Rl.text else Rl.text3)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Rl.text3)
        }
        Switch(
            checked, onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Rl.orange, checkedThumbColor = Rl.onAccent, uncheckedTrackColor = Rl.sunken),
        )
    }
}

/** Os dois interruptores, desligados por padrão, e o que nunca é enviado. */
@Composable
fun ConsentChoices(basic: Boolean, trips: Boolean, onChange: (basic: Boolean, trips: Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChoiceRow(
            "Enviar os dados básicos do carro",
            "Marca, modelo, ano e motor que você informou; a calibração da central; os 11 primeiros caracteres do chassi " +
                "(fabricante, modelo e ano, sem o número de série); o que a Descoberta leu, com os códigos de falha; a média de " +
                "consumo; e a versão do app, do Android, do aparelho e do adaptador. Vai depois de cada Descoberta completa.",
            basic, true,
        ) { onChange(it, it && trips) }
        ChoiceRow(
            "Enviar também as viagens",
            "As leituras gravadas durante a viagem (rotação, velocidade, temperaturas, dados do fabricante), contadas a partir " +
                "do começo dela: sem data, sem hora e sem localização. No máximo uma viagem por dia.",
            trips, basic,
        ) { onChange(basic, it) }
        Text(
            "Nunca são enviados: placa, chassi completo, abastecimentos, manutenções, vencimentos, localização, nome ou " +
                "endereço do adaptador. Não há conta, nome nem e-mail: o envio leva um número sorteado neste aparelho. " +
                "Fica guardado por 12 meses, em servidores da Cloudflare nos Estados Unidos, e depois é apagado.",
            style = MaterialTheme.typography.bodySmall, color = Rl.text2,
        )
    }
}

@Composable
private fun PrivacyLink(vm: ObdViewModel) {
    val uri = LocalUriHandler.current
    GhostButton("Ler a política de privacidade", {
        runCatching { uri.openUri(Contribution.PRIVACY_URL) }
            .onFailure { vm.note("Não há navegador nesta central. A política está em ${Contribution.PRIVACY_URL}") }
    })
}

/** Última tela da primeira abertura, depois da Descoberta sugerida no tour. Quem já usava o app vê só esta, uma vez. */
@Composable
fun ConsentDialog(vm: ObdViewModel, step: String?) {
    var basic by rememberSaveable { mutableStateOf(false) }
    var trips by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { },
        containerColor = Rl.raised,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                step?.let { Overline(it) }
                Text("Ajudar com o seu carro", style = MaterialTheme.typography.headlineSmall)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "O Rota.OBD funciona inteiro sem enviar nada. Se você quiser ajudar, ele manda à RotaLabs o que o seu carro " +
                        "informa, para montarmos o perfil do seu modelo e acertar a conta do consumo. A escolha é sua e dá para " +
                        "mudar ou apagar tudo depois, em Versão → Dados enviados.",
                    style = MaterialTheme.typography.bodyMedium, color = Rl.text2,
                )
                if (vm.hasDiscoveryToSend) {
                    Text(
                        "A Descoberta já foi feita: se você aceitar, os dados do carro saem agora. \"Ver o próximo envio\", " +
                            "em Versão → Dados enviados, mostra exatamente o que vai.",
                        style = MaterialTheme.typography.bodySmall, color = Rl.text,
                    )
                } else {
                    Text(
                        "Os dados do carro só saem depois de uma Descoberta completa (aba Descoberta, uns 2 minutos).",
                        style = MaterialTheme.typography.bodySmall, color = Rl.text3,
                    )
                }
                ConsentChoices(basic, trips) { b, t -> basic = b; trips = t }
                PrivacyLink(vm)
            }
        },
        confirmButton = { PrimaryButton(if (basic) "Aceitar e enviar" else "Continuar sem enviar", { vm.setConsent(basic, trips) }) },
        dismissButton = { if (basic) GhostButton("Agora não", { vm.setConsent(false, false) }) },
    )
}

private val quando = DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")

/** Versão → Dados enviados: a mesma escolha, o que sai no próximo envio e o botão de apagar. */
@Composable
fun ContributionCard(vm: ObdViewModel) {
    val consent by vm.consent.collectAsState()
    val status by vm.sendStatus.collectAsState()
    val detail by vm.sendDetail.collectAsState()
    val basicQueued by vm.basicQueuedOnce.collectAsState()
    val conn by vm.conn.collectAsState()
    val busy by vm.busy.collectAsState()
    var preview by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    RlCard(Modifier.fillMaxWidth()) {
        Overline("Dados enviados")
        Spacer(Modifier.height(10.dp))
        ConsentChoices(consent.sendsBasic, consent.sendsTrips, vm::setConsent)
        Spacer(Modifier.height(12.dp))
        if (!consent.sendsBasic) {
            Text("Envio desligado. Nada sai deste aparelho.", style = MaterialTheme.typography.bodySmall, color = Rl.text3)
        } else {
            val whenText: (Long) -> String = { quando.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
            Text("Aceito em ${consent.acceptedOn.split("-").reversed().joinToString("/")}.", style = MaterialTheme.typography.bodySmall, color = Rl.text3)
            Spacer(Modifier.height(6.dp))
            // Uma linha por tipo: o que já saiu, o que está na fila e o que falta.
            Text(detail.basicLine(whenText), style = MaterialTheme.typography.bodyMedium, color = Rl.text)
            Text(detail.tripLine(consent.sendsTrips, whenText), style = MaterialTheme.typography.bodyMedium, color = Rl.text)
            detail.problem?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = Rl.warning)
            }
        }
        status?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = Rl.text)
        }
        // Ligar o interruptor não envia nada por si só: diz o que falta e oferece o caminho.
        if (consent.sendsBasic && !basicQueued) {
            Spacer(Modifier.height(10.dp))
            val connected = conn is ConnState.Connected
            Text(
                "A Descoberta completa é a leitura que vai no envio dos dados do carro. Leva uns 2 minutos, " +
                    "com a ignição ligada" + if (connected) "." else ". Conecte o adaptador primeiro.",
                style = MaterialTheme.typography.bodySmall, color = Rl.text3,
            )
            Spacer(Modifier.height(8.dp))
            PrimaryButton("Fazer a Descoberta e enviar", { vm.runDiscovery(true) }, icon = RlIcons.radar, enabled = connected && busy == null)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton("Ver o próximo envio", { preview = vm.contributionPreview() })
            DangerButton("Apagar o que já enviei", { confirmDelete = true })
        }
        PrivacyLink(vm)
    }

    preview?.let { text ->
        AlertDialog(
            onDismissRequest = { preview = null },
            containerColor = Rl.raised,
            title = { Text("O próximo envio", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (vm.hasDiscoveryToSend) "É exatamente isto que sai depois da próxima Descoberta completa, se o envio estiver ligado."
                        else "É isto que sai, mais o que a próxima Descoberta completa ler (aqui os módulos ainda estão vazios).",
                        style = MaterialTheme.typography.bodySmall, color = Rl.text2,
                    )
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 320.dp).background(Rl.sunken, RoundedCornerShape(10.dp))
                            .padding(12.dp).verticalScroll(rememberScrollState()),
                    ) {
                        Text(text, style = RlType.mono, fontSize = 12.sp, color = Rl.text2)
                    }
                }
            },
            confirmButton = { PrimaryButton("Fechar", { preview = null }) },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Rl.raised,
            title = { Text("Apagar o que já enviei?", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Text(
                    "Tudo o que este aparelho enviou é apagado do servidor da RotaLabs agora, e os envios ficam desligados. " +
                        "Os dados do app neste aparelho (Garagem, sessões) não mudam. Precisa de internet.",
                    style = MaterialTheme.typography.bodyMedium, color = Rl.text2,
                )
            },
            confirmButton = { DangerButton("Apagar", { confirmDelete = false; vm.deleteContributions() }, filled = true) },
            dismissButton = { GhostButton("Cancelar", { confirmDelete = false }) },
        )
    }
}
