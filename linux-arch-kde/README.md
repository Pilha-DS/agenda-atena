# Agenda para Linux (KDE Plasma 6)

App de calendário desktop em **Compose Desktop** (Kotlin/JVM) com banco SQLite local e sincronização opcional com o **Atena Hub**. Inclui um widget de painel do **KDE Plasma 6**: um cartão compacto com a hora em cima e a data embaixo, igual ao layout de referência, que abre e recolhe a janela do app.

> Esta pasta faz parte do monorepo **Atena**. Para a visão geral e os outros projetos, veja o [README principal](../../README.md). O app Android é um fork do Fossify Calendar e vive em [`agenda/android`](../android).

## Requisitos

- JDK 21
- Linux com ambiente gráfico (X11 ou Wayland)
- Para o widget: KDE Plasma 6 (`kpackagetool6`, `qmllint` do Qt 6)

O Gradle Wrapper já vem incluído; não é preciso instalar o Gradle.

## Rodar

```bash
./gradlew :app:run
```

## Testes

```bash
./gradlew test
```

## Empacotar

```bash
# Distribuição com JRE embutido
./gradlew :app:createDistributable
# saída: app/build/compose/binaries/main/app/agenda/

# AppImage portátil
./gradlew :app:packageAppImage
# saída: app/build/compose/binaries/main/app/
```

O formato principal é **AppImage** (funciona em Arch/KDE sem os empacotadores deb/rpm).

## Instalar como widget do KDE Plasma

```bash
./scripts/install.sh                     # build + instala app, lançador, helpers, plasmoid e script do KWin
./scripts/install.sh --no-notify-send    # idem, sem o shim do notify-send
./scripts/install.sh uninstall           # remove tudo que foi instalado
```

Não rode com `sudo`: o script instala em `~/.local` do seu usuário e recusa
execução como root (com `sudo`, o `$HOME` vira `/root` e o plasmashell nunca
encontra o widget).

O que é instalado:

| Caminho | Conteúdo |
| --- | --- |
| `~/.local/opt/agenda` | app image com JRE embutido |
| `~/.local/bin/agenda-toggle` | helper para mostrar/esconder a janela e ler o status |
| `~/.local/bin/agenda-toast` | mostra um toast de dentro de qualquer programa (veja [Notificações](#notificações)) |
| `~/.local/bin/notify-send` | shim: `notify-send` de qualquer script vira toast (`--no-notify-send` não instala) |
| `~/.local/share/applications/agenda.desktop` | entrada no menu de aplicativos |
| `~/.local/share/icons/hicolor/256x256/apps/agenda.png` | ícone |
| `~/.local/share/plasma/plasmoids/org.agenda.widget` | widget do painel |
| `~/.local/share/kwin/scripts/agenda-widget` | janela fora da barra de tarefas, do paginador e do Ctrl+Tab |

Depois de instalar, adicione o widget: botão direito no painel → **Adicionar widgets…** → **Agenda**. Se ele não aparecer na lista:

```bash
systemctl --user restart plasma-plasmashell
```

### Atalho global

A entrada `.desktop` declara `X-KDE-Shortcuts=Meta+C`, então o **Super+C** mostra/esconde a Agenda de qualquer lugar, mesmo com o autostart já a deixando rodando escondida. O atalho é registrado pelo KGlobalAccel e aparece em **Configurações do sistema → Atalhos → Aplicativos → Agenda**, onde pode ser trocado. Se não responder logo após uma reinstalação:

```bash
kbuildsycoca6 --noincremental
```

### A janela

A janela não usa a moldura do sistema: não há barra de título, botão de minimizar ou de fechar — ela é um popup de painel, não uma janela para gerenciar. Em troca:

- **Mover**: arraste pelo cabeçalho do calendário (a linha do mês, ao lado dos botões `↻ ‹ Hoje ›`). O resto da janela é clicável e não arrasta.
- **Fechar**: `Esc` esconde (o processo continua quente) e clicar fora também, se *Ajustes → Janela → Fechar ao clicar fora* estiver ligado. `Alt+F4` encerra o app de verdade.
- **Cantos**: a janela é transparente e desenha os próprios cantos arredondados, então o papel de parede aparece nas pontas.
- **Prévia do dia**: parar o ponteiro sobre um dia do calendário por **2 s** abre um cartão com o nome do dia e os eventos daquele dia (horário e título, até 5 e depois `+ N eventos`); sem eventos, *Nada neste dia*. Sair do dia fecha o cartão; clicar continua selecionando o dia, como antes.
- **Novo evento**: a pílula `+ Novo evento` fica flutuando no canto inferior esquerdo da lista do dia, com sombra, então o botão está sempre ao alcance sem tirar uma linha dos eventos. A lista reserva um respiro embaixo para o último evento não ficar atrás dele.

As cores vêm de `~/.config/kdeglobals` (`Colors:Window`, `Colors:Button`, `Colors:Selection`, `General/AccentColor`, `Colors:*/ForegroundNegative`). O arquivo é relido a cada segundo enquanto o app está aberto, então **trocar o esquema de cores nas Configurações do sistema aplica na hora**, sem reiniciar o app — que normalmente fica rodando desde o login.

### O widget

- **Representação compacta** (no painel): a hora (`hh:mm`) na primeira linha e a data (`dd/MM/yy`) na segunda, direto sobre o painel — sem fundo próprio, só um tom de destaque ao passar o mouse, para o widget não ficar mais escuro que a barra (que é translúcida). Clicar mostra/esconde a janela, posicionada logo abaixo do ícone.
- **Comportamento de popup**: clicar fora da janela a esconde (o app continua rodando, pronto para reabrir). Em X11 a janela só se fecha quando o ponteiro está fora dela, sem clique ou digitação recente, e o foco continua perdido depois de um instante — perder o foco com o mouse ainda sobre a janela (o compositor trocando de janela, uma notificação) não fecha nada. No Wayland (o app roda via XWayland) a posição do ponteiro não é confiável, então a decisão fica só com o foco e com a carência de entrada. Enquanto o editor de evento ou os ajustes estiverem abertos ela não se fecha sozinha, para não perder o que foi digitado. **Ajustes → Janela** tem a opção *Fechar ao clicar fora*, e `Esc` fecha a janela (ou o diálogo aberto). `AGENDA_KEEP_OPEN=1` desliga esse fechamento automático (útil para depuração).
- **Representação completa** (quando solto na área de trabalho): data por extenso, eventos de hoje com horário e botões para abrir o app ou sincronizar.
- **Tooltip**: quantidade de eventos de hoje e o próximo evento.
- A hora é atualizada pelo próprio widget; os eventos vêm do JSON publicado pelo app (`agenda.status.json`), então o widget mostra dados mesmo antes da primeira janela abrir (lista vazia).

O helper `agenda-toggle` aceita:

```bash
agenda-toggle                     # mostra/esconde a janela (ou inicia o app)
agenda-toggle anchor X Y W H      # idem, gravando a posição do ícone no painel
agenda-toggle sync                # pede uma sincronização imediata ao app aberto
agenda-toggle status              # imprime o JSON de status lido pelo widget
agenda-toggle prewarm             # sobe o app escondido, sem abrir janela
```

O ícone do painel chama `prewarm` quando o Plasma carrega: o processo já está
quente e o primeiro clique só mostra a janela (~50 ms), em vez de pagar o start
do JVM/Compose (~2 s). O instalador faz o mesmo ao terminar.

## IA pelo Vicinae

O **Conversar com IA** do [Vicinae](../../search/README.md) tem ferramentas de
agenda que editam o banco do app: listar e ler eventos, criar, editar e apagar.
A janela recarrega ao abrir, então o evento criado na conversa aparece assim que
ela é aberta, e a sincronização leva o evento para os outros dispositivos.

| Ferramenta | O que faz | Aprovação |
| --- | --- | --- |
| `agenda_search` | lista os eventos de um intervalo (com busca por texto) | automática |
| `agenda_read` | lê um evento pelo id | automática |
| `agenda_create` | cria um evento | pedida no chat |
| `agenda_update` | muda título, descrição, local, data ou o dia inteiro | pedida no chat |
| `agenda_delete` | apaga o evento (a exclusão também vai para o hub) | pedida no chat |

O caminho do banco fica em **Vicinae → Ajustes → IA → Agenda** e por padrão é
`~/.local/share/agenda/agenda.db`. As datas que o modelo manda são ISO-8601 no
horário local (`2026-11-14`, `2026-11-14T09:30`); uma data sem hora cria um
evento de dia inteiro, e num evento de vários dias o `end` é o último dia,
inclusive.

## Configuração

| Nome | Padrão | Para que serve |
| --- | --- | --- |
| `AGENDA_BIN` | `~/.local/opt/agenda/bin/agenda` | Binário que o `agenda-toggle` executa; útil para rodar uma build local |
| `AGENDA_KEEP_OPEN` | — | Quando definida (`=1`), a janela nunca se fecha sozinha |
| `AGENDA_START_HIDDEN` | — | Quando definida (`=1`, ou `--hidden`), sobe sem janela: processo quente para o primeiro clique ser imediato |
| `AGENDA_TIMING` | — | Quando definida (`=1`), imprime os marcos do start (ms desde o início da JVM) no stderr |
| `XDG_DATA_HOME` | `~/.local/share` | Onde fica `agenda/agenda.db` (SQLite, WAL) |
| `XDG_CONFIG_HOME` | `~/.config` | Onde ficam `agenda/config.json`, `agenda/notify.json`, `agenda/window.json`, `agenda/holidays.json` e o `ipc-dir` publicado pelo app |
| `XDG_CACHE_HOME` | `~/.cache` | Diretório de runtime alternativo quando não há `XDG_RUNTIME_DIR` |
| `XDG_RUNTIME_DIR` | — | Arquivos de IPC (`agenda.toggle`, `agenda.sync`, `agenda.status.json`, `agenda.anchor`) |

A sincronização é opcional e configurada dentro do app, em **Ajustes → Sincronização**:

| Campo | Exemplo | Observação |
| --- | --- | --- |
| URL do servidor | `http://192.168.0.10:8080` | Endereço do Atena Hub |
| Token | `seu-token` | O hub imprime o token no log ao subir |
| Nome deste computador | `desktop` | Só para identificar o dispositivo no hub |

As credenciais ficam em `~/.config/agenda/config.json` (texto simples, permissão do usuário) — não versione esse arquivo.

Os **feriados** têm seção própria, em **Ajustes → Feriados**: a busca automática (desligada por padrão, persistida em `~/.config/agenda/holidays.json`) baixa os feriados nacionais do ano na BrasilAPI na primeira abertura de cada mês e substitui só os baixados; os criados à mão pelo botão **Adicionar feriado** ficam. A tabela `holidays` é separada da de eventos e não é sincronizada com o hub.

## Sincronização

O app é **local-first**: sem servidor configurado, tudo funciona e fica no SQLite local. Com o hub configurado, o `AgendaSyncEngine` envia eventos locais e puxa os remotos em `POST /api/v1/tools/agenda/sync`, usando:

- conflito por **last-write-wins** no `updatedTime` do evento;
- exclusões como **tombstones duráveis**: a exclusão não é enviada uma vez e esquecida, ela continua viajando em todo snapshot que o dispositivo publica (serve para o outro lado que estava offline e ainda não sabia da exclusão);
- cursor próprio da Agenda (`agenda_sync_seq` no servidor), separado do cursor das notas.

**Eventos repetidos** viajam como um único evento, com os mesmos campos do Fossify Calendar: `repeatInterval` (segundos), `repeatRule` (máscara dos dias da semana ou a regra mensal/anual), `repeatLimit` e `exceptions` (`YYYYMMdd` pulados). O desktop guarda a série como uma linha só e expande as ocorrências ao consultar um intervalo — por isso a lista do dia, o grid, o widget e os lembretes mostram cada ocorrência, e editar ou apagar age sobre a série inteira. As **tarefas** do celular também viajam: chegam como eventos (o desktop não tem marcação de concluída). **Feriados** não viajam, porque cada aparelho monta os seus pela região.

No campo de URL vale o endereço do servidor (`http://192.168.15.22:18765`, `sync.exemplo.com`). Um endpoint colado da documentação (`…/api/v1/tools/agenda/sync`, `…/v1/setup`) é aceito: o app corta no primeiro trecho de API e usa só a raiz.

Servidor sem a rota de timers (hub antigo) responde 404 nesse stream: os **eventos continuam sincronizando** e o erro não é mostrado como falha de sync; basta atualizar o servidor para os timers voltarem a viajar.

O formato dos DTOs e as regras de conflito estão em [`server/README.md`](../../server/README.md).

## Assuntos rápidos

Countdowns curtos ("ir ao mercado em 20 minutos"), como o timer do relógio do celular, na aba **Assuntos** do rodapé. O campo de tempo aceita `25`, `25min`, `1h`, `1h30`, `1:30`, `2 horas` — de 1 minuto a 24 horas — e o que fica guardado é o **instante de término**, não um contador: reiniciar o app ou a máquina não atrasa o countdown.

- Ao zerar, um **toast** no canto superior direito da tela (uns 2 s) e o **som de alarme do sistema** avisam; a checagem é uma thread de 1 s dentro do processo quente (`QuickTimerService`).
- Um timer vencido há mais de 10 minutos é marcado como concluído **em silêncio** (chegou do hub com o app fechado, ou a máquina estava desligada).
- Cada aparelho toca uma vez: o `notified` é local e não viaja no sync.
- Editar o término reagenda o alarme; editar só o nome não toca de novo.

Os timers sincronizam em `POST /api/v1/tools/agenda/timers/sync`, com **cursor próprio** (`timerCursor` no `config.json`, `agenda_timers_sync_seq` no servidor) e as mesmas regras dos eventos: last-write-wins no `updatedTime` e tombstones para exclusão.

## Notificações

Com o app rodando — inclusive escondido, como o widget e o autostart o deixam —, uma thread do próprio processo (`NotificationService`) olha o dia a cada 30 s e avisa:

- **Resumo de manhã**, no horário configurado (padrão `07:00`), com a lista dos eventos do dia;
- **Antes de cada evento**, `N` minutos antes (padrão `10`), com horário, local e a primeira linha da descrição.

Os dois são configurados em **Ajustes → Notificações**. Antes do resumo, o app sincroniza quando o hub está configurado, então um evento criado no celular entra no resumo do desktop.

O aviso é um **toast do próprio app**, não a notificação do Plasma: um cartão sem moldura no canto superior direito da tela que some sozinho em ~2 s. O título fica numa faixa mais escura que o corpo do cartão, para o cabeçalho se destacar do conteúdo. Uma **barra fina na base do cartão encolhe da esquerda para a direita** durante esses 2 s: é o próprio countdown do toast, e quando ela chega ao fim o cartão sai. Ela é desenhada pelo tempo **restante** (`toastProgressFromRemaining`, atualizada a cada 50 ms), não por frame de animação, então o cartão nunca fica além do tempo por causa de um frame perdido. **Com o ponteiro sobre o cartão o tempo congela**: a barra para e o toast não sai; quando o ponteiro sai, ela retoma de onde parou (`advanceRemaining`). Chegar com o ponteiro já no fim do fade traz o cartão de volta com mais 1,5 s. O ponteiro é verificado pelo próprio Compose (`hoverable` no cartão), não pela posição global da tela (`MouseInfo`): numa sessão Wayland o `MouseInfo` para de atualizar quando o ponteiro sai para uma janela Wayland nativa e o cartão ficaria "com o ponteiro em cima" para sempre, congelado. Ele é uma janela separada (`AgendaToasts`), criada uma vez e apenas escondida — por isso aparece igualmente com a janela do app fechada, como o autostart a deixa — e **não é focável**, então aparecer não rouba o foco da agenda (que se esconderia achando que o usuário clicou fora). O título sai na cor de destaque nos avisos urgentes, que são os do fim de um assunto rápido; nesses a barra também usa a cor de destaque e toca o som de alarme do tema (`AlarmSound`, via `canberra-gtk-play`, `paplay`, `pw-play` ou `ffplay`, com o beep do toolkit como último recurso).

Sem ambiente gráfico não existe onde desenhar o toast, e aí o app cai para `notify-send`/`gdbus` no `org.freedesktop.Notifications` — nenhum dos dois é dependência obrigatória: sem eles o app continua funcionando, só não avisa. Com o servidor instalado, esse caminho devolve a notificação para ele, que também não tem tela: o aviso fica só no histórico. O que já foi mostrado fica em `~/.config/agenda/notify.json` (`lastDigestDay` e `sent`), o que evita repetir o resumo do dia ou o aviso de um evento.

O `install.sh` também registra `~/.config/autostart/agenda.desktop`, que executa `agenda-toggle prewarm` no login: o app sobe **sem janela**, só para o processo (e as notificações) já estarem de pé. Remova esse arquivo para não iniciar junto com a sessão.

### Toasts de fora do app

Qualquer programa da sessão pode usar o mesmo cartão em vez da notificação do Plasma:

```bash
agenda-toast "Build pronto" "compilou em 12s"
agenda-toast --urgent "Tempo esgotado" "Ir ao mercado"
```

O helper só escreve um arquivo em `$XDG_RUNTIME_DIR/agenda/toasts/` (o diretório que o app publica em `~/.config/agenda/ipc-dir`) e retorna na hora: a thread de IPC do app — a mesma do widget — esvazia o spool e mostra o toast. Se o app estiver fechado, o helper o sobe escondido (`agenda-toggle prewarm`) para o toast não se perder; um pedido com mais de **5 minutos** é descartado em vez de aparecer fora de hora (o app estava desligado, o aviso já passou), e os arquivos são removidos ao serem lidos — o spool nunca cresce.

O `install.sh` também instala um **shim de `notify-send`** em `~/.local/bin`, que vem antes de `/usr/bin` no `PATH`: scripts que chamam `notify-send "Título" "Corpo"` (ou `-u critical`, `-a`, `-i`, `-t`) passam a mostrar o toast. Ele acha o `agenda-toast` pelo `PATH` e, se não achar, por `~/.local/bin` direto — então funciona também em processos que não herdam esse diretório.

Atenção ao `PATH` da sessão gráfica: um terminal tem `~/.local/bin`, mas o `plasmashell` sobe pelo `systemd --user` sem ele — e aí os plasmoids e os apps abertos pelo menu nunca encontram o shim. O `scripts/install-kde-arch.sh` do monorepo cria um drop-in do `plasma-plasmashell.service` com `PATH=$HOME/.local/bin:…` (o `environment.d` não aplica `PATH`); depois dele, reinicie o shell com `systemctl --user restart plasma-plasmashell`. O `install.sh` do Agenda avisa quando esse diretório não está no `PATH` da sessão.

Ele é conservador de propósito — não substitui o `notify-send` de verdade:

- opções com semântica que o toast não tem (`--wait`, `--action`, `--print-id`, `--replace-id`, `--hint`, `--server-info`) vão inteiras para o binário real;
- sem o Agenda instalado, quem atende a chamada é o binário real;
- se o toast não puder ser enfileirado, a chamada cai no binário real — nenhuma notificação se perde.

Para voltar atrás sem desinstalar nada: `./scripts/install.sh --no-notify-send` (remove o shim e mantém o app). O `uninstall` remove o shim junto.

O shim não alcança apps que falam com `org.freedesktop.Notifications` direto — Electron/Cursor, Chromium/Logseq, o @Search — porque quem recebe a chamada é o `plasmashell`, não um binário do `PATH`. Para esses existe o servidor abaixo.

### Servidor de notificações da sessão

Com o servidor instalado, **toda** notificação da sessão passa a usar esse mesmo cartão, inclusive a de apps que nunca chamam `notify-send`:

```bash
atena-notify status                  # quem atende a interface e o estado do Não Perturbe
atena-notify send "Título" "Corpo"   # teste rápido pelo caminho de verdade
```

O `atena-notifyd` responde em `org.freedesktop.Notifications` — o nome que o `plasmashell` também quer. O nome é **enfileirado, nunca roubado**: enquanto o shell roda ele continua atendendo, e no instante em que o shell solta o nome a fila entrega ao daemon. Por isso o `install.sh` reinicia o `plasmashell` uma vez, depois de subir o serviço. No sentido contrário, se o daemon morrer, o barramento devolve o nome ao `plasmashell` (que fica na fila) — as notificações voltam a funcionar no estilo antigo até ele voltar. O serviço é `systemd --user` (`~/.config/systemd/user/atena-notify.service`), com `Before=plasma-plasmashell.service` e `Restart=always`.

O que é mantido em relação ao serviço do Plasma:

| Recurso | Como funciona |
| --- | --- |
| **Botões de ação** | até 3 ações do cliente viram botões no cartão; o clique devolve `ActionInvoked(id, chave)` na interface, então "Open Cursor"/"View" funciona. `GetCapabilities` anuncia `actions`. |
| **Não Perturbe** | `atena-notify dnd on\|off\|toggle` ou **Ajustes → Notificações**. Nada aparece, mas tudo continua no histórico. Vale para o app, para os scripts e para os outros programas. |
| **Histórico** | uma linha JSON por notificação em `~/.local/share/atena-notify/history.jsonl` (últimas 500). `atena-notify history [N]` e `atena-notify clear`. |
| **Fechar / substituir** | `CloseNotification` remove o cartão e emite `NotificationClosed(3)`; `replaces_id` fecha o anterior em vez de empilhar. |
| **Tempo de vida** | o `expire_timeout` do cliente, limitado a 30 s; sem valor, 4 s (9 s quando há botões). O cartão desenha o próprio countdown e o servidor emite `NotificationClosed(1)` no fim. |

O contrato com o app é por arquivos, como o resto do IPC: o servidor escreve `notify/<id>.json` em `$XDG_RUNTIME_DIR/agenda/`, o app desenha e devolve `notify-out/<id>.<ação>` (ou `<id>.__closed`) com `expired`/`dismissed`. Sem o app rodando o servidor chama `agenda-toggle prewarm` e guarda a notificação até ele subir; passados 5 minutos o pedido é descartado, como no spool de scripts.

Requisitos: `python3` com `dbus` e `gi` (pacotes `python-dbus` e `python-gobject`). Faltando qualquer um, o `install.sh` avisa e mantém o servidor do Plasma (e o shim).

Para voltar ao comportamento antigo sem desinstalar: `./scripts/install.sh --no-notify-server` (para o serviço, devolve o nome ao Plasma e reinstall o shim). Só parar o serviço com `systemctl --user stop atena-notify` devolve o nome na hora, mas o `Restart=always` o sobe de novo. O `uninstall` remove o serviço, o daemon e o CLI, e mantém o histórico e o flag do Não Perturbe em `~/.local/share`/`~/.config`.

## Estrutura

```
linux/
├── app/src/main/kotlin/com/openappslabs/agenda/
│   ├── data/       # modelo, SQLite e cliente de sincronização
│   ├── platform/   # XDG, IPC, status do widget e posicionamento da janela
│   └── ui/         # Compose Desktop (tema KDE, mês, eventos, formulários)
├── app/src/test/   # testes de domínio, sync e posicionamento
├── kde/agenda-widget/  # plasmoid: metadata.json + contents/ui/main.qml
├── notifyd/        # atena-notifyd (servidor D-Bus) e atena-notify (dnd/histórico)
└── scripts/        # install.sh, agenda-toggle, agenda-toast e o shim do notify-send
```

## Problemas comuns

- **Widget não aparece em “Adicionar widgets…”**: rode `./scripts/install.sh` **sem sudo** (usa `kpackagetool6`) e reinicie o `plasma-plasmashell`. Sob `sudo`, o widget é instalado em `/root/.local` e fica invisível para a sua sessão.
- **Widget mostra “error loading”**: rode `qmllint` no `main.qml`; um tipo de Plasma 5 (`PlasmaCore.IconItem`) no QML quebra o carregamento no Plasma 6.
- **Mês e dia da semana em inglês** (`Thu, 26 de Nov`): o runtime embutido foi gerado sem o módulo `jdk.localedata`, e aí `Locale.forLanguageTag("pt-BR")` cai no inglês. Ele está na lista de `modules()` em `app/build.gradle.kts`; reinstale (`./scripts/install.sh`) e confira com `grep -o jdk.localedata ~/.local/opt/agenda/lib/runtime/release`.
- **Clicar não abre nada**: rode `~/.local/bin/agenda-toggle status` e `pgrep -a agenda`. Se houver uma instância antiga de outra sessão (teste, outro `HOME`), mate com `pkill -x agenda`: ela segura o lock de instância única e o helper só toca o arquivo de toggle que *ela* observa. O helper só considera “rodando” um processo que use o mesmo diretório de IPC.
- **Segunda janela não abre**: é intencional. O app é single-instance; a segunda execução vira um pedido de mostrar/esconder.
- **Primeiro clique não abre**: era a corrida com o boot. O widget pré-aquece o app no carregamento do Plasma; se o clique chegasse durante esses ~2 s, o processo existia mas ainda não escutava, e o pedido era descartado. O app agora lê o timestamp do `agenda.toggle` antes de subir e abre quando a janela fica pronta. Sair de vez pelo `Alt+F4` também libera o lock na hora (o teardown do Skiko pode travar e o processo antigo engoliria o clique seguinte).
- **Demora para abrir no primeiro clique**: o start do JVM/Compose leva ~2 s, então o app é mantido quente escondido. Rode `agenda-toggle prewarm` (o widget faz isso quando o Plasma carrega) e confira com `pgrep -a agenda` se o processo já está de pé. Para medir o start, `AGENDA_TIMING=1 ~/.local/opt/agenda/bin/agenda` imprime cada etapa em ms no stderr.
- **A janela aparece no Ctrl+Tab/Alt+Tab e na barra de tarefas**: o script do KWin (`~/.local/share/kwin/scripts/agenda-widget`) marca a janela com `skipTaskbar`, `skipPager` e `skipSwitcher`. Ele é habilitado pelo instalador em **Configurações do sistema → Scripts do KWin** (`agenda-widgetEnabled=true` no `kwinrc`). Se a janela voltar a aparecer depois de atualizar o projeto, saia e entre na sessão: o KWin só relê o JS de um script que já estava carregado ao iniciar o compositor.
- **Sincronização falha com token recusado**: regerar o token no hub e salvar de novo em **Ajustes → Sincronização**.
- **Sincronização falha com HTTP 404**: quase sempre é a URL com um endpoint colado (`…/api/v1/tools/agenda/sync`) ou um servidor antigo. A partir desta versão o endpoint colado é cortado sozinho; se ainda aparecer, rode `curl -s -o /dev/null -w '%{http_code}\n' -X POST <servidor>/api/v1/tools/agenda/sync` e compare com `…/timers/sync` — `404` só no de timers significa servidor sem essa rota (os eventos seguem sincronizando; atualize o servidor para os timers voltarem).
- **Nenhum aviso aparece**: o toast é uma janela do próprio app e não depende de `notify-send`. Procure `agenda: toast failed` no stderr do app (ele cai para `notify-send`/`gdbus` nesse caso) e, se nem isso funcionar, confira se o servidor de notificações responde com `gdbus call --session --dest org.freedesktop.Notifications --object-path /org/freedesktop/Notifications --method org.freedesktop.Notifications.GetServerInformation`. Sem aviso, o próximo ciclo tenta de novo (nada é marcado como enviado). Lembre também de desligar o modo Não Perturbe do Plasma — ele silencia o som do alarme.
- **Toast some rápido demais / não dá tempo de ler**: são 2 s por decisão de projeto; o resumo do dia também passa por ele, então a lista longa aparece cortada em duas linhas. Para ver de novo, abra a janela do app.
- **Ainda aparecem notificações do Plasma**: podem ser as de apps que falam direto com `org.freedesktop.Notifications` (Cursor, apps GTK, KDE Connect, serviços do Plasma) — veja o limite em [Toasts de fora do app](#toasts-de-fora-do-app). Mas se aparecer o nome do app como `notify-send` (por exemplo, um widget ou um atalho do menu chamando `notify-send`), o shim foi pulado: `~/.local/bin` não está no `PATH` da sessão gráfica. Confira com `systemctl --user show-environment | grep ^PATH=` e rode `scripts/install-kde-arch.sh` + `systemctl --user restart plasma-plasmashell`.
- **`agenda-toast` não mostra nada**: ele precisa do app instalado (`~/.local/opt/agenda/bin/agenda`); sem ele, sai com código 1 em vez de fingir que mostrou. Com o app instalado, confira o log do processo em `$XDG_RUNTIME_DIR/agenda/agenda.log` e se o diretório publicado em `~/.config/agenda/ipc-dir` existe (é onde o spool é escrito).

## Licença

GPL-3.0-or-later. Veja [LICENSE](LICENSE) e os créditos no [README principal](../../README.md).
