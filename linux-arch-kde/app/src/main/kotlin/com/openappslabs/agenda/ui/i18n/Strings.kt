/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * Agenda is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with Agenda.
 * If not, see <https://www.gnu.org/licenses/>.
 */

package com.openappslabs.agenda.ui.i18n

/**
 * Text shown to the user. Kept in one place so a translation never has to hunt
 * for string literals inside the UI. Today: pt-BR only.
 */
object Strings {
    const val appName = "Agenda"
    const val today = "Hoje"
    const val previousPeriod = "Período anterior"
    const val nextPeriod = "Próximo período"

    const val days = "Dias"
    const val months = "Meses"
    const val years = "Anos"

    const val newEvent = "Novo evento"
    const val noEvents = "Nada neste dia"
    const val noEventsHint = "Use “Novo evento” para agendar."
    const val allDay = "Dia inteiro"

    const val repeat = "Repetir"
    const val repeatNever = "Não repete"
    const val repeatDaily = "Diariamente"
    const val repeatWeekly = "Semanalmente"
    const val repeatMonthly = "Mensalmente"
    const val repeatYearly = "Anualmente"
    const val repeatHint = "Editar ou apagar vale para a série inteira."

    const val title = "Título"
    const val titleHint = "Almoço com a equipe"
    const val date = "Data"
    const val dateHint = "dd/mm/aaaa"
    const val start = "Início"
    const val end = "Fim"
    const val timeHint = "hh:mm"
    const val location = "Local"
    const val locationHint = "Opcional"
    const val description = "Descrição"
    const val descriptionHint = "Opcional"

    const val save = "Salvar"
    const val cancel = "Cancelar"
    const val delete = "Excluir"
    const val close = "Fechar"

    const val editEvent = "Editar evento"

    const val sync = "Sincronizar"
    const val syncing = "Sincronizando…"
    const val syncNow = "Sincronizar agora"
    const val settings = "Ajustes"
    const val settingsTitle = "Ajustes"
    const val windowSection = "Janela"
    const val closeOnClickOutside = "Fechar ao clicar fora"
    const val closeOnClickOutsideHint = "Desligado, a janela só fecha com Esc ou no X."
    const val syncTitle = "Sincronização"
    const val syncHint = "Sincroniza pelo Atena Sync local automaticamente. " +
        "Sem digitar URL ou token; o hub fica só como fallback no daemon."
    const val serverUrl = "URL do Atena Sync"
    const val serverUrlHint = "http://127.0.0.1:18765"
    const val token = "Token"
    const val tokenHint = "Token do Atena Sync (GET /v1/setup)"
    const val useLocalDaemon = "Usar Atena Sync local"
    const val manualSetup = "Configuração manual"
    const val migrateToLocal = "Migrar URL do hub para o Atena Sync"
    const val hubFallback = "Hub fallback (via daemon)"
    const val hubUrl = "URL do hub"
    const val hubToken = "Token do hub"
    const val saveHub = "Salvar hub no daemon"
    const val streamSection = "Métodos diretos (Protocolo Atena v1)"
    const val streamHint = "Escolha qualquer combinação. Cada método sincroniza eventos e " +
        "timers rápidos como snapshots completos; o banco do app continua sendo a fonte da verdade."
    const val streamEmbedded = "Embutido (este computador, pares na rede local)"
    const val streamService = "Serviço (daemon Atena Sync)"
    const val streamHub = "Hub (direto, funciona entre redes)"
    const val streamEmbeddedToken = "Segredo de pareamento (embutido)"
    const val streamHubUrl = "URL do Hub (método direto)"
    const val streamHubToken = "Token do Hub (método direto)"
    const val saveStreams = "Salvar métodos"
    const val streamsSaved = "Métodos diretos salvos."
    const val streamNoMethods = "Ative pelo menos um método direto."
    const val streamServiceMissing = "Configure a URL e o token do servidor para usar o método de serviço."
    const val streamErrorHub = "Informe a URL do Hub."
    const val streamLane = "Rota do stream: "
    const val streamLaneBlocked = "Sem rota de stream: "
    const val localMissing = "Atena Sync não responde em 127.0.0.1:18765"
    const val hubSaved = "Hub salvo no Atena Sync"
    const val migrated = "Migrado para o Atena Sync"
    const val deviceName = "Nome deste computador"
    const val connect = "Conectar"
    const val disconnect = "Desconectar"
    const val testConnection = "Testar conexão"
    const val testing = "Testando…"
    const val testOk = "Conexão OK"
    const val neverSynced = "Nunca sincronizou"
    const val notConfigured = "Sem sincronização"
    const val offline = "Sem conexão com o hub"
    const val syncError = "Falha na sincronização"
    const val unauthorized = "Token recusado pelo hub"

    const val errorTitle = "Dê um título ao evento."
    const val errorDate = "Data inválida. Use dd/mm/aaaa."
    const val errorTime = "Horário inválido. Use hh:mm."
    const val errorEndBeforeStart = "O fim precisa ser depois do início."
    const val errorServerUrl = "Informe a URL do servidor."
    const val errorToken = "Informe o token."

    const val notifySection = "Notificações"
    const val notifyHint = "Funcionam com a janela fechada, enquanto o Agenda estiver " +
        "rodando em segundo plano (ele inicia junto com a sessão)."
    const val notifyEnabled = "Notificar sobre os eventos do dia"
    const val notifyDigest = "Resumo de manhã"
    const val notifyDigestAt = "Horário do resumo"
    const val notifyDigestHint = "hh:mm"
    const val notifyRemind = "Avisar antes de cada evento"
    const val notifyLead = "Minutos antes"
    const val notifyDnd = "Não perturbe"
    const val notifyDndHint = "Nada aparece na tela; tudo continua no histórico " +
        "(\"atena-notify history\")."
    const val errorNotifyTime = "Horário inválido. Use hh:mm."
    const val errorNotifyLead = "Informe os minutos antes do evento (1 a 1440)."

    // Assuntos rápidos: contagem regressiva curta, como o timer do celular.
    const val quickTimers = "Assuntos rápidos"
    const val quickTimersShort = "Assuntos"
    const val calendarScreen = "Calendário"
    const val newTimer = "Novo assunto"
    const val timerTitle = "Assunto"
    const val timerTitleHint = "Ir ao mercado"
    const val timerDuration = "Duração"
    const val timerDurationHint = "30 ou 1h30"
    const val timerStart = "Começar"
    const val timerFinished = "Tempo esgotado"
    const val stopAlarm = "Parar alarme"
    const val timerEmpty = "Nenhum assunto em andamento"
    const val timerEmptyHint = "Crie um tempo curto: “ir ao mercado em 20 min”."
    const val timerClearFinished = "Limpar concluídos"
    const val errorTimerTitle = "Dê um nome ao assunto."
    const val errorTimerDuration = "Duração inválida. Use minutos (30) ou horas (1h30), de 1 min a 24 h."

    /** "termina às 15:42" — the clock under the countdown. */
    fun timerEndsAt(clock: String): String = "termina às $clock"

    /** "13 de novembro" — used as the title of the selected day. */
    const val eventCountOne = "1 evento"
    const val eventCountMany = "%d eventos"

    fun eventCount(count: Int): String =
        if (count == 1) eventCountOne else eventCountMany.format(count)

    /** "+ 3 eventos" — the tail of the day preview when not every event fits. */
    fun moreEvents(count: Int): String = "+ " + eventCount(count)

    /** "Sincronizado: 2 enviados, 1 recebido" — the answer to the refresh button. */
    fun syncDone(pushed: Int, pulled: Int): String = "Sincronizado: $pushed enviados, $pulled recebidos"

    // Feriados: tabela separada dos eventos, buscada na BrasilAPI uma vez por
    // mês. Os criados à mão sobrevivem à busca.
    const val addHoliday = "Adicionar feriado"
    const val holiday = "Feriado"
    const val holidaySection = "Feriados"
    const val holidayHint = "Feriados do Brasil pela BrasilAPI. A busca substitui " +
        "só os feriados baixados; os que você cria à mão ficam."
    const val holidayAuto = "Buscar feriados automaticamente"
    const val holidayAutoHint = "Uma vez por mês (no primeiro dia em que o Agenda " +
        "abrir), os feriados baixados são atualizados."
    const val holidayRegion = "Região"
    const val holidayRegionBrazil = "Brasil"
    const val holidayFetchNow = "Buscar agora"
    const val holidayFetching = "Buscando…"
    fun holidayFetched(count: Int): String = "$count feriados atualizados"
    const val holidayFetchFailed = "Não foi possível buscar os feriados agora."
    const val holidayLastFetch = "Última busca: %s"
    const val holidayNeverFetched = "Nenhuma busca automática ainda"
    const val holidayEditorTitle = "Novo feriado"
    const val holidayName = "Nome do feriado"
    const val holidayNameHint = "Independência do Brasil"
    const val errorHolidayName = "Dê um nome ao feriado."
    const val holidayManualTag = "Manual"
    const val holidayManualHint = "Feriados criados à mão não são apagados pela busca automática."
}
