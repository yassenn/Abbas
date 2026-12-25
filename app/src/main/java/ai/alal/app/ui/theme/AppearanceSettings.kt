package ai.alal.app.ui.theme

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Appearance choices, kept in the app's private preferences (they hold nothing personal). */
object AppearanceSettings {
    private const val PREFS = "appearance"
    private const val KEY_THEME = "theme"
    private const val KEY_ANIMATE = "animate_backdrop"

    private val _choice = MutableStateFlow(ThemeChoice.ALAL)
    val choice: StateFlow<ThemeChoice> = _choice.asStateFlow()
    private val _animate = MutableStateFlow(true)
    val animate: StateFlow<Boolean> = _animate.asStateFlow()

    /** The source "Automatic by weather" reads. A stub until a weather source is chosen. */
    @Volatile
    var weather: WeatherConditionProvider = NoWeather

    @Volatile
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _choice.value = ThemeChoice.fromName(prefs.getString(KEY_THEME, null))
        _animate.value = prefs.getBoolean(KEY_ANIMATE, true)
        loaded = true
    }

    fun setChoice(context: Context, choice: ThemeChoice) {
        _choice.value = choice
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_THEME, choice.name).apply()
    }

    fun setAnimate(context: Context, on: Boolean) {
        _animate.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ANIMATE, on).apply()
    }

    /** 0 when the phone is set to remove animations (Accessibility, or Developer options). */
    fun systemAnimatorScale(context: Context): Float = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (e: Exception) {
        1f
    }
}
