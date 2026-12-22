# Mudanças

O que mudou em cada versão do Rota.OBD: o que entrou no app e o que foi descoberto no carro.
As versões seguem `maior.menor.correção`. Entre uma versão e outra, cada mudança sai antes como
**versão de teste** (`1.0.0-teste.N`, em que N é o número do build).

Como ler: **Novo** é recurso que não existia, **Mudou** é comportamento diferente do anterior,
**Corrigido** é defeito, **Descoberto** é o que aprendemos lendo o carro.

## [1.0.2] - 2026-12-07

O app passa a poder subir sozinho quando a central liga, sem ninguém abrir a tela.

### Novo

- **Iniciar junto com a central** (tela Conexão, desligado por padrão). Quando a central liga, o app sobe sem abrir a tela, conecta ao último adaptador e, com "Gravar toda viagem sozinho" ligado, começa a gravar. Se o Android fechar o app no meio do caminho, pede para ele ser religado.
- **Mais dois jeitos de a central chamar o app.** Na Pajero o app nunca subiu sozinho entre 07 e 09/12: a central parece só dormir ao desligar o carro, e aí o aviso de boot não vem. O app passa a subir também quando um aparelho Bluetooth conecta à central (o celular, ao ligar o carro) e com o aviso de "inicialização rápida" que algumas centrais mandam ao acordar.
- **Com "Iniciar junto com a central" ligado, o app fica sempre em primeiro plano**, com a notificação "Em espera" mesmo sem adaptador conectado. Depois de uma atualização da central, o app passou a ser fechado assim que saía da tela; antes, ele só ficava em primeiro plano enquanto conectava ou estava conectado.
- **Até quando o app ficou vivo.** A cada abertura, os inícios ganham uma linha dizendo até que horas o app estava vivo da vez anterior, se estava conectado, com o serviço ligado e com a tela aberta.
- **Últimos inícios dizem há quanto tempo a central e o app estão ligados.** Central ligada há dias quer dizer que ela só dorme; app recém-aberto quer dizer que ela fechou o app ao dormir.
- **Últimos inícios no Registro.** O app anota cada vez que subiu e por quê (aberto na tela, a central ligou, o Android religou). A lista também vai na exportação, em `inicios.txt`.

- **A primeira abertura sugere a Descoberta antes de pedir o envio.** O tour passa a ter quatro telas: o que o app faz, qual é o seu carro, a Descoberta e, só quando ela termina, o pedido de envio. Quem aceita nessa hora já envia os dados do carro, sem precisar saber da Descoberta. Dá para pular a Descoberta e responder ao pedido na hora.
- **Viagem que ficou sem fim é fechada na abertura seguinte.** Na central, o app morre junto com a ignição, antes de a viagem terminar: por isso o relatório de eficiência e o envio da viagem não saíam. Agora, ao abrir, o app fecha as viagens dos últimos 7 dias que ficaram abertas, grava o relatório e põe a mais nova na fila de envio (se começou depois do aceite).
- **Dados enviados diz o que saiu e o que falta.** Uma linha para os dados do carro e outra para as viagens: enviado (com dia e hora), na fila esperando a internet, ou o que falta para sair. Se o servidor recusar ou não houver internet, a tela diz. Com nada enviado ainda, traz o botão "Fazer a Descoberta e enviar".
- Na tela Conexão (o bloco do Bluetooth, no canto do menu), "Iniciar junto com a central" e "Gravar toda viagem sozinho" subiram para o topo.

### Mudou

- Ligar o envio com uma Descoberta completa já feita naquela abertura do app envia na hora, sem pedir outra.
- **Voltar não desconecta mais.** A leitura deixou de depender da tela: sair do app com Voltar mantém a conexão e a gravação, com a notificação do Rota.OBD. Para parar, use Desconectar na tela Conexão.

### Corrigido

- Quando a conexão com o adaptador caía no meio da viagem, o arquivo da sessão fechava antes do marcador de fim. Agora o passo termina primeiro.

### Descoberto

- Câmbio `7E1 2108`, byte 2, bit `04`: alavanca no **modo manual** (o byte vai de `40` para `44`). Confirmado pelo dono em 06/12: 1ª segurada numa descida, com corte de injeção.
- **4H não aparece** no motor nem no câmbio: na subida de 06/12 em 4H nenhum byte mudou além das temperaturas. O fluido do câmbio chegou a 88 °C, o mais quente já gravado.

### Limite conhecido

- Central que fecha os apps ao desligar o carro e acorda sem reiniciar não avisa o app. Nesse caso, inclua o Rota.OBD na opção de início automático da própria central.

## [1.0.1] - 2026-12-05

O app passa a poder enviar os dados do carro à RotaLabs, para montarmos perfis de outros modelos.
Só envia quem aceita: vem desligado.

### Novo

- **Ajudar com o seu carro.** Dois interruptores, desligados por padrão: enviar os dados básicos do carro (depois de cada Descoberta completa) e enviar também as viagens gravadas. Sem conta, nome ou e-mail: o envio leva um número sorteado no aparelho.
- **Primeira abertura em três telas:** o que o app faz, qual é o seu carro e o pedido de envio. Quem já usava o app vê só a última, uma vez.
- **Versão → Dados enviados.** Os mesmos interruptores, "Ver o próximo envio" (mostra exatamente o que sai) e "Apagar o que já enviei" (apaga do servidor na hora e desliga os envios).
- **Fila de envio.** Sem internet na central, o envio espera no aparelho (até 20 MB) e sai quando houver conexão.
- Política de privacidade do envio em `rotalabs.co/br/labs/rota-obd/privacidade`.

### O que é enviado e o que nunca é

- **Dados básicos:** marca, modelo, ano, motor, combustível, cilindrada e câmbio informados; calibração e nome da central; os 11 primeiros caracteres do chassi (fabricante, modelo e ano, sem o número de série); o que a Descoberta leu (PIDs, leituras, códigos de falha, respostas do serviço 21); o modo e as médias de consumo; versão do app, do Android, do aparelho e do adaptador.
- **Viagens:** as leituras da gravação, com o tempo contado do começo da viagem. Sem data, hora ou localização. Só viagens de 10 minutos ou mais, no máximo uma por dia.
- **Nunca:** placa, chassi completo, abastecimentos, manutenções, vencimentos, localização, nome ou endereço do adaptador. Se a central repete o chassi dentro de uma resposta do fabricante, o número de série é apagado antes do envio.
- Fica guardado por 12 meses e depois é apagado sozinho.
- O modo demonstração não envia nada.

### Mudou

- O texto da pergunta "Qual é o seu carro?" não diz mais "nada é enviado sozinho": agora a escolha é feita na tela seguinte.

## [1.0.0] - 2026-12-05

Primeira versão estável. O app deixa de ser só da Pajero: pergunta qual é o carro e escolhe a
conta de consumo que serve para ele.

### Novo

- **Qual é o seu carro?** Na primeira abertura o app pergunta marca, modelo, ano, motor, combustível, cilindrada e câmbio. Dá para pular e preencher depois em Garagem → Carro.
- **Consumo em outros carros.** O app escolhe sozinho a melhor conta que o carro permite:
  1. vazão informada pela central (PID 5E), em qualquer combustível;
  2. gasolina, etanol ou flex com sensor de fluxo de ar (MAF, PID 10);
  3. gasolina, etanol ou flex sem MAF, pela pressão do coletor, temperatura do ar e cilindrada;
  4. diesel com perfil (hoje, a Pajero 4M41).
- **Carro flex.** Se a central informa o teor de etanol (PID 52), o app usa. Se não, você escolhe o que está no tanque.
- **Canal estável e canal de teste.** O app passa a avisar só das versões estáveis. Quem quiser receber cada mudança antes liga "Receber versões de teste" na aba Versão.
- **Enviar os dados do carro ao projeto.** Botão na Descoberta que abre a issue "Novo carro" no GitHub. Nada é enviado sozinho.
- Relatórios, sessões e o LEIA-ME da exportação trazem o carro informado, para sabermos de que modelo são os dados.
- A Garagem explica como o consumo está sendo calculado ou o que falta para calcular.

### Mudou

- **Consumo, média da viagem e λ não aparecem mais em carro para o qual a conta não vale.** Antes, a conta da Pajero (122 mm³ por injeção, 4 cilindros, diesel) era mostrada em qualquer carro e dava número errado sem aviso. Diesel sem PID 5E e sem perfil fica sem consumo até ter perfil.
- O λ estimado e o relatório de eficiência da viagem ficam só nos carros com perfil de diesel.
- O relatório em texto sai sem o número de série do chassi (os 6 últimos caracteres). O `.zip` continua com o chassi completo, e o LEIA-ME avisa.
- O combustível na Garagem virou escolha (gasolina, etanol, flex, diesel, outro) em vez de texto livre.
- A versão instalável passa a ser um build de lançamento, com o nome `rota-obd.apk`.
- A gravação da viagem só pede os dados do câmbio da Pajero ao carro que os conhece. Antes, pedia a qualquer carro, a cada volta.
- Os dados que o motor informa são lidos já na conexão: a primeira viagem gravada sozinha não fica mais sem consumo e com o Ao vivo vazio.

### Limites conhecidos

- Só a Pajero Full 3.2 DI-D (4M41) foi testada no carro. As contas dos itens 1 a 3 são as fórmulas usuais de OBD e têm teste automático, mas ainda não foram conferidas num carro. Se o seu número ficar diferente do real, conte numa issue.
- Nas contas 2 e 3 o app supõe mistura na proporção certa. Com o pé no fundo e no freio motor a estimativa erra.
- Carros fora do CAN de 11 bits (CAN de 29 bits, K-Line) não foram testados e a leitura por módulo provavelmente falha.
- Os perfis em `profiles/` ainda não são lidos pelo app: o perfil da Pajero está no código.

## [0.1.30] - 2026-11-30

### Novo

- **Linha de base de eficiência da viagem**: consumo, λ estimado, EGR e sensores por faixa de velocidade e por fase da condução (parado, acelerando, cruzeiro, embalado, freio motor), num relatório ao fim de cada gravação.
- λ estimado no Ao vivo e no painel flutuante.
- A gravação da viagem lê MAF, EGR comandada e erro, coletor, barométrica, rail e pedal a cada volta, e os códigos do motor no começo e a cada 5 minutos.
- Patinação do conversor de torque por marcha.

### Descoberto

- A central da Pajero não informa nenhum PID de sonda lambda. O λ sai do ar do MAF dividido pelo diesel estimado. Na marcha lenta dá cerca de 3,3.
- Em D, com o pé solto, o conversor desacopla e o motor volta à marcha lenta com carga de 13%, não 0. O pedal (PID 49) separa essa fase do cruzeiro.
- Cada leitura leva cerca de 76 ms; a volta completa da gravação fica em 3 a 4 segundos.
- Depois de uma reprogramação da central, o consumo e o λ estimados deixam de servir para comparar antes e depois. Valem os abastecimentos de tanque cheio e os sensores por faixa.

## [0.1.20 a 0.1.28] - 2026-11-22

### Novo

- **Consumo estimado em km/L** pela carga e rotação, aba Versão e pressões em bar.
- **Câmbio da Pajero**: temperatura do fluido (alerta a 100 °C, sério a 115 °C) e marcha engatada, no Ao vivo, no painel e na gravação da viagem.
- **Gravação automática da viagem**: começa sozinha com o adaptador conectado e o motor ligado.
- **Consumo instantâneo suavizado**, com ▲/▼ contra a média da viagem e ∞ no corte de injeção.
- **Hodômetro pela central**: informando o painel uma vez, o hodômetro da Garagem anda sozinho.
- ✕ para fechar o painel flutuante até a próxima conexão.

### Corrigido

- Faixa duplicada no Ao vivo durante a gravação da viagem.

### Descoberto

Coleta de 22/11 (11 min, 6,9 km) e viagem de ida e volta no mesmo dia, cruzando cada byte do serviço 21 com rotação, velocidade, carga e temperatura:

- Câmbio `2108`, byte 4: temperatura do fluido (valor − 40). A frio bateu com a temperatura ambiente.
- Câmbio `2108`, byte 2: alavanca (P, R, N, D).
- Câmbio `2102`, byte 9: marcha engatada, um bit por marcha.
- Motor `2103`, bytes 1 a 3: contador de km. Acompanha a distância ao km, mas fica 1.541 km abaixo do painel.
- Motor `214A`, byte 0: volume injetado, cerca de 0,5 mm³ por unidade. Dá 120 mm³ a 100% de carga, quase os 122 mm³ da calibração: o modelo de consumo foi confirmado por outra via.
- Motor `2108`, bytes 0 e 1: os dois sensores do pedal do acelerador.

## [0.1.6 a 0.1.18] - 2026-11-21

Primeiro teste no carro e primeira viagem (151 km).

### Novo

- **Falhas com descrição** em português e escolha dos dados do Ao vivo.
- **Atualização pelo próprio app**, com chave de assinatura fixa para instalar por cima.
- **Coleta guiada** passo a passo e exportação organizada por categoria; a versão do app fica gravada em sessões, relatórios e exportação.
- **Leitura e gravação em segundo plano**.
- **Painel flutuante** por cima do Maps, com os valores escolhidos e o status da gravação.

### Corrigido

- Um passo da coleta era cancelado pelo Ao vivo.
- O APK saía com chave nova a cada build e não instalava por cima do anterior.

### Descoberto

- O motor informa 26 PIDs padrão. Não informa nível do tanque (2F), vazão de combustível (5E) nem temperatura do óleo (5C).
- Turbo pela diferença entre coletor e barométrica: máximo de 1,33 bar. Rail: máximo de 1.380 bar.
- O câmbio responde em `7E1`. Serviço 21: 101 identificadores no motor e 14 no câmbio.
- Consumo: o modelo dava 14,5 km/L com 80 mm³ de referência e o Car Scanner marcou 9,5 km/L. Calibrado para 122 mm³.
- No manual, reduzindo, a carga vai a 0: freio motor com a injeção cortada.
- Código P2426 (válvula de arrefecimento da EGR) recorrente: volta depois de cerca de 150 km.

## [0.1.3] - 2026-11-14

Primeira versão, na fase de descoberta.

### Novo

- Conexão por BLE e por Bluetooth clássico com adaptadores ELM327.
- **Descoberta**: módulos, PIDs padrão, chassi e calibração, códigos de falha e varredura do serviço 21.
- **Ao vivo**, **Falhas** (leitura e limpeza com confirmação) e **Explorar 21**.
- Gravação em NDJSON e exportação em `.zip`.
- **Garagem**: carro, abastecimentos com consumo tanque a tanque, manutenções e vencimentos.
- **Modo de espera**: pausa com o motor desligado e reconecta sozinho.
- Modo demonstração com um ELM327 simulado.
- Visual do RotaLabs DS e APK gerado pelo GitHub Actions.
