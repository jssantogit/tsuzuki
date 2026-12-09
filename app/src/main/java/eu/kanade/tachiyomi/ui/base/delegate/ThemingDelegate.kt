package eu.kanade.tachiyomi.ui.base.delegate

import android.app.Activity
import eu.kanade.tachiyomi.R
import mihon.app.di.appGraph

interface ThemingDelegate {
    fun applyAppTheme(activity: Activity)

    companion object {
        /** Android resources stay preset-agnostic; AppTheme only selects Compose visual tokens. */
        fun getThemeResIds(isAmoled: Boolean): List<Int> {
            return buildList(2) {
                add(R.style.Theme_Tachiyomi)
                if (isAmoled) add(R.style.ThemeOverlay_Tachiyomi_Amoled)
            }
        }
    }
}

class ThemingDelegateImpl : ThemingDelegate {
    override fun applyAppTheme(activity: Activity) {
        val uiPreferences = activity.appGraph.uiPreferences
        ThemingDelegate.getThemeResIds(uiPreferences.themeDarkAmoled.get()).forEach(activity::setTheme)
    }
}
