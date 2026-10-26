package com.uxellence.tv.v3.repository

import android.content.Context
import androidx.room.Room
import com.uxellence.tv.v3.channels.ChannelManager
import com.uxellence.tv.v3.database.*
import com.uxellence.tv.v3.epg.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant

class EpgRepository private constructor(context: Context) {
    
    private val database = Room.databaseBuilder(
        context.applicationContext,
        EpgDatabase::class.java,
        EpgDatabase.DATABASE_NAME
    ).build()
    
    private val channelDao = database.channelDao()
    private val programDao = database.programDao()
    private val metadataDao = database.metadataDao()
    
    private val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    
    companion object {
        @Volatile
        private var INSTANCE: EpgRepository? = null
        
        fun getInstance(context: Context): EpgRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: EpgRepository(context).also { INSTANCE = it }
            }
        }
        
        private const val EPG_METADATA_KEY = "main_epg"
        private const val CACHE_DURATION_HOURS = 6L
        private const val MAX_CHANNELS_LOAD = 300  // Increased to include all Polish channels

        // Preferred channels for content filtering (FILMY/SERIALE/SPORT/TELETURNIEJE)
        // + original 9 channels from tv_channels_with_streams.json for "Teraz w TV"
        private val PREFERRED_EPG_CHANNELS = setOf(
            "TVP 1", "TVP 2", "Polsat", "TV 4", "TV 6",
            "TVN", "TV Puls", "Puls 2", "TTV", "Fokus TV",
            "Super Polsat", "METRO", "ZOOM TV", "WP", "Antena",
            "HBO", "HBO 2", "HBO 3", "Kino Polska", "Stopklatka TV",
            "AXN", "Viasat True Crime", "HISTORY", "Discovery Channel",
            "BBC First", "TVP 3 Warszawa", "TV TRWAM", "TVN 24", "Kabaret TV",
            // Original 9 channels from JSON (missing 5 added back):
            "Polsat News Polityka",
            "4FUN TV",
            "Polsat News",
            "TVP Sport",
            // Sport channels (added for SPORT EPG category)
            "Polsat Sport", "Polsat Sport Premium", "Polsat Sport Extra",
            "Eurosport 1", "Eurosport 2",
            "Eleven Sports 1", "Eleven Sports 2", "Eleven Sports 3", "Eleven Sports 4",
            "Canal+ Sport", "Canal+ Sport 2",
            "nSport+",
            "TVP 3"  // Keep both "TVP 3" and "TVP 3 Warszawa"
        )
    }
    
    // Public interface matching existing EpgGuide
    suspend fun getEpgGuide(
        startTime: Instant? = null,
        endTime: Instant? = null,
        maxChannels: Int = MAX_CHANNELS_LOAD
    ): EpgGuide {
        val (start, end) = if (startTime != null && endTime != null) {
            Pair(startTime, endTime)
        } else {
            getFullDayWindow()
        }
        
        // Try to get from cache first
        val cachedData = getCachedEpgGuide(start, end, maxChannels)
        if (cachedData != null && !isCacheExpired()) {
            return cachedData
        }
        
        // If cache miss or expired, refresh data
        return refreshEpgData(start, end, maxChannels)
    }
    
    suspend fun getChannelsFlow(): Flow<List<EpgChannel>> {
        return channelDao.getAllChannelsFlow().map { entities ->
            entities.map { it.toEpgChannel() }
        }
    }
    
    suspend fun getProgramsForChannelFlow(
        channelId: String,
        startTime: Instant,
        endTime: Instant
    ): Flow<List<EpgProgram>> {
        return programDao.getProgramsForChannelFlow(channelId, startTime, endTime).map { entities ->
            entities.map { it.toEpgProgram() }
        }
    }
    
    suspend fun getCurrentProgram(channelId: String): EpgProgram? {
        val now = Instant.now()
        android.util.Log.d("EpgRepository", "getCurrentProgram: channelId=$channelId, now=$now")
        val result = programDao.getCurrentProgramForChannel(channelId, now)?.toEpgProgram()
        android.util.Log.d("EpgRepository", "  Result: ${if (result == null) "NULL" else result.title}")
        return result
    }

    /**
     * Get all available EPG channel IDs that have programs in the database
     */
    suspend fun getAvailableChannelIds(): List<String> {
        return channelDao.getAllChannels().map { it.id }
    }

    suspend fun getFullDayPrograms(channelId: String, date: Instant): List<EpgProgram> {
        val startOfDay = date.atZone(java.time.ZoneId.systemDefault())
            .toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
        val endOfDay = startOfDay.plus(Duration.ofDays(1))

        return programDao.getProgramsForChannel(channelId, startOfDay, endOfDay)
            .map { it.toEpgProgram() }
    }

    suspend fun getLast24HoursMovies(): List<EpgProgram> {
        val now = Instant.now()
        val last24Hours = now.minus(Duration.ofHours(24))

        android.util.Log.d("EpgRepository", "getLast24HoursMovies: $last24Hours to $now")

        // Pobierz wszystkie programy z ostatnich 24h
        val allPrograms = programDao.getProgramsInTimeWindow(last24Hours, now)
            .map { it.toEpgProgram() }

        android.util.Log.d("EpgRepository", "Total programs in last 24h: ${allPrograms.size}")

        // Niepożądane kategorie (magazyny, rozrywka, teleturnieje)
        val unwantedCategories = setOf(
            "magazyn", "magazyn filmowy",
            "rozrywka", "show", "reality show",
            "teleturniej", "talk-show",
            "publicystyka", "widowisko",
            "informacja", "wiadomości"
        )

        // Filtruj tylko filmy pełnometrażowe z wybranych kanałów
        val movies = allPrograms
            .filter { it.channelId in PREFERRED_EPG_CHANNELS }  // Filtruj po preferowanych kanałach
            .filter { program ->
            // 1. Kategoria zawiera "film" ale nie "dokumentalny"
            val hasFilmCategory = program.categories.any { category ->
                val lower = category.lowercase()
                lower.contains("film") && !lower.contains("dokumentalny")
            }

            // 2. Brak niepożądanych kategorii
            val noUnwantedCategories = program.categories.none { category ->
                unwantedCategories.any { unwanted ->
                    category.lowercase().contains(unwanted)
                }
            }

            // 3. Czas trwania > 60 minut (film pełnometrażowy)
            val duration = Duration.between(program.startUtc, program.endUtc).toMinutes()
            val isFeatureLength = duration > 60

            hasFilmCategory && noUnwantedCategories && isFeatureLength
        }

        android.util.Log.d("EpgRepository", "Feature-length movies found: ${movies.size}")

        // Sortuj po czasie startu (najnowsze najpierw)
        // Usuń duplikaty (ten sam film na różnych kanałach)
        // Weź 10 unikalnych filmów
        val uniqueMovies = movies
            .sortedByDescending { it.startUtc }
            .distinctBy { it.title.lowercase().trim() }
            .take(10)

        android.util.Log.d("EpgRepository", "Unique movies after deduplication: ${uniqueMovies.size}")

        return uniqueMovies
    }

    suspend fun getLast24HoursSeries(): List<EpgProgram> {
        val now = Instant.now()
        val last24Hours = now.minus(Duration.ofHours(24))

        android.util.Log.d("EpgRepository", "getLast24HoursSeries: $last24Hours to $now")

        // Pobierz wszystkie programy z ostatnich 24h
        val allPrograms = programDao.getProgramsInTimeWindow(last24Hours, now)
            .map { it.toEpgProgram() }

        android.util.Log.d("EpgRepository", "Total programs in last 24h: ${allPrograms.size}")

        // Niepożądane kategorie dla seriali (wykluczyć rozrywkę i programy informacyjne)
        val unwantedCategories = setOf(
            "rozrywka", "rozrywkowy", "show", "reality show", "talk-show",
            "informacyjny", "wiadomości", "news",
            "magazyn", "poradnik", "teleturniej"
        )

        // Filtruj tylko seriale z wybranych kanałów
        val series = allPrograms
            .filter { it.channelId in PREFERRED_EPG_CHANNELS }  // Filtruj po preferowanych kanałach
            .filter { program ->
            // 1. Kategoria zawiera "serial"
            val hasSeriesCategory = program.categories.any { category ->
                category.lowercase().contains("serial")
            }

            // 2. LUB description zawiera S[X]E[Y] lub E[N]
            val hasEpisodeInfo = program.description?.let { desc ->
                desc.contains(Regex("S\\d+E\\d+")) || desc.contains(Regex("E\\d+"))
            } ?: false

            // 3. Wykluczyć programy rozrywkowe
            val noUnwantedCategories = program.categories.none { category ->
                unwantedCategories.any { unwanted ->
                    category.lowercase().contains(unwanted)
                }
            }

            // 4. Czas trwania > 20 minut (odcinki seriali)
            val duration = Duration.between(program.startUtc, program.endUtc).toMinutes()
            val isEpisodeLength = duration > 20

            (hasSeriesCategory || hasEpisodeInfo) && noUnwantedCategories && isEpisodeLength
        }

        android.util.Log.d("EpgRepository", "Series found: ${series.size}")

        // Sortuj po czasie startu (najnowsze najpierw)
        // Usuń duplikaty (ten sam serial na różnych kanałach)
        // Weź 10 unikalnych seriali
        val uniqueSeries = series
            .sortedByDescending { it.startUtc }
            .distinctBy { it.title.lowercase().trim() }
            .take(10)

        android.util.Log.d("EpgRepository", "Unique series after deduplication: ${uniqueSeries.size}")

        return uniqueSeries
    }

    suspend fun getLast24HoursSports(): List<EpgProgram> {
        val now = Instant.now()
        val last24Hours = now.minus(Duration.ofHours(24))

        android.util.Log.d("EpgRepository", "getLast24HoursSports: $last24Hours to $now")

        // Pobierz wszystkie programy z ostatnich 24h
        val allPrograms = programDao.getProgramsInTimeWindow(last24Hours, now)
            .map { it.toEpgProgram() }

        android.util.Log.d("EpgRepository", "Total programs in last 24h: ${allPrograms.size}")

        // DEBUG: Pokaż wszystkie unikalne channelIds
        val uniqueChannels = allPrograms.map { it.channelId }.distinct().sorted()
        android.util.Log.d("SPORT_DEBUG", "All unique channels in EPG (${uniqueChannels.size}): ${uniqueChannels.take(20)}")

        // Słowa kluczowe dla sportu (rozszerzona lista - 45 keywords)
        val sportKeywords = setOf(
            // Generic terms
            "sport", "sportowy", "sportowa", "sportowe", "transmisja sportowa",
            "mecz", "match", "rozgrywki",

            // Ball sports
            "piłka nożna", "football", "soccer", "pilka nozna",
            "siatkówka", "volleyball", "siatkowka",
            "koszykówka", "basketball", "koszykowka",

            // Leagues & tournaments
            "liga", "puchar", "mistrzostwa", "championship",
            "ekstraklasa", "uefa", "champions league", "europa league", "liga mistrzów",
            "nba", "nhl", "nfl", "mlb", "pko bp ekstraklasa",

            // Individual sports
            "tenis", "tennis", "golf",
            "formuła", "formula", "wyścig", "race", "wyscig", "f1",
            "hokej", "hockey", "boks", "boxing", "rugby",
            "skoki", "jumping", "narciarstwo", "skiing", "narciarskie",

            // Olympics & athletics
            "olimpiada", "olympics", "lekkoatletyka", "athletics",

            // Winter sports
            "biathlon", "biathlon", "skoki narciarskie"
        )

        // DEBUG: Znajdź programy sportowe PRZED filtrem kanałów
        val allSportsBeforeChannelFilter = allPrograms.filter { program ->
            program.categories.any { category ->
                sportKeywords.any { keyword ->
                    category.lowercase().contains(keyword)
                }
            }
        }
        android.util.Log.d("SPORT_DEBUG", "Sports BEFORE channel filter: ${allSportsBeforeChannelFilter.size} programs")
        if (allSportsBeforeChannelFilter.isNotEmpty()) {
            android.util.Log.d("SPORT_DEBUG", "Sample sport channels: ${allSportsBeforeChannelFilter.map { it.channelId }.distinct().take(10)}")
        }

        // Filtruj programy sportowe z wybranych kanałów
        val programsInPreferredChannels = allPrograms
            .filter { it.channelId in PREFERRED_EPG_CHANNELS }

        android.util.Log.d("SPORT_DEBUG", "After channel filter: ${programsInPreferredChannels.size} programs")

        // DEBUG: Wyświetl categories pierwszych 10 programów
        programsInPreferredChannels.take(10).forEach { program ->
            android.util.Log.d("SPORT_DEBUG", "Sample program: '${program.title}' on ${program.channelId}, categories: ${program.categories}")
        }

        val sports = programsInPreferredChannels
            .filter { program ->
            program.categories.any { category ->
                sportKeywords.any { keyword ->
                    category.lowercase().contains(keyword)
                }
            }
        }

        android.util.Log.d("SPORT_DEBUG", "After keyword filter: ${sports.size} sports programs")
        android.util.Log.d("EpgRepository", "Sports found: ${sports.size}")

        // Sortuj po czasie startu (najnowsze najpierw)
        // Usuń duplikaty
        // Weź 10 unikalnych programów sportowych
        val uniqueSports = sports
            .sortedByDescending { it.startUtc }
            .distinctBy { it.title.lowercase().trim() }
            .take(10)

        android.util.Log.d("EpgRepository", "Unique sports after deduplication: ${uniqueSports.size}")

        return uniqueSports
    }

    suspend fun getLast24HoursGameShows(): List<EpgProgram> {
        val now = Instant.now()
        val last24Hours = now.minus(Duration.ofHours(24))

        android.util.Log.d("EpgRepository", "getLast24HoursGameShows: $last24Hours to $now")

        // Pobierz wszystkie programy z ostatnich 24h
        val allPrograms = programDao.getProgramsInTimeWindow(last24Hours, now)
            .map { it.toEpgProgram() }

        android.util.Log.d("EpgRepository", "Total programs in last 24h: ${allPrograms.size}")

        // Kategorie teleturnie jowe (rozszerzona lista - 10 keywords)
        val gameShowKeywords = setOf(
            "teleturniej", "tele-turniej",
            "quiz", "quizshow", "quiz show",
            "familiada", "jeden z dziesięciu", "milionerzy",
            "koło fortuny", "postaw na milion", "awantura o kasę",
            "va banque", "idol"
        )

        // Filtruj tylko teleturnieje z wybranych kanałów
        val programsInPreferredChannels = allPrograms
            .filter { it.channelId in PREFERRED_EPG_CHANNELS }

        android.util.Log.d("GAMESHOW_DEBUG", "After channel filter: ${programsInPreferredChannels.size} programs")

        // DEBUG: Wyświetl categories pierwszych 10 programów
        programsInPreferredChannels.take(10).forEach { program ->
            android.util.Log.d("GAMESHOW_DEBUG", "Sample program: '${program.title}' on ${program.channelId}, categories: ${program.categories}")
        }

        val gameShows = programsInPreferredChannels
            .filter { program ->
            program.categories.any { category ->
                gameShowKeywords.any { keyword ->
                    category.lowercase().contains(keyword)
                }
            }
        }

        android.util.Log.d("GAMESHOW_DEBUG", "After keyword filter: ${gameShows.size} game shows")
        android.util.Log.d("EpgRepository", "Game shows found: ${gameShows.size}")

        // Sortuj po czasie startu (najnowsze najpierw)
        // Usuń duplikaty
        // Weź 10 unikalnych teleturniej
        val uniqueGameShows = gameShows
            .sortedByDescending { it.startUtc }
            .distinctBy { it.title.lowercase().trim() }
            .take(10)

        android.util.Log.d("EpgRepository", "Unique game shows after deduplication: ${uniqueGameShows.size}")

        return uniqueGameShows
    }

    /**
     * Get Olympics content from last 7 days + next 7 days
     * Filters by title/description containing Olympics-related keywords
     */
    suspend fun getOlympicsPrograms(): List<EpgProgram> {
        val now = Instant.now()
        val lastWeek = now.minus(Duration.ofDays(7))
        val nextWeek = now.plus(Duration.ofDays(7))

        android.util.Log.d("EpgRepository", "getOlympicsPrograms: $lastWeek to $nextWeek")

        // Pobierz wszystkie programy z 2-tygodniowego okna
        val allPrograms = programDao.getProgramsInTimeWindow(lastWeek, nextWeek)
            .map { it.toEpgProgram() }

        android.util.Log.d("EpgRepository", "Total programs in 2-week window: ${allPrograms.size}")

        // Słowa kluczowe dla Igrzysk Olimpijskich
        val olympicsKeywords = setOf(
            // Polish keywords
            "igrzyska", "olimpijskie", "olimpiada", "olimpijski", "olimpijska",
            "zimowe igrzyska", "letnie igrzyska",
            "milano-cortina", "milano cortina", "mediolan",
            // English keywords
            "olympics", "olympic", "olympic games", "winter olympics",
            // Sports often in Olympics broadcasts
            "biathlon", "narciarstwo alpejskie", "narciarstwo biegowe",
            "skoki narciarskie", "łyżwiarstwo", "hokej na lodzie",
            "curling", "bobsleje", "saneczkarstwo", "skeleton"
        )

        // Filtruj programy olimpijskie - szukaj w tytule, opisie i kategoriach
        val olympicsPrograms = allPrograms.filter { program ->
            val titleLower = program.title.lowercase()
            val descLower = (program.description ?: "").lowercase()
            val categoriesLower = program.categories.map { it.lowercase() }

            // Sprawdź tytuł
            val titleMatch = olympicsKeywords.any { keyword ->
                titleLower.contains(keyword)
            }

            // Sprawdź opis
            val descMatch = olympicsKeywords.any { keyword ->
                descLower.contains(keyword)
            }

            // Sprawdź kategorie
            val categoryMatch = categoriesLower.any { category ->
                olympicsKeywords.any { keyword ->
                    category.contains(keyword)
                }
            }

            titleMatch || descMatch || categoryMatch
        }

        android.util.Log.d("EpgRepository", "Olympics programs found: ${olympicsPrograms.size}")

        // Sortuj po czasie startu (przyszłe najpierw, potem przeszłe)
        // Usuń duplikaty
        val uniqueOlympics = olympicsPrograms
            .sortedBy { kotlin.math.abs(Duration.between(now, it.startUtc).toMinutes()) }
            .distinctBy { it.title.lowercase().trim() }

        android.util.Log.d("EpgRepository", "Unique Olympics after deduplication: ${uniqueOlympics.size}")

        return uniqueOlympics
    }

    /**
     * Search EPG programs by title (last 48h + next 24h) — for Search screen
     * Returns programs sorted: currently airing first, then future, then past
     */
    suspend fun searchByTitle(query: String, maxResults: Int = 20): List<EpgProgram> {
        if (query.length < 2) return emptyList()
        val now = Instant.now()
        val past = now.minus(Duration.ofHours(48))
        val future = now.plus(Duration.ofHours(24))

        val allPrograms = programDao.getProgramsInTimeWindow(past, future)
            .map { it.toEpgProgram() }

        val queryLower = query.lowercase()
        return allPrograms
            .filter { it.title.lowercase().contains(queryLower) }
            .distinctBy { "${it.title.lowercase().trim()}_${it.channelId}" }
            .sortedWith(compareBy<EpgProgram> {
                // Past (catch-up, watchable now) = 0, currently airing = 1, future = 2
                when {
                    it.endUtc.isBefore(now) -> 0         // past = catch-up content
                    !now.isBefore(it.startUtc) && now.isBefore(it.endUtc) -> 1 // airing now
                    else -> 2                             // future
                }
            }.thenByDescending { it.startUtc })
            .take(maxResults)
    }

    // Clear EPG cache (force refresh on next load)
    suspend fun clearCache() {
        android.util.Log.d("EpgRepository", "=== Clearing EPG cache ===")
        metadataDao.deleteMetadata(EPG_METADATA_KEY)
        channelDao.deleteAllChannels()
        programDao.deleteAllPrograms()
        android.util.Log.d("EpgRepository", "EPG cache cleared")
    }

    // Guard in-flight: TvRoot i ODKRYWAJ wołają startBackgroundRefresh w tej samej
    // sekwencji startu → bez tego 2× pobranie 7 MB i 2× parsowanie 67 MB XML
    @Volatile private var refreshJob: Job? = null

    // Background refresh - call from Application or Service
    fun startBackgroundRefresh() {
        android.util.Log.d("EpgRepository", "=== startBackgroundRefresh called ===")
        if (refreshJob?.isActive == true) {
            android.util.Log.d("EpgRepository", "Refresh already in flight, skipping")
            return
        }
        refreshJob = repositoryScope.launch {
            try {
                val expired = isCacheExpired()
                val empty = isEmpty()
                android.util.Log.d("EpgRepository", "Cache expired: $expired, isEmpty: $empty")

                if (expired || empty) {
                    android.util.Log.d("EpgRepository", "Refreshing EPG data...")
                    val now = Instant.now()
                    val startOfDay = now.atZone(java.time.ZoneId.systemDefault())
                        .toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
                    // 2 dni (dziś + jutro): po północy dane wciąż pokrywają "teraz",
                    // bez tego "Teraz w TV" byłoby puste do następnego odświeżenia
                    val endOfDay = startOfDay.plus(Duration.ofDays(2))

                    android.util.Log.d("EpgRepository", "Time range: $startOfDay to $endOfDay")
                    val result = refreshEpgData(
                        startTime = startOfDay,
                        endTime = endOfDay,
                        maxChannels = MAX_CHANNELS_LOAD
                    )
                    android.util.Log.d("EpgRepository", "EPG refreshed: ${result.channels.size} channels, ${result.programs.size} programs")
                } else {
                    android.util.Log.d("EpgRepository", "EPG cache is fresh, skipping refresh")
                }
            } catch (e: Exception) {
                // Log error but don't crash app
                android.util.Log.e("EpgRepository", "Background refresh failed", e)
            }
        }
    }
    
    // Force refresh with current full day window
    suspend fun refreshFullDay(): EpgGuide {
        val (start, end) = getFullDayWindow()
        android.util.Log.d("EpgRepository", "Refreshing full day: $start to $end")
        return refreshEpgData(start, end, MAX_CHANNELS_LOAD)
    }
    
    // Private implementation
    private suspend fun getCachedEpgGuide(
        startTime: Instant,
        endTime: Instant,
        maxChannels: Int
    ): EpgGuide? {
        return try {
            val channels = channelDao.getAllChannels().take(maxChannels).map { it.toEpgChannel() }
            if (channels.isEmpty()) return null
            
            val channelIds = channels.map { it.id }
            val programs = programDao.getProgramsForChannels(channelIds, startTime, endTime)
                .map { it.toEpgProgram() }
            
            EpgGuide(channels = channels, programs = programs)
        } catch (e: Exception) {
            null
        }
    }
    
    private suspend fun refreshEpgData(
        startTime: Instant,
        endTime: Instant,
        maxChannels: Int
    ): EpgGuide {
        return withContext(Dispatchers.IO) {
            // Get EPG IDs from ChannelManager (if available) for intelligent filtering
            // Combine original 9 channels from JSON + 28 additional channels from PREFERRED_EPG_CHANNELS
            val filterIds = if (ChannelManager.isInitialized()) {
                val jsonIds = ChannelManager.getEpgIds()  // 9 channels from tv_channels_with_streams.json
                val combinedIds = (jsonIds + PREFERRED_EPG_CHANNELS).toSet()  // 9 + 28 extras = 37 unique
                combinedIds.also { ids ->
                    android.util.Log.d("EpgRepository", "Intelligent filtering enabled: ${ids.size} channels (${jsonIds.size} from JSON + ${PREFERRED_EPG_CHANNELS.size} extras)")
                    android.util.Log.d("EpgRepository", "JSON IDs: ${jsonIds.joinToString()}")
                    android.util.Log.d("EpgRepository", "Combined IDs: ${ids.joinToString()}")
                }
            } else {
                PREFERRED_EPG_CHANNELS.also {
                    android.util.Log.w("EpgRepository", "ChannelManager not initialized, using PREFERRED_EPG_CHANNELS only (${it.size} channels)")
                }
            }

            // Parse fresh data from network with intelligent filtering
            val freshGuide = XmlTvParser.parseUrlWindowForTopChannels(
                url = "https://epg.ovh/pltv.gz",
                maxChannels = maxChannels,
                windowStart = startTime,
                windowEnd = endTime,
                filterChannelIds = filterIds  // Intelligent filtering parameter
            )

            android.util.Log.d("EpgRepository", "EPG loaded: ${freshGuide.channels.size} channels, ${freshGuide.programs.size} programs")

            // Save to database
            saveToCache(freshGuide)

            // Update metadata
            metadataDao.insertMetadata(
                EpgMetadata(
                    key = EPG_METADATA_KEY,
                    lastUpdated = Instant.now(),
                    totalChannels = freshGuide.channels.size,
                    totalPrograms = freshGuide.programs.size
                )
            )

            freshGuide
        }
    }
    
    private suspend fun saveToCache(guide: EpgGuide) {
        // Save channels
        val channelEntities = guide.channels.mapIndexed { index, channel ->
            ChannelEntity(
                id = channel.id,
                name = channel.name,
                sortOrder = index
            )
        }
        channelDao.insertChannels(channelEntities)
        
        // Save programs
        val programEntities = guide.programs.map { program ->
            ProgramEntity(
                channelId = program.channelId,
                title = program.title,
                subTitle = program.subTitle,
                description = program.description,
                startUtc = program.startUtc,
                endUtc = program.endUtc,
                categories = program.categories.joinToString(","),
                iconUrl = program.iconUrl
            )
        }
        programDao.insertPrograms(programEntities)
        
        // Clean old programs (older than 1 day)
        programDao.deleteOldPrograms(Instant.now().minus(Duration.ofDays(1)))
    }
    
    private suspend fun isCacheExpired(): Boolean {
        val metadata = metadataDao.getMetadata(EPG_METADATA_KEY)
        if (metadata == null ||
            Duration.between(metadata.lastUpdated, Instant.now()).toHours() > CACHE_DURATION_HOURS
        ) {
            return true
        }
        // TTL może być świeży, ale refresh ładuje programy tylko do końca dnia kalendarzowego.
        // Po północy dane przestają pokrywać "teraz" — bez tego warunku "Teraz w TV" jest puste
        // aż do wygaśnięcia TTL (getCurrentProgram zwraca NULL dla wszystkich kanałów).
        val latestProgramEnd = programDao.getLatestProgramEnd()
        if (latestProgramEnd == null || latestProgramEnd.isBefore(Instant.now())) {
            android.util.Log.d("EpgRepository", "Cache stale: data horizon passed (latest end: $latestProgramEnd)")
            return true
        }
        return false
    }
    
    private suspend fun isEmpty(): Boolean {
        val channels = channelDao.getAllChannels()
        android.util.Log.d("EpgRepository", "isEmpty: ${channels.size} channels in DB")
        if (channels.isNotEmpty()) {
            android.util.Log.d("EpgRepository", "First 20 channel IDs:")
            channels.take(20).forEach {
                android.util.Log.d("EpgRepository", "  - ${it.id}")
            }
        }
        return channels.isEmpty()
    }
    
    // Debug function to log all channels and program counts
    suspend fun debugLogChannelIds() {
        val channels = channelDao.getAllChannels()
        val now = Instant.now()
        val startOfDay = now.atZone(java.time.ZoneId.systemDefault())
            .toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
        val endOfDay = startOfDay.plus(Duration.ofDays(1))

        android.util.Log.d("EPG_DEBUG", "=== EPG DATABASE CHANNELS (${channels.size} total) ===")
        channels.forEach { channel ->
            val programCount = programDao.getProgramsForChannel(channel.id, startOfDay, endOfDay).size
            android.util.Log.d("EPG_DEBUG", "  ID: '${channel.id}' | Name: '${channel.name}' | Programs today: $programCount")
        }
        android.util.Log.d("EPG_DEBUG", "=== END CHANNEL LIST ===")
    }

    // Helper function for consistent full day time windows
    private fun getFullDayWindow(): Pair<Instant, Instant> {
        val now = Instant.now()
        val startOfDay = now.atZone(java.time.ZoneId.systemDefault())
            .toLocalDate().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()
        val endOfDay = startOfDay.plus(Duration.ofDays(1))
        return Pair(startOfDay, endOfDay)
    }
}

// Extension functions for conversion
private fun ChannelEntity.toEpgChannel() = EpgChannel(id = id, name = name)

private fun ProgramEntity.toEpgProgram() = EpgProgram(
    channelId = channelId,
    title = title,
    startUtc = startUtc,
    endUtc = endUtc,
    subTitle = subTitle,
    description = description,
    categories = categories?.split(",")?.filter { it.isNotBlank() } ?: emptyList(),
    iconUrl = iconUrl
)