package dev.clipbridge.app

import android.app.ListActivity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.ListView

@Suppress("DEPRECATION")
class ExclusionsActivity : ListActivity() {
    private lateinit var store: PairingStore
    private var apps = emptyList<Pair<String, String>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Applis exclues"
        store = PairingStore(this)
        apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }.distinctBy { it.first }
            .sortedWith(compareBy({ !store.isExcluded(it.first) }, { it.second.lowercase() }))
        listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, apps.map { it.second })
        listView.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        listView.clipToPadding = false
        listView.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        apps.forEachIndexed { i, app -> listView.setItemChecked(i, store.isExcluded(app.first)) }
    }

    override fun onListItemClick(l: ListView, v: View, position: Int, id: Long) = store.setExcluded(apps[position].first, l.isItemChecked(position))
}
