# LeitorECU – OBD2 / ELM327 para Renault Clio 1.0 16V (Siemens SIM 32)

App para Windows, em Python e Tkinter, que lê os dados da central de injeção usando um adaptador ELM327. O adaptador pode ser Bluetooth LE, USB/Bluetooth clássico (porta COM) ou Wi-Fi.

Foi feito e testado num **Renault Clio II 1.0 16V Hi-Power 2005 (Brasil)**, motor D4D, central **Siemens SIM 32**. Essa central **recusa os dados padrão do OBD2** (modo 01) e só entrega dados ao vivo pelos comandos próprios da Renault (KWP2000, serviço `21`). Por isso o app tem um **modo Renault**, cujo mapa de bytes foi descoberto comparando medições do carro com os valores de referência do manual da Renault.

## Como usar
1. Instale o Python 3.8 ou mais novo.
2. Dê dois cliques em `iniciar.bat`. Na primeira vez, ele instala o `pyserial` e o `bleak`.
   - `conectar_clio.bat` abre o app, conecta no adaptador Bluetooth LE e já começa a ler.
3. Ligue o ELM327 no conector OBD e ligue a ignição.
4. Na aba **Conexão**, escolha o tipo de adaptador e clique em **Conectar**:
   - **Bluetooth LE (ex.: OBDBLE):** não precisa parear no Windows. Clique em **Procurar**, escolha o adaptador e conecte. Feche antes o app do celular, porque o adaptador aceita uma conexão por vez.
   - **Bluetooth clássico:** pareie no Windows (PIN 1234 ou 0000) e escolha a porta COM **de saída**.
   - **USB:** se a porta não aparecer, instale o driver CH340 ou FTDI.
   - **Wi-Fi:** conecte o PC à rede do adaptador (padrão 192.168.0.10:35000).
   - **Simuladores:** "Simulador" (OBD2 padrão) e "Simulador Renault" servem para testar sem o carro.

## App Android (APK)
O arquivo pronto para instalar é [`apk/LeitorECU.apk`](apk/LeitorECU.apk). Ele roda no Android 6 ou mais novo (celular ou multimídia) e conecta em adaptadores ELM327 **Bluetooth comum (pareado), Bluetooth LE ou Wi-Fi**. Funciona no Clio SIM 32 (modo Renault) e em carros com **OBD2 padrão**, como o Logan 2015 (ver abaixo).
- Para instalar, copie o arquivo para o celular, abra e permita "instalar apps desta fonte". O Play Protect pode avisar que o app é desconhecido, porque foi assinado com a chave de teste.
- Tem quatro telas:
  - **Painel** configurável: em **Personalizar**, você escolhe os medidores, a ordem (▲▼) e quais ficam **grandes**. Além dos valores identificados, dá para adicionar **bytes ainda sem nome** que estejam variando (mostrados em valor bruto).
  - **Gráfico** ao vivo de até dois valores, cada um com sua escala, nas janelas de 30, 60 ou 120 s.
  - **Pista** (usa o GPS do celular e a rotação da central):
    - **marcha atual**, calculada pela velocidade ÷ rotação. O app aprende sozinho as relações do câmbio: basta rodar uma vez passando por todas as marchas;
    - **cronômetro 0–100** com parciais 0–60 e 0–80, cálculo entre leituras do GPS e histórico com a rotação máxima;
    - **gráfico de aceleração por marcha** (m/s² × rpm, uma curva por marcha; por padrão só conta as acelerações com o pedal acima de 60 %);
    - **leitura rápida**: com a aba Pista aberta, o app lê só os blocos `21A2` e `21A4` (rotação, corte de injeção, pedal e tempo de injeção) e atualiza os outros a cada 5 leituras. A rotação chega cerca de 2,5 vezes mais rápido;
    - **descoberta automática da velocidade na central**: compara cada byte com a velocidade do GPS enquanto você dirige. Ao achar o byte, passa a usar a velocidade da central na marcha e no consumo;
    - **gravação da sessão** em CSV (`Downloads/LeitorECU/sessao_*.csv`): velocidade do GPS, aceleração, marcha e todos os valores da central.
  - **Diagnóstico**: ler e apagar códigos de falha. Também tem **informações completas da central**: referência, Vdiag, fornecedor, hardware, programa, versão e calibrações, além de tentar ler o VIN (2181), a rede (2182) e a rastreabilidade (2184).
  - **Bytes**: os blocos `21A0` a `21A4` (✓ = já identificado) e a captura guiada, que salva em `Downloads/LeitorECU/`.
- O botão **Demo** simula a central e serve para ver as telas sem o carro.
- O código-fonte (Kotlin, sem dependências externas) está em [`android/`](android/). Para compilar, use JDK 17 e Android SDK 34, criando `android/local.properties` com `sdk.dir=...`, e rode `gradlew assembleDebug`.

## Outros carros: OBD2 padrão (ex.: Logan 2015 1.0 16V) – app 1.20
Ao conectar, o app descobre sozinho qual é o carro:
- **Clio SIM 32**: a central responde `0100` sem nenhum PID e recusa o modo 01. Continua no modo Renault (`21A0`–`21A4`).
- **OBD2 padrão**: a central lista os PIDs no `0100`/`0120`/`0140` e responde `010C`. É o caso de carros com OBDBr-2, como o Logan 2015 1.0 16V Hi-Flex (motor D4D, diagnóstico pela rede CAN). O app tenta os protocolos Automático, CAN 11 bits 500k (`ATSP6`) e KWP rápido.

No perfil OBD2, cada PID vira um "bloco", com os mesmos nomes de valor do Clio. Por isso Painel, Gráfico, Pista, mapas, saúde do motor e consumo funcionam iguais:

| Valor | PID | Conversão (norma SAE J1979) |
|---|---|---|
| Rotação | `0C` | (256A+B)/4 rpm |
| Velocidade | `0D` | A km/h (direto da central, sem precisar do GPS) |
| Pressão do coletor | `0B` | A × 10 mbar |
| Temperatura da água / do ar | `05` / `0F` | A − 40 °C |
| Avanço | `0E` | A/2 − 64 ° |
| Pedal / borboleta | `49`, `4A` / `11`, `45` | A × 100/255 % |
| Sonda dianteira / traseira | `14` / `15` | A/200 V |
| Correção curta / longa | `06` / `07` | curta em byte bruto (128 = neutro, igual ao PR035 do Clio); longa em % |
| Malha fechada / corte | `03` | 2 = malha fechada; 4 com sonda < 0,2 V e motor girando = corte na desaceleração |
| Carga, bateria, tanque, pressão atm., MAF, λ pedido, etanol | `04`, `42`, `2F`, `33`, `10`, `44`, `52` | só se a central tiver |

- **Consumo**: o OBD2 não informa o tempo de injeção. O app calcula o ar que entra no motor: pelo MAF, se houver, ou por pressão do coletor × 999 cm³ × rotação ÷ temperatura do ar, com eficiência volumétrica de 0,80. Depois divide pela relação ar/combustível e aplica as correções da sonda. Em *Consumo e calibração*, escolha o que tem no tanque: gasolina E30, meio a meio ou etanol. Contas de referência: lenta (760 rpm, 330 mbar) ≈ 0,7 L/h; 90 km/h em 5ª (2.900 rpm, 720 mbar) ≈ 15,6 km/L. O número fica certo depois de **uma calibração no abastecimento**.
- **Marchas**: relações do câmbio JH (3,73 · 2,05 · 1,39 · 1,03 · 0,76). As fichas do Logan divergem no diferencial (4,07 ou 4,92) e no pneu, então o app **descobre a escala sozinho**: depois de umas 60 leituras estáveis em 2 marchas ou mais, a marcha aparece. Até lá a aba Pista mostra "?" e o progresso.
- **Mapas** (aba Gráfico): ponto e **carga** (no lugar da injeção).
- **Diag.**: códigos de falha no formato CAN, mais VIN, calibração e nome da central (modo 09).
- **Cada carro tem seus próprios dados**: consumo, marchas, mapas, saúde, Painel e Aprender são separados. Trocar de carro não mistura nada.
- **Demo OBD2 padrão** no menu ⋮ simula uma central CAN, para ver as telas sem o carro.

## Multimídia (central do carro)
- **Instalação**: copie o `apk/LeitorECU.apk` para um pendrive, abra na multimídia e permita "fontes desconhecidas". Bluetooth LE, GPS e tela de toque não são obrigatórios para instalar.
- **Adaptador**: menu ⋮ → *Adaptador*.
  - **Bluetooth**: primeiro usa o adaptador **pareado** nas configurações (ELM327 Bluetooth comum, PIN 1234 ou 0000; é o mais usado em multimídia). Se não houver, procura um adaptador Bluetooth LE.
  - **Wi-Fi**: IP e porta do adaptador, padrão `192.168.0.10:35000`.
- **Escolher adaptador Bluetooth** (menu ⋮, app 1.21): lista **tudo** o que o Bluetooth do aparelho enxerga (pareados, Bluetooth LE e Bluetooth comum não pareado, ★ = nome de OBD) e salva o escolhido. Se o ELM327 não aparecer nem aqui nem no Bluetooth da multimídia, o Bluetooth dela serve só para telefone e música: use um ELM327 Wi-Fi. No Android 11 ou mais antigo, a Localização precisa estar ligada para a busca funcionar (o app avisa).
- **Log da comunicação** (Diag.): registra a busca do adaptador, os pedidos à central e as respostas. O botão **Compartilhar** manda o log por WhatsApp ou e-mail.
- **Falhas** (Diag.): no CAN, a resposta de cada módulo é lida separada. "Permanentes" lê o modo 0A: o OBDBr-2 não deixa o "Apagar" tirar essas falhas. Se a central recusar o apagar, o app mostra o motivo (ex.: `7F 04 22` = desligue o motor e deixe só a ignição). Depois de apagar, o app lê de novo para conferir.
- **Abrir junto com a multimídia**: menu ⋮ → *Abrir junto com a multimídia*. Escolha "na tela" ou "em segundo plano"; esta segunda opção deixa só o widget e a notificação. O app abre quando a multimídia liga e conecta sozinho.
  - O app escuta o aviso de "ligou" do Android (`BOOT_COMPLETED`) e os avisos de multimídias que só "acordam" (`ACC_ON`, `com.fyt.boot.ACCON`, QUICKBOOT).
  - No Android 10 ou mais novo, abrir sozinho exige a permissão **"Sobrepor a outros apps"**. O app pede ao ligar a opção.
  - Algumas multimídias também pedem liberar o app em "Iniciar automaticamente" ou "Apps em segundo plano".
- **Segundo plano**: uma notificação fixa ("LeitorECU – conectado") impede que o Android feche o app quando o GPS ou a música vão para a frente. Se a multimídia só dorme com a chave desligada, o app continua aberto e reconecta sozinho quando o carro liga.
- **Widget**: segure num espaço vazio da tela inicial → Widgets → LeitorECU. Ele mostra 1 valor grande e 3 pequenos (padrão: consumo agora, média da viagem, L/h e temperatura) e atualiza a cada 2 s. Para trocar os valores: menu ⋮ → *Widget: escolher valores* (qualquer valor do Painel).
- **Tela larga**: o Painel usa 3 colunas a partir de 640 dp e 4 colunas a partir de 960 dp (multimídia deitada).

## Abas (app para PC)
- **Painel:** valores convertidos (rotação, pressão do coletor, temperaturas, avanço, injeção, sonda lambda, bateria e outros). Pode gravar tudo em CSV.
- **Renault (bruto):** mostra cada byte dos blocos `21A0`–`21A4` com mínimo e máximo. Os bytes que variaram ficam em amarelo. Tem botões de anotação e a **captura guiada**, uma tela cheia com avisos para acelerar e soltar, que salva o resultado em `capturas/`.
- **Diagnóstico:** lê códigos de falha armazenados (03) e pendentes (07), mostra a luz de injeção e apaga os códigos (04).
- **Terminal:** para enviar comandos AT e de diagnóstico à mão.

O app reconecta sozinho se a conexão cair.

## Protocolo (testado no carro)
- Linha K, **ISO 14230-4 KWP2000 com início rápido**, 10.400 bps. Funciona no protocolo Automático ou no 5 do ELM. Os protocolos 4 e 3 não conectam.
- Central no endereço `0x7A`, ferramenta em `0xF1`.
- Ao reconectar, espere cerca de 6 s, porque a sessão anterior precisa expirar (o tempo máximo de espera entre mensagens, P3max, é 5 s).
- Identificação (`2180`): ref. 8200539152, hardware 8200400246, programa 00D4, versão 5000, versão de diagnóstico 04, fornecedor 001 (Siemens).
- Modo 01 → `7F 01 12` (recusado). Os modos 03 e 07 funcionam.
- Com o clone OBDBLE v2.1, os blocos `21A5` em diante voltam com lixo. O app lê só `21A0` a `21A4`.

## Mapa dos dados (SIM 32, programa D4, Vdiag 04)
Os índices são do byte de dados, depois do `61 xx`. As referências vêm do manual Renault 17B "Inyección SIM 32 / D4 / Vdiag 04, 08".

| Dado | Bloco / bytes | Conversão | Situação |
|---|---|---|---|
| Rotação | `21A2` 7–8 | valor direto (rpm) | ✅ marcha lenta ~750 (manual: 752) |
| Pressão do coletor | `21A0` 12–13 | × 0,0578125 + 103 mbar | ✅ ~355 mbar em marcha lenta (manual: ~350), pressão atmosférica com o motor desligado |
| Avanço de ignição | `21A4` 15 | × 0,375 − 23,625 ° | ✅ −23,6° desligado (manual: −24°), 0–2° em marcha lenta |
| Tempo de injeção | `21A4` 13–14 | × 4 µs | ✅ ~4,0 ms em marcha lenta (manual: 3,5–4) |
| Sonda lambda montante | `21A2` 11 | × 9,76 mV | ✅ oscila 0,1–0,9 V em malha fechada |
| Pedal do acelerador (PR126) | `21A3` 15 | × 100/256 % | ✅ 14 % com o pé fora (manual: 14 %) |
| Pedal pistas 1 e 2 (PR206/PR207) | `21A2` 20 e 21 | escala própria (× 100/256 não bate) | 🟡 14 % em repouso, mas com o pedal no fundo dão 75–77 % enquanto o PR126 dá 89,5 %; use o PR126 |
| Bateria | `21A2` 15 | × 0,032 + 8 V | ✅ 13,7 V ligado, 12,6 V desligado |
| Correção da riqueza (PR035) | `21A2` 16 | valor bruto, 128 = neutro | ✅ o manual mostra o valor bruto (100–130); fica em 128 no corte de combustível |
| Temperatura da água | `21A2` 13 | × 0,625 − 40 °C | ✅ partida a frio: 20 °C (igual ao ar e ao ambiente); escala confere com o manual (sensor com defeito: −40 / 120 °C = byte 0 / 255) |
| Temperatura do ar | `21A2` 14 | × 0,625 − 40 °C | ✅ partida a frio: 21 °C, igual à água (manual: com o motor frio, ar = água); ~46 °C com o motor quente (o sensor fica no coletor) |
| Borboleta medida (PR017) | `21A3` 18 | × 100/256 % | 🟡 12,1–12,9 % em marcha lenta (manual: 12 %); fica em 0 com o motor parado |
| Injeção ativa (corte na desaceleração) | `21A2` 2, bit 7 | 1 = injetando, 0 = corte | 🟡 vai a 0 ao soltar o pedal acima de ~1.000 rpm |
| Regulação de marcha lenta ativa | `21A2` 2, bit 6 | 1 = ativa | 🟡 1 em marcha lenta, 0 ao acelerar |
| Pé levantado | `21A2` 0, bit 6 (cópia em `21A3` 0) | 1 = pedal solto | 🟡 240 com o pé solto, 128 pisando, mesmo com o motor desligado (corrigido: antes estava em `21A0` 0, que fica sempre 0) |
| Pé no fundo | `21A2` 0, bit 1 | 1 = pedal no fundo | 🟡 131 com o pedal a 89 % nas capturas |
| Marcha lenta desejada (PR041) | `21A2` 17–18 | valor direto (rpm) | ✅ 752: exatamente o valor do manual ("PR041 = 752 r.p.m.") |
| Pedal solto aprendido (PR008) | `21A3` 16 | × 100/256 % | ✅ 14,1 % (manual: 14 %) |
| Cópias da rotação | `21A3` 9–10 e `21A4` 10–11 | valor direto (rpm) | ✅ mesmo valor de `21A2` 7–8 |
| Sonda lambda traseira (PR010) | `21A2` 12 | × 9,76 mV | 🟡 parada em 0,45–0,49 V ligado e desligado: parece entrada sem sonda (carro BR antes do OBDBr-2 costuma ter só a dianteira) |
| Sinal de detonação (PR209) | `21A4` 16 | bruto | 🟡 0 com o motor desligado; sobe com a rotação |
| Velocidade (PR018) | descoberta automática | — | 🔍 o app Android acha o byte sozinho comparando com o GPS (aba Pista) |

As capturas de exemplo (CSV) estão em `capturas/`. A tensão lida pelo próprio adaptador (`ATRV`) marca cerca de 2,2 V a mais do que a real.

## Consumo (app Android)
O consumo é **calculado pelo tempo de injeção** lido da central:
`L/h = (rpm/2 × 4 injetores) × vazão do injetor × (tempo de injeção − tempo morto)`.
Com o corte de injeção ativo, o consumo vai a zero. O km/L usa a velocidade do GPS (aba Pista).
A vazão real do injetor do D4D não é publicada, então o app começa com 110 cc/min e 0,8 ms de tempo morto e se corrige pelo **abastecimento**: em **Painel → Consumo**, zere a viagem com o tanque cheio e, ao completar de novo, digite os litros que entraram. O app ajusta o fator automaticamente.
Medidores disponíveis: consumo (L/h), consumo instantâneo (km/L), média da viagem, combustível gasto e distância.

## Aba Aprender (app Android)
O app vai aprendendo sozinho, sem IA: compara a central com coisas que ele já sabe.

**Ensinar o app (eventos):** com o motor ligado e o carro parado, toque em um item (Ar-condicionado, Ventoinha, Farol, Freio, Vidro térmico, Embreagem), espere a contagem e, no "AGORA", ligue ou desligue aquilo. O app compara os bits e bytes da central 3 s antes e 2–6 s depois e guarda o que mudou junto. Depois de 2 ou mais vezes (em pelo menos 75 % delas) o bit fica "aprendido" e pode ser mostrado no Painel.

Bytes que já mostraram mais de 8 valores diferentes são tratados como valores analógicos e não entram como candidatos (os bits deles mudam sempre que a rotação muda). A **ventoinha** é marcada sem contagem: toque assim que ouvir ela ligar ou desligar.

**Ventoinha × água:** a temperatura da água quando a ventoinha liga (marcada à mão, pelo bit aprendido ou estimada por uma queda da bateria em lenta) é comparada com os 99 °C esperados, para conferir a escala da água.

**Partida a frio:** se o carro ficou parado 3 h ou mais, a primeira leitura compara a água com o ar (os dois devem estar na temperatura ambiente).

**Adaptações:** bytes que ficam fixos durante a viagem mas mudam de um dia para outro (prováveis valores aprendidos pela central) são listados com o histórico dos últimos 30 dias.

**Saúde do motor:** o app guarda a mediana de cada viagem (lenta quente, injeção na lenta, correção da mistura, temperatura em uso, bateria com motor ligado, bateria na partida, tempo para esquentar). Depois de 3 viagens ele avisa no Painel quando algo foge do normal do seu carro, com as causas mais prováveis. Use "Zerar o normal" depois de um conserto. O modo Demo não ensina nada ao app.

## Mapas de ponto e de injeção (app Android, aba Gráfico)
Tabela no formato dos editores de calibração: rotação nas linhas (500, 650, 750, 900, 1150 … 6400, crescendo para baixo) e pressão do coletor nas colunas (200 … 1000 mbar). Cada célula mostra a média do avanço (ou do tempo de injeção) que a central está usando de verdade naquela faixa, com 2 casas e cores suaves (verde-água = pouco, salmão/vermelho = muito). Traços vermelhos nos cabeçalhos e a célula vermelha mostram onde o motor está agora. Células sem leitura, mas com leituras dos dois lados, aparecem estimadas em itálico e mais claras.

É **só leitura**: o mapa é montado com o que a central faz enquanto o carro roda. O app não grava nada na central (remap/reprogramação não é feito: o adaptador clone por Bluetooth não regrava a SIM 32 com segurança e mexer no ponto pode causar detonação).

## Visual e modo diurno/noturno (app Android)
Visual de ferramenta de injeção: tudo reto, Painel em blocos pintados pela escala de calor do próprio valor (azul baixo → vermelho alto), barra superior com status e menu ⋮ (Conectar, Demo, Pausar, Personalizar painel, Consumo, Conectar sozinho, Modo diurno/noturno). Modos: **Automático** (segue o modo escuro do celular), **Diurno** (branco) e **Noturno** (preto). A troca não derruba a conexão com o carro.

## Velocidade, marchas e lambda (app Android)
- **Velocidade da central**: `21A3` byte 11 × 1 (km/h), achada comparando com o GPS. Na aba Pista ela é o número grande (atualiza a cada ~0,3 s, sem o atraso do GPS); o GPS aparece embaixo para comparar. O velocímetro do carro marca a mais de fábrica: o botão **Igualar ao painel do carro** ajusta só a exibição (consumo e km usam a velocidade real).
- **Marchas** pelas relações de fábrica do câmbio do Clio 1.0 16V Hi-Power: 1ª 4,09 · 2ª 2,24 · 3ª 1,39 · 4ª 1,03 · 5ª 0,79, diferencial 4,36 (conferidas com os dados do carro, erro até ~3 %). O app só ajusta sozinho a escala do pneu.
- **Lambda (bloco da sonda)**: λ estimado pela média de 3 s da sonda de banda estreita (confiável só perto de 1,00, de ~0,94 a ~1,06), AFR para a gasolina C E30, com 30 % de etanol desde 01/08/2025 (12,9:1 no ideal), LEDs de 0,90 a 1,10 (vermelho rica, verde ideal 0,97–1,03, azul pobre) e etiqueta IDEAL / RICA / POBRE / CORTE / MOTOR FRIO.

## Conexão automática (app Android)
Com a opção **Conectar automaticamente** marcada (padrão), o app conecta sozinho ao abrir, procurando o último adaptador usado. Se o carro estiver desligado, tenta de novo a cada ~10 s; se a conexão cair, fica tentando até o carro voltar. Toque em **Desconectar** para parar as tentativas. Na primeira vez é preciso tocar em **Conectar** para liberar a permissão de Bluetooth.

## Mistura e sonda lambda (app Android)
A sonda original é **de banda estreita**: indica só se a mistura está rica (~0,8–0,9 V) ou pobre (~0,1–0,2 V) em relação ao ideal, e não a relação ar/combustível exata. Por isso o app mostra:
- **Sonda lambda (estado)**: "Oscilando ✓", "Rica", "Pobre", "Parada ⚠" ou "Motor frio", olhando os últimos 8 s e ignorando os cortes de injeção (em que a sonda cai naturalmente para ~0,05–0,1 V);
- **Indicador no bloco da sonda (Painel)**: λ estimado (média de 3 s), AFR, LEDs de λ 0,90 a 1,10 (vermelho rica, verde ideal, azul pobre) e etiqueta IDEAL / RICA / POBRE / ENRIQUECENDO / MALHA ABERTA / CORTE, com a correção média de 10 s ao lado. Com o motor quente é normal a sonda alternar entre rica e pobre várias vezes por segundo; problema é ficar parada num lado ou a correção passar de ±10 %;
- **Mistura**: média de 10 s da correção da riqueza (PR035, com 128 = neutro), em %. Positivo quer dizer que a central está adicionando combustível (o motor tende a ficar pobre). Até ±10 % aparece "OK", de 10 a 20 % "tendência", e acima de 20 % um alerta.

## Códigos de falha
Os dois apps mostram, para cada código OBD (P0xxx/U0xxx), o **código Renault (DF)** e a descrição do quadro de falhas oficial da SIM32 D4 Vdiag 04 (manual 17B). São 50 códigos. Por exemplo, P0627 aparece como "DF008 – circuito de comando do relé da bomba de combustível".

## Observações
- O app só **lê** dados e códigos de falha. Ele não mexe em imobilizador nem em programação da central.
- A conversão dos bytes é engenharia reversa a partir de medições próprias. Os itens marcados 🟡 ainda precisam ser confirmados.
