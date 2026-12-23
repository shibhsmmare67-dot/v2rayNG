package com.livetranslator.app

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import com.livetranslator.app.databinding.ActivityMainBinding

/** Hosts the three tabs. */
class MainActivity : AppCompatActivity() {
    private lateinit var views: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        ViewCompat.setOnApplyWindowInsetsListener(views.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            views.root.updatePadding(top = bars.top, left = bars.left, right = bars.right, bottom = maxOf(0, keyboard - bars.bottom))
            views.navigation.updatePadding(bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        views.navigation.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        if (savedInstanceState == null) show(R.id.tab_dashboard)
    }

    fun openTab(id: Int) {
        views.navigation.selectedItemId = id
    }

    private fun show(tab: Int) {
        val tag = tab.toString()
        if (supportFragmentManager.primaryNavigationFragment?.tag == tag) return
        val fragment: Fragment = when (tab) {
            R.id.tab_history -> HistoryFragment()
            R.id.tab_settings -> SettingsFragment()
            else -> DashboardFragment()
        }
        supportFragmentManager.commit {
            setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            replace(R.id.content, fragment, tag)
            setPrimaryNavigationFragment(fragment)
        }
    }
}
