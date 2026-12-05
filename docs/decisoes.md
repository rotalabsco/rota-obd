# Decisões de projeto

Registro curto das escolhas feitas e do motivo, para quem continuar o projeto.

| # | Decisão | Motivo |
|---|---|---|
| 1 | App próprio em vez de seguir no Car Scanner | Recursos foram ficando pagos e o app não dá acesso aos dados brutos nem aos dados do fabricante |
| 2 | Kotlin + Jetpack Compose, um módulo, sem bibliotecas além de AndroidX e coroutines | Simples de compilar, de manter e de contribuir; menos risco de quebrar com atualizações |
| 3 | Protocolo escrito do zero, sem usar kotlin-obd-api | As bibliotecas existentes não cobrem o serviço 21 nem o endereçamento por módulo |
| 4 | Licença MIT; AndrOBD (GPL) só como referência | Permite que qualquer um reuse o código, inclusive em outros apps |
| 5 | Somente leitura; a única escrita é apagar códigos (modo 04) com confirmação | Escrita errada na ECU pode danificar o carro |
| 6 | Falha de leitura nunca vira zero | Dados falsos são piores que dados ausentes |
| 7 | Endereçar cada pedido ao módulo (`ATSH` + `ATCRA`) | Vários módulos respondem a um broadcast e misturar respostas inventa dados |
| 8 | Dados do fabricante por perfis JSON validados pela calibração | Posições dos bytes mudam por versão da ECU; um perfil errado gera números confiantes e falsos |
| 9 | Gravação em NDJSON, uma observação por linha | Fácil de analisar, de juntar e de enviar para outras ferramentas |
| 10 | Garagem e vencimentos em JSON local, sem banco de dados | Volume pequeno, fácil de exportar e sincronizar, sem plugin de compilação extra |
| 11 | Respeitar o modo de espera do adaptador pela tensão (`ATRV`) | Ler a tensão não gera tráfego no carro; consultar sem parar impede o adaptador de dormir |
| 12 | Não fazer skin da ADAK; usar painel flutuante e, opcionalmente, modo tela inicial | Skins são fechadas, mudam por firmware e não servem para a comunidade; não é possível embutir Maps ou Waze em outro app |
| 13 | Música pelo sistema de mídia do Android (MediaSession) | Controla YouTube Music ou Spotify sem abrir o app deles |
| 14 | Exportação: resumo para o Home Assistant por MQTT; arquivos brutos por pasta sincronizada (Syncthing) | O HA cria sensores sozinho; Syncthing não exige nuvem nem login dentro do app |
| 15 | APK gerado pelo GitHub Actions e publicado em Releases | Quem testa não precisa de Android Studio; erros de build viram issue automaticamente |
| 16 | Nome Rota.OBD, pacote `co.rotalabs.obd`, parte da RotaLabs (Labs) | Projeto aberto da RotaLabs, para uso próprio e da comunidade |
| 17 | Visual pelo RotaLabs DS (escuro), com tokens em `ui/theme` e sem biblioteca de ícones | Mesma marca dos outros projetos; ícones Lucide redesenhados como caminhos para não adicionar dependência |
| 18 | Telas com pesos e grades adaptáveis, sem tamanho fixo de 1280×720 | A densidade da central é desconhecida: em 240 dpi, 1280×720 px viram 853×480 dp |
| 19 | A conta de consumo depende do carro (`core/FuelModel.kt`); sem conta que sirva, o consumo não aparece | A conta da Pajero (122 mm³, 4 cilindros, diesel) aparecia em qualquer carro e dava número errado sem aviso. Vale a decisão 6 |
| 20 | O app pergunta qual é o carro na primeira abertura e grava a resposta em toda sessão | Combustível e cilindrada escolhem a conta de consumo; marca, modelo e motor identificam os dados enviados para os perfis |
| 21 | Dados para os perfis: o dono pode enviar à mão (issue "Novo carro" + relatório) ou ligar o envio automático, que vem desligado e só funciona com o aceite dele (1.0.1). O envio é montado campo a campo em `core/Contribution.kt`, e o servidor recusa qualquer campo fora da lista | O chassi é dado pessoal e o envio precisa de consentimento (LGPD). Lista fechada dos dois lados impede que um campo novo do app (ex.: a placa) vá junto por engano. Servidor, retenção de 12 meses e política: spec 0045 no repositório do site |
| 22 | Dois canais de atualização: estável (tag `vX.Y.Z`, padrão) e teste (cada push na main) | Quem instala pelo site não deve receber cada mudança em desenvolvimento |
| 23 | Versão estável é build de lançamento, com a mesma assinatura do build de teste. **Em aberto:** continuar na chave de depuração ou criar uma própria antes da 1.0.0 | Não é depurável e roda mais leve; a mesma assinatura deixa trocar de canal sem desinstalar. Trocar de chave depois de divulgar obriga todos a desinstalar |

## Próximos passos combinados

1. Primeiro teste no carro (Descoberta): feito em 21/11/2026. Segundo teste, para o serviço 21: [roteiro-servico-21.md](roteiro-servico-21.md).
2. Temperatura do câmbio e do motor com alerta, e viagens automáticas com consumo real.
3. Painel flutuante: feito (valores escolhidos e status da gravação por cima do Maps; tela Conexão). Falta o controle de música.
4. Sincronização com o Home Assistant.
5. Rodada de visual: feita (RotaLabs DS, ícones, hierarquia no Ao vivo, números no formato brasileiro, alertas). Falta medir a densidade real da central.
6. Importar o histórico do Carango, se ele exportar arquivo.
7. Ler os perfis de `profiles/*.json` no app (hoje o da Pajero está em `core/PerfilMitsubishi.kt`).
8. Corrigir a estimativa de consumo pelos abastecimentos de tanque cheio, em qualquer carro.
9. Restaurar a Garagem a partir de um `.zip` exportado.
10. Conferir as contas de consumo de gasolina, etanol e flex num carro de verdade.
