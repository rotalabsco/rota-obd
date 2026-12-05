# Rota.OBD

App Android de código aberto da [RotaLabs](https://rotalabs.co) para ler o seu carro por um adaptador OBD-II ELM327: dados em tempo real,
códigos de falha e, principalmente, os **dados do fabricante** que os apps comerciais escondem atrás
de assinatura.

Feito primeiro para centrais multimídia Android e para a **Mitsubishi Pajero Full 3.2 DI-D (4M41)**,
mas o núcleo é genérico: qualquer carro OBD-II em CAN funciona com os dados padrão, e cada modelo novo
entra como um **perfil** descoberto pela comunidade.

> **Versão 1.0.** O que mudou em cada versão está no [CHANGELOG.md](CHANGELOG.md).
> Página do projeto: [rotalabs.co/br/labs/rota-obd](https://rotalabs.co/br/labs/rota-obd).

## Funciona no meu carro?

| O quê | Em quais carros |
|---|---|
| Conexão, Ao vivo com os dados padrão, turbo, falhas com descrição, Descoberta, gravação de viagem, painel flutuante, Garagem, vencimentos | Qualquer carro OBD-II em CAN de 11 bits (a maioria dos carros de 2008 em diante) |
| Consumo em km/L e média da viagem | Carros em que a central informa a vazão (PID 5E); gasolina, etanol e flex com sensor de fluxo de ar ou com a cilindrada informada; diesel com perfil |
| Temperatura do fluido do câmbio, marcha engatada, hodômetro pela central, λ estimado e relatório de eficiência | Só a Pajero Full 3.2 DI-D 4M41 (calibração `1860C02202`) |

**Testado no carro: só a Pajero.** Nos outros o app deve funcionar, mas ninguém conferiu ainda. As contas de
consumo para gasolina, etanol e flex são as fórmulas usuais de OBD, com teste automático, sem conferência
num carro. Diesel sem PID 5E e sem perfil fica sem consumo: o app prefere não mostrar a mostrar errado.
Carros em CAN de 29 bits ou K-Line provavelmente não respondem à leitura por módulo.

Ao abrir pela primeira vez o app pergunta qual é o seu carro. Com o combustível e a cilindrada ele escolhe
a conta de consumo; com a marca, o modelo e o motor ele identifica os dados que você exportar.

## Telas

| Ao vivo | Falhas |
|---|---|
| ![Ao vivo](docs/prints/ao-vivo.png) | ![Falhas](docs/prints/falhas.png) |
| **Garagem** | **Conexão e modo de espera** |
| ![Garagem](docs/prints/garagem.png) | ![Conexão](docs/prints/conexao.png) |
| **Qual é o seu carro?** | |
| ![Qual é o seu carro](docs/prints/qual-carro.png) | |

Capturas do emulador em 1280×720 com o modo demonstração. Valores simulados.

## O que já faz

- Conecta por **BLE** (Vgate iCar Pro, clones FFF0/FFE0, Microchip) ou **Bluetooth clássico** (SPP)
- **Descoberta**: módulos presentes, PIDs padrão suportados, VIN e calibração, códigos de falha
  (armazenados, pendentes e permanentes) e varredura do **serviço 21** (dados Mitsubishi) no motor e no câmbio
- **Ao vivo**: os PIDs padrão que o motor suporta, em blocos grandes, com pressão do turbo e alertas
- **Consumo** em km/L agora e na média da viagem, pela conta que serve para o seu carro
- **Gravação automática da viagem** e leitura em segundo plano
- **Painel flutuante** por cima do Maps e do player, com os valores que você escolher
- **Pajero 4M41**: temperatura do fluido do câmbio, marcha engatada, hodômetro pela central e relatório de
  eficiência da viagem (consumo, λ estimado e EGR por faixa de velocidade)
- **Falhas**: leitura por módulo, com descrição em português, e limpeza (modo 04) com confirmação
- **Explorar 21**: lê um identificador do fabricante sem parar e destaca os bytes que mudam
- Grava cada leitura em **NDJSON** e exporta tudo em .zip; relatório em texto para compartilhar
- **Modo demonstração** com um ELM327 simulado, para testar sem carro
- **Garagem**: carro (chassi e calibração lidos sozinhos), abastecimentos com consumo tanque a tanque,
  manutenções com aviso por km ou data, e pergunta automática quando o tanque sobe
- **Vencimentos**: IPVA, licenciamento, seguro, CNH e outros, com aviso antes do prazo
- **Modo de espera**: pausa as leituras com o motor desligado, solta o adaptador para ele dormir e
  reconecta sozinho quando o carro liga

## Instalar

1. Baixe o [`rota-obd.apk`](https://github.com/rotalabsco/rota-obd/releases/latest/download/rota-obd.apk) da última versão estável.
2. Na central, permita instalar de fontes desconhecidas e abra o APK.
3. Feche o Car Scanner/Torque: o adaptador aceita uma conexão por vez.
4. Ignição ligada → **Conexão → Procurar adaptadores** → toque no seu adaptador.
5. Responda qual é o seu carro e abra o **Ao vivo**.

Depois da primeira instalação, o app avisa ao abrir quando há uma versão nova (ou em
**Versão → Procurar agora**): toque em **Atualizar** e confirme na janela do Android. Na primeira
vez, o Android pede para liberar "instalar apps desconhecidos" para o Rota.OBD.

Quer receber cada mudança antes de virar versão estável? Ligue **Receber versões de teste** na aba Versão.

## Roteiro

Feito: Descoberta, Garagem, gravação automática da viagem, consumo, painel flutuante e a versão 1.0 para
outros carros. O que vem:

1. **Perfis lidos de arquivo**: o app passa a ler `profiles/*.json`, e um carro novo deixa de exigir mudança no código.
2. **Consumo calibrado pelos abastecimentos** de tanque cheio, em qualquer carro.
3. **Restaurar a Garagem** a partir de um `.zip` exportado.
4. **Sincronização**: ao chegar no Wi-Fi de casa, envia resumo para o **Home Assistant** por MQTT
   (sensores criados sozinhos) e as sessões brutas para uma pasta sincronizada.
5. **Controle de música** no painel flutuante.

## Como ajudar com o seu carro

Há dois jeitos, e nenhum acontece sem você pedir:

1. **Envio pelo app (opcional, desligado por padrão).** Na primeira abertura, ou em **Versão → Dados enviados**,
   ligue "Enviar os dados básicos do carro" e, se quiser, "Enviar também as viagens". O app manda à RotaLabs o que
   a Descoberta leu, sem placa, sem o número de série do chassi e sem localização. Dá para ver o próximo envio e
   apagar tudo o que já foi enviado. Detalhes na [política de privacidade](https://rotalabs.co/br/labs/rota-obd/privacidade)
   e em [formato dos dados](docs/formato-dos-dados.md#envio-à-rotalabs-opcional).
2. **Issue no GitHub.** Rode a **Descoberta** e toque em **Enviar os dados deste carro ao projeto**: abre a issue
   [Novo carro](https://github.com/rotalabsco/rota-obd/issues/new?template=novo-carro.yml) já com o seu carro no
   título. Cole o relatório e conte o que funcionou. O relatório vai sem o número de série do chassi. O `.zip` traz
   o chassi completo e a placa nas pastas `sessoes-completas/` e `garagem/`: para o perfil bastam `coleta/` e
   `descobertas/`.

Com isso dá para começar um perfil em `profiles/`. Para achar o significado de cada byte, use
**Explorar 21** enquanto acelera, liga o ar ou o motor esquenta, e anote quais bytes acompanham.

## Segurança

O app só **lê**. A única escrita é apagar códigos de falha (modo 04), com confirmação. Serviços que
alteram a central (2E, 2F, 31, 27) não são enviados. Não use a tela enquanto dirige.

## Desenvolvimento

Kotlin + Jetpack Compose, sem dependências além do AndroidX.

```
app/src/main/java/co/rotalabs/obd/
  core/      protocolo ELM327, parser ISO-TP, PIDs, DTCs, descoberta, gravação (sem Android, testável)
  android/   transporte BLE e Bluetooth clássico, busca de dispositivos
  ui/        telas Compose e ViewModel
profiles/    perfis por veículo (dados do fabricante)
docs/        documentação: referências, arquitetura, protocolo, dados, decisões, build
```

Abra a pasta no Android Studio (Gradle 8.11+, JDK 17) ou rode `gradle testDebugUnitTest assembleDebug`.
Os testes do `core` rodam contra o simulador, sem aparelho.

## Documentação

A pasta [`docs/`](docs/README.md) reúne as referências usadas, a arquitetura, o modo de espera, o
formato dos dados, a ficha da Pajero 4M41, as decisões de projeto e como compilar.

## Créditos

- Visual: [RotaLabs DS](docs/visual.md). Fontes Bricolage Grotesque, Geist e Geist Mono (SIL Open Font
  License, textos em `app/src/main/assets/licencas/`). Ícones no estilo [Lucide](https://lucide.dev) (ISC),
  redesenhados como caminhos vetoriais.
- [OBDLogger (NaleenB/obd-profile-logger)](https://github.com/NaleenB/obd-profile-logger), MIT: as notas de
  protocolo sobre ELM327 BLE e o serviço 21 da Mitsubishi guiaram o desenho deste projeto. Nenhum código copiado.
- [kotlin-obd-api](https://github.com/eltonvs/kotlin-obd-api) e [AndrOBD](https://github.com/fr3ts0n/AndrOBD)
  como referência de PIDs e de arquitetura.

## Licença

MIT. Sem vínculo com a Mitsubishi, ELM Electronics, Vgate ou fabricantes de apps de diagnóstico.
