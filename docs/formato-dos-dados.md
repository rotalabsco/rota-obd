# Formato dos dados gravados

Tudo fica na pasta do app no armazenamento externo (`Android/data/co.rotalabs.obd/files/`) e vai junto
no `.zip` de "Exportar sessões".

## Sessões: `sessoes/sessao_AAAA-MM-DD_HH-mm-ss.ndjson`

Uma linha JSON por observação. Campos comuns:

| Campo | Significado |
|---|---|
| `t_ms` | milissegundos desde o início da sessão (monotônico) |
| `ts` | data e hora em milissegundos desde 1970 |
| `kind` | tipo da linha (abaixo) |
| `mod` | módulo endereçado (`7E0` motor, `7E1` câmbio...) |
| `req` | pedido enviado (`010C`, `2101`, `03`...) |
| `status` | `ok`, `negative`, `no_data`, `timeout`, `error` |
| `resp` | resposta em hexadecimal (só com `ok`) |
| `nrc`, `nrc_meaning` | código e significado da resposta negativa |

Tipos (`kind`): `session`, `adapter`, `probe`, `modules`, `supported`, `pid` (com `name`, `unit`,
`value`), `vehicle_info`, `dtc`, `dtc_decoded` (com `codes`), `lid_sweep`, `lid_sweep_aborted`,
`lid_watch`, `clear_dtc`, `raw`, `coleta`, `consumo`.

`consumo` só aparece na gravação da viagem, uma linha a cada rotação lida (~1 por segundo): `fase` (`parado`,
`acelerando`, `cruzeiro`, `desacelerando`, `embalado` = pé solto em D com o motor em lenta, `freio_motor` = carga 0),
`faixa` de velocidade, `vel`, `rpm`, `carga`, `pedal`, `marcha` (perfil da Pajero; null em P/R/N), `variacao_kmh_s`
(variação da velocidade nos últimos ~4 s), `rpm_por_kmh` (para a patinação do conversor), `temp_motor`, `egr`
(comandada), `lambda` (estimado), `l_h` e `km_l` (instantâneo cru, pelo modelo de consumo; `km_l` null parado),
`km_l_suave` (o do painel) e `media_km_l` (média da viagem até ali). São estimativas derivadas das linhas `pid`,
gravadas para a análise não precisar refazer as contas; valor sem leitura recente fica null.

`session` (a primeira linha de cada arquivo) e o início de cada passo da `coleta` trazem a versão: `app_version`,
`app_build` (o número da Versão de teste), `android` (nível da API) e `aparelho`. Os relatórios e o
`LEIA-ME.txt` da exportação também dizem a versão. Assim dá para saber se um problema já foi corrigido numa
versão mais nova.

`coleta` marca o início e o fim de cada passo da Coleta guiada: `event` (`inicio` ou `fim`), `step` (id do
passo, em `core/GuidedCollection.kt`), `title` no início e `status` no fim (`concluído`, `interrompido` ou
`gravado`, este para a gravação da viagem, que não tem duração).

Regra: falha de leitura nunca vira zero. Se não houve resposta, a linha diz isso no `status`.

Exemplo:
```json
{"t_ms":1532,"ts":1763049000123,"kind":"pid","mod":"7E0","req":"010C","status":"ok","resp":"410C1AF8","name":"Rotação","unit":"rpm","value":1726}
{"t_ms":9810,"ts":1763049008401,"kind":"lid_sweep","mod":"7E0","req":"2105","status":"negative","nrc":"31","nrc_meaning":"identificador fora da faixa"}
```

## Relatórios: `sessoes/relatorio_<timestamp>.md`

Texto gerado pela Descoberta, o mesmo de "Compartilhar relatório". Quando a Descoberta é um passo da Coleta guiada, o nome
leva o id do passo: `relatorio_<timestamp>_<passo>.md`.

A gravação da viagem também deixa um relatório, `relatorio_<timestamp>_viagem.md`, quando grava ao menos 1 minuto (é
regravado a cada 2 minutos, para não se perder se a central desligar no meio): a linha de base de eficiência
(`core/TripReport.kt`). Por faixa de velocidade (parado, 5–40, 40–60, 60–95, 95–120, acima de
120 km/h) e por fase (parado, acelerando, cruzeiro, desacelerando, pé solto) traz consumo estimado, λ estimado (MAF ÷ diesel do modelo de consumo), corte de injeção, EGR comandada e erro
(PIDs 2C e 2D), MAF, turbo e rail, o λ com o pé no fundo (carga a partir de 90%), o cruzeiro por faixa com rotação e marcha mais usada, o consumo e a patinação do conversor por marcha, o tempo e o
diesel com o motor frio (abaixo de 70 °C), a diferença de altitude pela barométrica e os códigos de falha do motor (lidos
no começo e a cada 5 minutos, com velocidade, carga, EGR e temperatura de quando um código novo apareceu). Aparece em Coleta guiada → Gravar a
viagem, com "Compartilhar relatório", e vai para a pasta do passo no `.zip`.

## Garagem: `garagem.json`

```json
{
  "version": 1,
  "vehicle": {"name": "...", "vin": "...", "calibration": "...", "plate": "...",
              "make": "Mitsubishi", "model": "Pajero Full", "year": 2014, "engine": "3.2 DI-D 4M41",
              "fuel": "Diesel", "tankFuel": "", "displacementL": 3.2, "transmission": "Automático",
              "tankLiters": 88, "initialOdometerKm": 140000},
  "fuel": [{"id": "a1b2c3d4", "date": 1763049000000, "odometerKm": 148920, "liters": 71.3,
            "totalPrice": 456.32, "fullTank": true, "station": "...", "note": ""}],
  "items": [{"id": "...", "name": "Óleo e filtro do motor", "intervalKm": 10000, "intervalMonths": 12, "note": ""}],
  "records": [{"id": "...", "itemId": "...", "date": 1763049000000, "odometerKm": 148000, "cost": 650, "description": "..."}],
  "lastFuelLevelPct": 42.5,
  "lastFuelLevelAt": 1763049000000
}
```

`fuel` é um de `Gasolina`, `Etanol`, `Flex`, `Diesel`, `Outro` (vazio enquanto o dono não escolheu) e, com
`displacementL`, decide como o consumo do Ao vivo é calculado (`core/FuelModel.kt`). `tankFuel` só vale para
flex sem sensor de etanol: `Gasolina` ou `Etanol`.

A linha `session` de cada sessão traz o mesmo carro em `car` (`make`, `model`, `year`, `engine`, `fuel`,
`displacementL`, `transmission`), sem chassi nem placa: é o que liga os dados a um modelo na hora de montar um perfil.

Consumo tanque a tanque: calculado entre dois abastecimentos de tanque cheio, somando os litros de todos os
abastecimentos depois do primeiro até o segundo (inclusive os parciais).

## Vencimentos: `vencimentos.json`

```json
{
  "version": 1,
  "deadlines": [{"id": "...", "name": "IPVA", "due": 1768003200000, "repeatMonths": 12,
                 "warnDaysBefore": 15, "amount": 3180, "note": "cota única"}]
}
```

`repeatMonths` nulo significa que não se repete (ao marcar como pago, a data é limpa).

## Gravação segura

`garagem.json` e `vencimentos.json` são gravados num arquivo temporário e renomeados. Se um arquivo
estiver corrompido ao abrir, ele é copiado para `*.corrompido-<timestamp>` e o app recomeça vazio, sem
perder o original.

## Exportação (.zip)

Organizada por categoria (`core/ExportLayout.kt`):

| Pasta | Conteúdo |
|---|---|
| `coleta/NN-passo/` | as linhas de cada passo da Coleta guiada, recortadas das sessões pelos marcadores `coleta`, e o relatório quando o passo é uma Descoberta |
| `descobertas/` | relatórios de Descobertas feitas fora da Coleta guiada |
| `sessoes-completas/` | as sessões inteiras, sem recorte |
| `garagem/` | `garagem.json` e `vencimentos.json` |
| `LEIA-ME.txt` | o que tem em cada pasta e a lista dos passos gravados, com o status |

O relatório em texto sai sem o número de série do chassi (os 6 últimos caracteres viram `*`). As pastas
`sessoes-completas/` e `garagem/` trazem o chassi completo, a placa e os abastecimentos; o `LEIA-ME.txt` avisa.

Nada é apagado automaticamente: os arquivos ficam na central até o app ser desinstalado.

## Envio à RotaLabs (opcional)

Só existe para quem aceitou em "Ajudar com o seu carro" (primeira abertura ou Versão → Dados enviados).
O formato é montado em `core/Contribution.kt` e conferido pelo servidor em `workers/obd-coleta/src/esquema.ts`,
no repositório do site. Os dois lados têm a mesma lista de campos; `ContributionTest` grava exemplos em
`app/build/exemplos-coleta/`, que são copiados para `workers/obd-coleta/test/fixtures/` e validados lá.
Mudou o formato: muda nos dois, e sobe `Contribution.TERM` se mudar o que a pessoa aceitou enviar.

| Campo | O que é |
| --- | --- |
| `v`, `tipo` | versão do formato (1) e `basico` ou `viagem` |
| `instalacao`, `segredoHash` | número sorteado no aparelho e o hash do segredo que permite apagar |
| `termo`, `aceitoEm`, `enviadoEm` | versão do termo aceito e as datas (só o dia) |
| `app`, `adaptador` | versão do app, Android, aparelho; versão do chip e protocolo do adaptador |
| `carro` | marca, modelo, ano, motor, combustível, cilindrada, câmbio, calibração, nome da central, `chassi11` |
| `consumo` (básico) | modo de cálculo, média estimada e média do tanque |
| `modulos` (básico) | por módulo: PIDs suportados, leituras, códigos de falha, respostas do serviço 21 |
| `viagem` (viagem) | `id`, `parte`, `partes`, `duracaoS` e `series`: por pedido, `t` (ms desde o começo) e `v` (valor) ou `h` (resposta crua) |

Nunca entram: placa, chassi completo, nome do carro, abastecimentos, manutenções, vencimentos, o hodômetro
digitado na Garagem, nome ou endereço do adaptador, data e hora das leituras. Uma resposta crua que repita o
chassi sai com o número de série trocado por `*` (o chassi conhecido pelo app e qualquer sequência de 17 bytes
com formato de chassi).

Atenção: as respostas cruas do fabricante (serviços 21 e 22) vão como a central respondeu. Elas podem trazer
contadores internos, como o contador de km da central do motor da Pajero (`21 03`). A política de privacidade
cita essas respostas; ao mapear um carro novo, se aparecer ali algo que identifique a pessoa, o pedido sai da lista.

- **Quando:** o básico depois de cada Descoberta completa (até 2 por dia); a viagem ao fim de uma gravação
  de 10 minutos ou mais (1 por dia), em partes de até 10.000 leituras. O modo demonstração não envia.
- **Fila:** `files/fila-de-envios/` na área interna do app (não entra no `.zip`), até 20 MB, já em gzip.
  Sem internet, limite do dia ou servidor fora do ar: tenta de novo depois. Qualquer outra recusa descarta o envio.
- **Apagar:** `DELETE /v1/instalacoes/{instalacao}` com o segredo. Depois disso o app sorteia outra instalação
  se a pessoa voltar a aceitar.
