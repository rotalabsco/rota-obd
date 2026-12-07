# Veículo de referência: Pajero Full 3.2 DI-D (4M41)

## O que já se sabe

| Item | Valor | Fonte |
|---|---|---|
| Modelo | Mitsubishi Pajero Full 5 portas, diesel, 2013/14 | dono |
| Motor | 3.2 DI-D, 4M41 | dono |
| Câmbio | automático | dono |
| Protocolo OBD do motor | ISO 15765-4 CAN 11 bits, 500 kbps | Car Scanner na central |
| Prefixo do chassi | `JMYLYV` (Mitsubishi, Japão), ano-modelo 2014 pelo 10º caractere | Car Scanner |
| Calibração da ECU do motor | `1860C02202` | Car Scanner |
| Adaptador | Vgate iCar Pro 2S (FCC ID 2A45F-CV306), BLE, com modo de espera | foto |
| Central multimídia | ADAK LINK8S, Android 14, 6 GB RAM, 128 GB | tela "Sobre" |

O chassi completo não fica no repositório público, só o prefixo.

## O que falta descobrir (pela Descoberta, com motor ligado)

1. Quais PIDs padrão o motor suporta. Em especial: `2F` nível do tanque (decide se a detecção de
   abastecimento funciona), `5E` vazão de combustível (consumo direto), `5C` temperatura do óleo.
2. Se o câmbio responde em `7E1`, e o quê.
3. Se o motor e o câmbio respondem ao **serviço 21** e quais identificadores (LID) existem.
4. Nos LIDs que responderem, com **Explorar 21**, achar:
   - volume injetado por ciclo (para o consumo instantâneo);
   - temperatura do fluido do câmbio (para o alerta de superaquecimento);
   - pressão real e alvo do rail, pressão do turbo, temperatura do combustível.

## Primeiro teste no carro (21/11/2026)

Motor ligado, parado, em marcha lenta (~650 rpm), com o adaptador anunciado como `IOS-Vlink` (ELM327 v2.3, BLE).

| Pergunta | Resposta |
|---|---|
| PIDs padrão do motor | 26: 01 04 05 0B 0C 0D 0F 10 11 1C 1F 21 23 2C 2D 30 31 33 3C 42 45 49 4A 4C 4D 4E |
| `2F` nível do tanque | **não suportado**: a detecção de abastecimento pelo nível não funciona neste carro |
| `5E` vazão de combustível | **não suportado**: o consumo tem de vir do serviço 21 |
| `5C` temperatura do óleo | não suportado |
| Turbo | `0B` (MAP) e `33` (barométrica) existem: pressão do turbo = MAP − barométrica |
| Rail | `23` responde (≈30 MPa em marcha lenta) |
| Câmbio em `7E1` | responde: `TCM-TransmisCtrl`, calibração `8631A87001`, 12 PIDs padrão |
| Serviço 21 | motor: 101 LIDs de 256; câmbio: 14 LIDs (`2101`–`210B`, `21E0`, `21E1`, `21E4`) |
| Códigos | P2426 (EGR, válvula de arrefecimento, sinal baixo) armazenado e pendente no motor, com 38 km rodados de luz acesa; apagado no teste |

Explorar 21 foi usado só no `2101` do motor, por ~60 s parado: 61 respostas diferentes, sem acelerar nem
ligar o ar. As 22 leituras sem resposta ficaram todas no fim (ignição desligada). Ainda não dá para
atribuir significado a nenhum byte.

## Viagem de 21/11/2026 (~151 km, Ao vivo, versão 0.1.14)

Só PIDs padrão: a gravação da viagem com o serviço 21 ainda não existia nesta versão.

| O que | Resultado |
|---|---|
| Manual, reduzindo até a 1ª (~15:50) | pedal e carga em 0, rotação de 892 para 2.122 rpm com a velocidade caindo de 74 para 26 km/h: freio motor com injeção cortada |
| Serra no manual (16:31–16:33) | carga 0 por ~1,5 min a 2.500–3.200 rpm (relação rpm/km/h ≈ 50: 2ª); temperatura do motor caiu de 89 para 85 °C |
| D com o pé solto | a rotação volta à marcha lenta (~700 rpm) mesmo a 70 km/h: o conversor desacopla, sem freio motor |
| Temperatura do motor | máx. 92 °C |
| Turbo (MAP − barométrica) | máx. 1,33 bar |
| Rail | máx. 1.380 bar |
| P2426 | voltou depois de ~150 km (não estava às 14:17, estava às 21:35). Recorrente com o diesel daqui; o dono usa aditivo |
| Consumo | Car Scanner marcou ~9,5 km/L na viagem. O modelo carga × rotação deu 14,5 km/L com 80 mm³ de referência; calibrado para 122 mm³ (veja `core/FuelEstimate.kt`) |

O Car Scanner mostrava o volume injetado em litros: vem de um identificador do serviço 21 (perfil Mitsubishi). Achar esse
byte é o próximo passo, com a gravação da viagem, que agora lê em rodízio todos os LIDs que responderam.

## Coleta de 22/11/2026 (gravação da viagem, 11 min, 6,9 km, versão 0.1.20)

Os 115 LIDs que respondem foram lidos ~40 vezes cada; os fixos, 546. O motor foi de 64 a 88 °C. Cruzando cada
byte com rotação, velocidade, carga e temperatura do motor (correlação), e com a troca P-R-N-D cronometrada:

| Módulo | LID | Byte de dados | Significado | Confiança |
|---|---|---|---|---|
| Câmbio | `2108` | 4 | **temperatura do fluido**, °C = valor − 40. A frio bateu com a ambiente (29 °C); na coleta: 38 °C (07:42), 46 °C (09:13), 47 → 58 °C na viagem, 59 °C na chegada | alta |
| Câmbio | `2102` | 6 | a mesma temperatura do fluido, com − 50 | alta |
| Câmbio | `2108` | 2 | **alavanca**: E0 = P, 00 = R, 20 = N, 40 = D (bits altos); 0x10 no byte 0 durante a troca | alta |
| Câmbio | `2102` | 9 | **marcha engatada**, um bit por marcha: 04 = 1ª, 08 = 2ª, 10 = 3ª, 20 = 4ª, 40 = 5ª (rpm/km/h ≈ 63, 45, 31, 22) | alta |
| Câmbio | `2105` | 5 | temperatura do **motor** que o câmbio recebe (− 40); **não** é o fluido | alta |
| Câmbio | `2108` | 6 | 0x15 em P/N, 0x00 com marcha engatada (R/D) | média |
| Motor | `2102` | 1 | temperatura do motor (− 40), igual ao PID 05 | alta |
| Motor | `2101` | 1 | velocidade em km/h | alta |
| Motor | `2144` | 0–1 | velocidade (× ~128) | alta |
| Motor | `2158` | 4 | acompanha a carga (r = 0,98) e vai a 0 no corte de injeção: candidato a volume injetado (≈ 2 × carga) | média |
| Motor | `2151` | 0 | acompanha a carga (r = 0,99): outro candidato | média |
| Motor | `2115` | 1–2 | contador que subiu 7 em 6,9 km; entre a manhã de 21/11 e 22/11 subiu ~179 km | média |
| Motor | `2103` 1–3, `211A` 1–2 | | contadores que sobem 1 por km; o `2103` é o contador de km da central (veja abaixo) | alta |

O que foi para o app (perfil `core/PerfilMitsubishi.kt`, só para a calibração 1860C02202): temperatura do fluido do
câmbio (alerta a 100 °C, sério a 115 °C) e marcha engatada, no Ao vivo, no painel e na gravação da viagem.

## Morro em 4H e descida no modo manual (06/12/2026, versão 1.0.1)

Cinco gravações no dia: 4h20, 229 km, 9,8 km/L estimados. O dono subiu um morro em **4H** por volta das 10:30 e
desceu à tarde reduzindo no **modo manual** da alavanca.

| Trecho | O que as centrais mostram | Consumo estimado |
|---|---|---|
| 10:26–10:37, subida em 4H (4,3 km) | 20–30 km/h em 2ª e 3ª, carga de 40–48%, 1.700–1.850 rpm; fluido do câmbio de 67 para **88 °C** | 2,5 km/L · 8,7 L/h |
| 15:27–15:38, descida no manual (4,2 km) | 1ª segurada a ~20 km/h, 1.600–1.800 rpm, pedal e carga em 0 (corte de injeção) | 0,6 L/h |
| 15–32 km/h nos outros momentos | | 6,3 km/L · 3,9 L/h |

- **`7E1 2108` byte 2, bit `04` = modo manual.** O byte da alavanca vai de `40` (D) para `44`. Nunca tinha aparecido
  em ~8.600 leituras anteriores; em 06/12 aparece só nos momentos de redução manual (09:55, 15:27–15:38, 16:12,
  17:42). Confirmado pelo dono. `7E1 2104` byte 1 bit 1 e `7E1 210A` byte 1 bit 5 mudaram no mesmo intervalo (poucas
  leituras, confiança baixa).
- **4H não aparece em 7E0 nem em 7E1.** Nenhum bit mudou só na subida, fora os das temperaturas. A relação
  rotação/velocidade ficou no máximo 25% acima do normal (patinação do conversor sob carga); reduzida (4LLc) daria
  quase o dobro, então ela deve ser visível por essa conta, mas ainda não foi gravada.
- A central do 4x4 e a do ABS não respondem nos endereços que o app consulta (7E0–7E7). Para ler a posição da tração
  seria preciso descobrir o endereço delas.
- O custo da tração em si não dá para tirar daqui: o gasto da manhã é o da subida. O teste é o mesmo trecho plano,
  na mesma velocidade, uma vez em 2H e outra em 4H.

## Viagem de 22/11/2026 (restaurante, ida e volta, versão 0.1.26)

Gravação automática nas duas pernas: 10:21–10:46 e 12:51–13:22. Painel no fim: **235.715 km**.

| | Ida | Volta |
|---|---|---|
| Distância somando a velocidade | 13,4 km | 17,9 km |
| Contador `7E0 2103` | 234.143 → 234.156 (+13) | 234.157 → 234.174 (+17) |
| Consumo estimado (carga × rotação, 122 mm³) | 8,4 km/L | 10,8 km/L |

- **`2103` bytes 1–3 é um contador de km**, que acompanha a distância ao km. Só que fica **1.541 km abaixo do
  painel** (234.174 contra 235.715). Talvez a central ou o painel tenham sido trocados em algum momento. O app guarda
  a diferença: o dono digita o painel uma vez em Garagem → Carro, e o hodômetro da Garagem passa a andar sozinho.
- **`214A` byte 0 acompanha o volume injetado**: ≈ 2,39 × carga (r = 0,99, resíduo médio de 1,9). Fica em 16–20 na
  marcha lenta e vai a 0 no corte de injeção. A unidade provável é 0,5 mm³: dá 8–10 mm³ por curso na lenta e 120 mm³
  a 100% de carga, quase os 122 mm³ calibrados com o Car Scanner. Isso confirma o modelo de consumo por outra via, e a
  carga (PID 04) já basta, sem ler mais um LID por volta.
- **`2108` bytes 0 e 1 são o pedal do acelerador**, os dois sensores: iguais entre si, 0 com o pé solto, 95 com
  carga de 46%.
- `2158` byte 4 só sai do 0 com carga acima de ~15%, então não é volume injetado. `2151` byte 0 é ≈ 2 × carga, mas não
  vai a 0 na lenta como deveria. O candidato é o `214A`.
- Falta ainda a média do painel numa viagem, para conferir os 122 mm³ contra o computador de bordo.

## Linha de base de eficiência (30/11/2026)

Objetivo: ter números da viagem antes de qualquer mexida na EGR ou na central, por faixa de velocidade (cidade a
40–60 km/h, estrada a 95–120 km/h).

- **Sem sonda lambda.** A central não informa nenhum PID de sonda (`13`, `1D`, `14`–`1B`, `24`–`2B`, `34`–`3B`, `44`).
  O λ é estimado: ar do MAF (`10`) ÷ diesel do modelo de consumo (carga × 122 mm³) ÷ 14,5. Na lenta de 21/11
  (MAF 15,3 g/s, carga 13,9%, 663 rpm) dá λ ≈ 3,3. Em carga baixa o modelo superestima o diesel (≈ 17 mm³ contra
  8–10 mm³ no `214A`), então o λ ali é um piso.
- **A gravação da viagem passou a ler** MAF (`10`), EGR comandada (`2C`) e erro (`2D`), coletor (`0B`), barométrica
  (`33`) e rail (`23`) a cada volta, e o pedal (`49`) junto com carga, rotação e velocidade. Os LIDs `2101` e `2102` do
  motor saíram das leituras fixas e ficam no rodízio. Cada leitura leva ~76 ms (mediana em 21/11): a volta fica em ~3–4 s.
  Códigos do motor (03 e 07) são lidos no começo e a cada 5 minutos, para saber em que situação o P2426 volta.
- **Pé solto em D não é cruzeiro.** O conversor desacopla e o motor volta à lenta com carga ~13%; o pedal (`49`, 0 com o
  pé solto) separa essa fase ("embalado"). Carga 0 andando só no freio motor, no manual.
- **Patinação do conversor** por marcha, sem relação fixa: o valor baixo de rotação ÷ velocidade (10% mais baixos, com o
  pé no acelerador, a partir de 20 km/h) contra a mediana e o tempo mais de 5% acima dele.
- **Antes e depois de uma reprogramação**, o consumo e o λ estimados não servem para comparar: depois de mexer na
  central, a carga informada pode não corresponder ao diesel injetado, e sem a EGR o MAF sobe em carga parcial. O que
  vale: abastecimentos de tanque cheio na Garagem e os sensores por faixa (MAF, turbo, rail).
- O erro da EGR (`2D`) mostra se a válvula segue o comando. Ele não confirma o P2426, que é o circuito da válvula de
  arrefecimento (bypass do radiador da EGR).

## Plano de teste no carro

1. Fechar o Car Scanner. Ignição ligada, abrir o app, conectar ao Vgate.
2. Conferir em Garagem → Carro se chassi e calibração apareceram.
3. Ligar o motor e rodar a Descoberta (1 a 3 minutos).
4. Exportar o `.zip` e compartilhar o relatório.
5. Ver na aba Registro se apareceu "A ECU não informa o nível do tanque (PID 2F)".
6. Com o motor aquecendo, abrir Explorar 21 em cada LID que respondeu e anotar os bytes que mudam com
   aceleração, com o ar-condicionado e com a temperatura.

## Consumo em diesel

A conta pelo MAF não vale para diesel. Ordem de preferência:
1. PID `5E`, se existir.
2. Volume injetado (mm³ por curso) do serviço 21:
   `L/h = mm³_por_curso × 4 cilindros × (rpm / 2) × 60 / 1.000.000`
3. Correção do fator pelos abastecimentos de tanque cheio registrados na Garagem.
