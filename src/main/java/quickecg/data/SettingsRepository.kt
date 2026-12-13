package quickecg.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import quickecg.processing.DenoiseType
import quickecg.processing.DwtDefaults
import quickecg.processing.FilterSettings
import quickecg.processing.buildBandPassConfig
import quickecg.processing.buildDwtConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "app_settings")

class SettingsRepository(private val context: Context) {

    private companion object {
        /** Prefix for per-context filter settings in DataStore. */
        const val FILTER_KEY_PREFIX = "filter_"
        const val GRAPH_KEY_PREFIX = "graph_"
        const val DISPLAY_KEY_PREFIX = "display_"
        /** Prefix for global print settings in DataStore. */
        const val PRINT_KEY_PREFIX = "print_"

        fun filterKey(baseName: String, context: quickecg.data.FilterContext): String {
            return "${FILTER_KEY_PREFIX}${context.name.lowercase()}_$baseName"
        }
        fun graphKey(baseName: String, context: quickecg.data.FilterContext): String {
            return "${GRAPH_KEY_PREFIX}${context.name.lowercase()}_$baseName"
        }
        fun displayKey(baseName: String, context: quickecg.data.FilterContext): String {
            return "${DISPLAY_KEY_PREFIX}${context.name.lowercase()}_$baseName"
        }
    }


    // ── Settings flow (display + config only; filter settings are per-context) ──

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            recordingDurationSeconds = prefs[CaptureKeys.RECORDING_DURATION_SECONDS] ?: 20,
            captureMode = prefs[CaptureKeys.CAPTURE_MODE] ?: "SINGLE_LEAD_300HZ",
            waitForElectrodes = prefs[CaptureKeys.WAIT_FOR_ELECTRODES] ?: true,
            abortOnElectrodeRemoval = prefs[CaptureKeys.ABORT_ON_ELECTRODE_REMOVAL] ?: true,
            gracePeriodSeconds = prefs[CaptureKeys.GRACE_PERIOD_SECONDS] ?: 6,
        )
    }


    // ── First-launch disclaimer ─────────────────────────────────────────

    private val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")

    val disclaimerAccepted: Flow<Boolean> = context.dataStore.data.map { it[DISCLAIMER_ACCEPTED] ?: false }

    suspend fun acceptDisclaimer() {
        context.dataStore.edit { prefs -> prefs[DISCLAIMER_ACCEPTED] = true }
    }


    @Suppress("UNCHECKED_CAST")
    private fun <E : Enum<E>> parseEnum(value: String?, default: E): E {
        return try {
            java.lang.Enum.valueOf(default.javaClass, value ?: return default)
        } catch (_: IllegalArgumentException) {
            default
        }
    }


    // ── Capture / recording config ──────────────────────────────────────

    private object CaptureKeys {
        val RECORDING_DURATION_SECONDS = intPreferencesKey("recording_duration_seconds")
        val CAPTURE_MODE = stringPreferencesKey("capture_mode")
        val WAIT_FOR_ELECTRODES = booleanPreferencesKey("wait_for_electrodes")
        val ABORT_ON_ELECTRODE_REMOVAL = booleanPreferencesKey("abort_on_electrode_removal")
        val GRACE_PERIOD_SECONDS = intPreferencesKey("grace_period_seconds")
    }

    suspend fun updateWaitForElectrodes(value: Boolean) {
        context.dataStore.edit { prefs -> prefs[CaptureKeys.WAIT_FOR_ELECTRODES] = value }
    }

    suspend fun updateAbortOnElectrodeRemoval(value: Boolean) {
        context.dataStore.edit { prefs -> prefs[CaptureKeys.ABORT_ON_ELECTRODE_REMOVAL] = value }
    }

    suspend fun updateGracePeriodSeconds(value: Int) {
        context.dataStore.edit { prefs -> prefs[CaptureKeys.GRACE_PERIOD_SECONDS] = value }
    }

    suspend fun updateRecordingDurationSeconds(value: Int) {
        context.dataStore.edit { prefs -> prefs[CaptureKeys.RECORDING_DURATION_SECONDS] = value }
    }

    suspend fun updateCaptureMode(value: String) {
        context.dataStore.edit { prefs -> prefs[CaptureKeys.CAPTURE_MODE] = value }
    }

    // ── Denoise / filtering config ──────────────────────────────────────

    /** Keys for per-context filter settings. Uses string keys to avoid anonymous-object type issues. */
    private fun ctxKey(ctx: quickecg.data.FilterContext, baseName: String) =
        stringPreferencesKey(filterKey(baseName, ctx))

    private fun ctxFloat(ctx: quickecg.data.FilterContext, baseName: String) =
        floatPreferencesKey(filterKey(baseName, ctx))

    private fun ctxInt(ctx: quickecg.data.FilterContext, baseName: String) =
        intPreferencesKey(filterKey(baseName, ctx))

    private fun ctxBool(ctx: quickecg.data.FilterContext, baseName: String) =
        booleanPreferencesKey(filterKey(baseName, ctx))

    /** Read per-context filter settings. Falls back to defaults if no context-specific settings exist. */
    fun getFilterSettings(ctx: quickecg.data.FilterContext, prefs: Preferences): FilterSettings {
        // Check if any context-specific key has been set (non-null value)
        val hasSettings = listOf(
            prefs[ctxBool(ctx, "median_filter_enabled")],
            prefs[ctxKey(ctx, "denoise_type")],
            prefs[ctxFloat(ctx, "band_pass_low_hz")],
            prefs[ctxFloat(ctx, "mm_per_second")],
        ).any { it != null }

        return if (hasSettings) {
            val denoiseType = parseEnum(prefs[ctxKey(ctx, "denoise_type")], DenoiseType.BUTTERWORTH)
            FilterSettings(
                medianFilterEnabled = prefs[ctxBool(ctx, "median_filter_enabled")] ?: true,
                denoiseType = denoiseType,
                dwtConfig = buildDwtConfig(
                    prefs[ctxFloat(ctx, "dwt_aggression_d1d2")] ?: DwtDefaults.d1D2.aggression,
                    prefs[ctxInt(ctx, "dwt_block_size_d1d2")] ?: DwtDefaults.d1D2.blockSize,
                    prefs[ctxFloat(ctx, "dwt_neighbor_weight_d1d2")] ?: DwtDefaults.d1D2.neighborWeight,
                    prefs[ctxFloat(ctx, "dwt_aggression_d3d4")] ?: DwtDefaults.d3D4.aggression,
                    prefs[ctxInt(ctx, "dwt_block_size_d3d4")] ?: DwtDefaults.d3D4.blockSize,
                    prefs[ctxFloat(ctx, "dwt_neighbor_weight_d3d4")] ?: DwtDefaults.d3D4.neighborWeight,
                    prefs[ctxFloat(ctx, "dwt_aggression_d5")] ?: DwtDefaults.d5.aggression,
                    prefs[ctxInt(ctx, "dwt_block_size_d5")] ?: DwtDefaults.d5.blockSize,
                    prefs[ctxFloat(ctx, "dwt_neighbor_weight_d5")] ?: DwtDefaults.d5.neighborWeight,
                ),
                bandPassConfig = buildBandPassConfig(
                    prefs[ctxFloat(ctx, "band_pass_low_hz")] ?: 0.5f,
                    prefs[ctxFloat(ctx, "band_pass_high_hz")] ?: 40f,
                    prefs[ctxBool(ctx, "band_pass_bidirectional")] ?: true,
                    prefs[ctxInt(ctx, "band_pass_order")] ?: 4,
                ),
            )
        } else {
            // No context-specific settings — fall back to defaults
            when (ctx) {
                FilterContext.CAPTURE -> FilterSettings.DefaultCapture
                FilterContext.PRINT -> FilterSettings.DefaultPrint
                else -> FilterSettings.DefaultReview
            }
        }
    }

    /**
     * Load filter settings for a specific context from the DataStore.
     * Reads the latest snapshot and returns settings (falls back to defaults if none saved).
     */
    suspend fun loadFilterSettings(ctx: quickecg.data.FilterContext): FilterSettings {
        val prefs = context.dataStore.data.first()
        return getFilterSettings(ctx, prefs)
    }

    /**
     * Save filter settings for a specific context.
     * Only writes the values that differ from [filterDefaults] to keep the store tidy,
     * but for simplicity we write all values unconditionally.
     */
    suspend fun saveFilterSettings(ctx: quickecg.data.FilterContext, settings: FilterSettings) {
        context.dataStore.edit { prefs ->
            prefs[ctxBool(ctx, "median_filter_enabled")] = settings.medianFilterEnabled
            prefs[ctxKey(ctx, "denoise_type")] = settings.denoiseType.name
            prefs[ctxFloat(ctx, "band_pass_low_hz")] = settings.bandPassConfig.lowCutoffHz
            prefs[ctxFloat(ctx, "band_pass_high_hz")] = settings.bandPassConfig.highCutoffHz
            prefs[ctxBool(ctx, "band_pass_bidirectional")] = settings.bandPassConfig.bidirectional
            prefs[ctxInt(ctx, "band_pass_order")] = settings.bandPassConfig.order
            prefs[ctxFloat(ctx, "dwt_aggression_d1d2")] = settings.dwtConfig?.d1D2?.aggression ?: DwtDefaults.d1D2.aggression
            prefs[ctxInt(ctx, "dwt_block_size_d1d2")] = settings.dwtConfig?.d1D2?.blockSize ?: DwtDefaults.d1D2.blockSize
            prefs[ctxFloat(ctx, "dwt_neighbor_weight_d1d2")] = settings.dwtConfig?.d1D2?.neighborWeight ?: DwtDefaults.d1D2.neighborWeight
            prefs[ctxFloat(ctx, "dwt_aggression_d3d4")] = settings.dwtConfig?.d3D4?.aggression ?: DwtDefaults.d3D4.aggression
            prefs[ctxInt(ctx, "dwt_block_size_d3d4")] = settings.dwtConfig?.d3D4?.blockSize ?: DwtDefaults.d3D4.blockSize
            prefs[ctxFloat(ctx, "dwt_neighbor_weight_d3d4")] = settings.dwtConfig?.d3D4?.neighborWeight ?: DwtDefaults.d3D4.neighborWeight
            prefs[ctxFloat(ctx, "dwt_aggression_d5")] = settings.dwtConfig?.d5?.aggression ?: DwtDefaults.d5.aggression
            prefs[ctxInt(ctx, "dwt_block_size_d5")] = settings.dwtConfig?.d5?.blockSize ?: DwtDefaults.d5.blockSize
            prefs[ctxFloat(ctx, "dwt_neighbor_weight_d5")] = settings.dwtConfig?.d5?.neighborWeight ?: DwtDefaults.d5.neighborWeight
        }
    }


    // ── Per-context graph settings ────────────────────────────────────

    private fun gFloat(ctx: quickecg.data.FilterContext, key: String) =
        floatPreferencesKey(graphKey(key, ctx))

    private fun gBool(ctx: quickecg.data.FilterContext, key: String) =
        booleanPreferencesKey(graphKey(key, ctx))

    private fun gString(ctx: quickecg.data.FilterContext, key: String) =
        stringPreferencesKey(graphKey(key, ctx))

    /** Load graph settings for a specific context. Falls back to [GraphSettings.Default]. */
    private fun getGraphSettings(ctx: quickecg.data.FilterContext, prefs: Preferences): GraphSettings {
        // Check if any context-specific graph key has been set
        val hasSettings = listOf(
            prefs[gFloat(ctx, "mm_per_second")],
            prefs[gFloat(ctx, "mm_per_mv")],
            prefs[gFloat(ctx, "graph_overlap_percent")],
        ).any { it != null }

        return if (hasSettings) {
            GraphSettings(
                mmPerSecond = prefs[gFloat(ctx, "mm_per_second")] ?: 25f,
                mmPerMv = prefs[gFloat(ctx, "mm_per_mv")] ?: 10f,
                minLeadSizeMv = prefs[gFloat(ctx, "min_lead_size_mv")] ?: 2f,
                maxLeadSizeMv = prefs[gFloat(ctx, "max_lead_size_mv")] ?: 5f,
                graphOverlapPercent = prefs[gFloat(ctx, "graph_overlap_percent")] ?: 10f,
                leadGroupGapMv = prefs[gFloat(ctx, "lead_group_gap_mv")] ?: 0.1f,
                topBottomMarginMv = prefs[gFloat(ctx, "top_bottom_margin_mv")] ?: 0f,
                collapseEdgeLanes = prefs[gBool(ctx, "collapse_edge_lanes")] ?: false,
                verticalOverflowBehavior = parseEnum(
                    prefs[gString(ctx, "vertical_overflow_behavior")],
                    VerticalOverflowBehavior.SCALE
                ),
            )
        } else {
            GraphSettings.Default
        }
    }

    /**
     * Load graph settings for a specific context from the DataStore.
     * Falls back to [GraphSettings.Default] if no context-specific settings exist.
     */
    suspend fun loadGraphSettings(ctx: quickecg.data.FilterContext): GraphSettings {
        val prefs = context.dataStore.data.first()
        return getGraphSettings(ctx, prefs)
    }

    /**
     * Save graph settings for a specific context.
     */
    suspend fun saveGraphSettings(ctx: quickecg.data.FilterContext, settings: GraphSettings) {
        context.dataStore.edit { prefs ->
            prefs[gFloat(ctx, "mm_per_second")] = settings.mmPerSecond
            prefs[gFloat(ctx, "mm_per_mv")] = settings.mmPerMv
            prefs[gFloat(ctx, "min_lead_size_mv")] = settings.minLeadSizeMv
            prefs[gFloat(ctx, "max_lead_size_mv")] = settings.maxLeadSizeMv
            prefs[gFloat(ctx, "graph_overlap_percent")] = settings.graphOverlapPercent
            prefs[gFloat(ctx, "lead_group_gap_mv")] = settings.leadGroupGapMv
            prefs[gFloat(ctx, "top_bottom_margin_mv")] = settings.topBottomMarginMv
            prefs[gBool(ctx, "collapse_edge_lanes")] = settings.collapseEdgeLanes
            prefs[gString(ctx, "vertical_overflow_behavior")] = settings.verticalOverflowBehavior.name
        }
    }


    // ── Per-context display settings helpers & storage ────────────────

    private fun dBool(ctx: quickecg.data.FilterContext, key: String) =
        booleanPreferencesKey(displayKey(key, ctx))

    private fun dString(ctx: quickecg.data.FilterContext, key: String) =
        stringPreferencesKey(displayKey(key, ctx))

    /** Load display settings for a specific context. Falls back to [DisplaySettings.Default]. */
    private fun getDisplaySettings(ctx: quickecg.data.FilterContext, prefs: Preferences): DisplaySettings {
        val hasSettings = listOf(
            prefs[dBool(ctx, "show_ecg_grid")],
            prefs[dBool(ctx, "show_time_ruler")],
            prefs[dBool(ctx, "show_amplitude_ruler")],
            prefs[dBool(ctx, "show_lead_names")],
            prefs[dBool(ctx, "show_signal_stats")],
            prefs[dString(ctx, "selected_lead_color_scheme")],
        ).any { it != null }

        return if (hasSettings) {
            DisplaySettings(
                showEcgGrid = prefs[dBool(ctx, "show_ecg_grid")] ?: true,
                showTimeRuler = prefs[dBool(ctx, "show_time_ruler")] ?: true,
                showAmplitudeRuler = prefs[dBool(ctx, "show_amplitude_ruler")] ?: true,
                showLeadNames = prefs[dBool(ctx, "show_lead_names")] ?: true,
                showSignalStats = prefs[dBool(ctx, "show_signal_stats")] ?: false,
                selectedLeadColorSchemeId = prefs[dString(ctx, "selected_lead_color_scheme")] ?: "default",
                sixLeadDisplayMode = parseEnum(prefs[dString(ctx, "six_lead_display_mode")], SixLeadDisplayMode.TWO_LEAD),
            )
        } else {
            DisplaySettings.Default
        }
    }

    /**
     * Load display settings for a specific context from the DataStore.
     * Falls back to [DisplaySettings.Default] if no context-specific settings exist.
     */
    suspend fun loadDisplaySettings(ctx: quickecg.data.FilterContext): DisplaySettings {
        val prefs = context.dataStore.data.first()
        return getDisplaySettings(ctx, prefs)
    }

    /**
     * Save display settings for a specific context.
     */
    suspend fun saveDisplaySettings(ctx: quickecg.data.FilterContext, settings: DisplaySettings) {
        context.dataStore.edit { prefs ->
            prefs[dBool(ctx, "show_ecg_grid")] = settings.showEcgGrid
            prefs[dBool(ctx, "show_time_ruler")] = settings.showTimeRuler
            prefs[dBool(ctx, "show_amplitude_ruler")] = settings.showAmplitudeRuler
            prefs[dBool(ctx, "show_lead_names")] = settings.showLeadNames
            prefs[dBool(ctx, "show_signal_stats")] = settings.showSignalStats
            prefs[dString(ctx, "selected_lead_color_scheme")] = settings.selectedLeadColorSchemeId
            prefs[dString(ctx, "six_lead_display_mode")] = settings.sixLeadDisplayMode.name
        }
    }


    // ── Global print settings (not per-context) ───────────────────────

    private object PrintKeys {
        val PAGE_WIDTH = floatPreferencesKey("page_width")
        val PAGE_HEIGHT = floatPreferencesKey("page_height")
        val MARGIN = floatPreferencesKey("margin")
        val HEADER_HEIGHT = floatPreferencesKey("header_height")
    }

    /**
     * Load global print settings from the DataStore.
     * Falls back to [PrintSettings.Default] if no saved values exist.
     */
    suspend fun loadPrintSettings(): PrintSettings {
        val prefs = context.dataStore.data.first()
        val hasSettings = listOf(
            prefs[PrintKeys.PAGE_WIDTH],
            prefs[PrintKeys.PAGE_HEIGHT],
        ).any { it != null }

        return if (hasSettings) {
            PrintSettings(
                pageWidthPts = prefs[PrintKeys.PAGE_WIDTH] ?: PrintSettings.Default.pageWidthPts,
                pageHeightPts = prefs[PrintKeys.PAGE_HEIGHT] ?: PrintSettings.Default.pageHeightPts,
                marginPts = prefs[PrintKeys.MARGIN] ?: PrintSettings.Default.marginPts,
                headerHeightPts = prefs[PrintKeys.HEADER_HEIGHT] ?: PrintSettings.Default.headerHeightPts,
            )
        } else {
            PrintSettings.Default
        }
    }

    /**
     * Save global print settings to the DataStore.
     */
    suspend fun savePrintSettings(settings: PrintSettings) {
        context.dataStore.edit { prefs ->
            prefs[PrintKeys.PAGE_WIDTH] = settings.pageWidthPts
            prefs[PrintKeys.PAGE_HEIGHT] = settings.pageHeightPts
            prefs[PrintKeys.MARGIN] = settings.marginPts
            prefs[PrintKeys.HEADER_HEIGHT] = settings.headerHeightPts
        }
    }
}
